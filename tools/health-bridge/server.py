#!/usr/bin/env python3
"""Single-person LAN health bridge. Python 3.9+, standard library only."""
import argparse
from contextlib import contextmanager
import hashlib
import hmac
import ipaddress
import json
import math
import os
from pathlib import Path
import secrets
import sqlite3
from datetime import datetime, timezone, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs

LIMITS = {"weight": ("kg", 20, 500), "body_fat": ("%", 3, 65),
          "steps": ("count", 0, 200000), "active_energy": ("kcal", 0, 30000)}
MAX_BODY = 2 * 1024 * 1024


def timestamp(value):
    if not isinstance(value, str):
        raise ValueError("measured_at must be an ISO 8601 timestamp with timezone")
    dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if dt.tzinfo is None or dt.year < 1970 or dt > datetime.now(timezone.utc) + timedelta(days=1):
        raise ValueError("invalid timestamp: use timezone and a date between 1970 and tomorrow")
    return dt.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def validate(payload):
    if not isinstance(payload, dict) or payload.get("schema_version") != 1:
        raise ValueError("schema_version must be 1")
    device = payload.get("device_id")
    if not isinstance(device, str) or not 1 <= len(device.strip()) <= 100:
        raise ValueError("device_id must be 1-100 characters")
    rows = payload.get("records")
    if not isinstance(rows, list) or not 1 <= len(rows) <= 500:
        raise ValueError("records must contain 1-500 records")
    result = []
    for row in rows:
        if not isinstance(row, dict) or row.get("type") not in LIMITS:
            raise ValueError("supported types: weight, body_fat, steps, active_energy")
        unit, low, high = LIMITS[row["type"]]
        value = row.get("value")
        if row.get("unit") != unit or isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError("wrong unit or nonnumeric value for " + row["type"])
        if not math.isfinite(value) or not low <= value <= high:
            raise ValueError("value out of range for " + row["type"])
        if row["type"] == "steps" and value != int(value):
            raise ValueError("steps must be an integer")
        source = row.get("source")
        if not isinstance(source, str) or not 1 <= len(source.strip()) <= 200:
            raise ValueError("source must be 1-200 characters")
        at = timestamp(row.get("measured_at"))
        end = timestamp(row.get("end_at", row.get("measured_at")))
        if end < at:
            raise ValueError("end_at must not precede measured_at")
        # Value is deliberately excluded: corrections replace, retries deduplicate.
        identity = [device.strip(), source.strip(), row["type"], at, end]
        record_id = hashlib.sha256(json.dumps(identity, ensure_ascii=False).encode()).hexdigest()
        result.append(dict(id=record_id, device_id=device.strip(), source=source.strip(),
                           type=row["type"], value=float(value), unit=unit,
                           measured_at=at, end_at=end))
    return result


class Store:
    def __init__(self, path):
        self.path = str(path)
        with self.connect() as db:
            # New databases cluster by the paging cursor. Existing databases
            # keep their layout, avoiding a second full copy during upgrade.
            db.executescript("""
                CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS records (
                    id TEXT NOT NULL UNIQUE, seq INTEGER PRIMARY KEY, body TEXT NOT NULL);
            """)
            db.execute("INSERT OR IGNORE INTO meta VALUES ('server_id', ?)", (secrets.token_hex(16),))
            db.execute("INSERT OR IGNORE INTO meta VALUES ('seq', '0')")

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.path, timeout=15)
        try:
            with db:
                yield db
        finally:
            db.close()

    def ingest(self, payload):
        rows = validate(payload)  # Reject the whole batch before writing anything.
        changed = 0
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            seq = int(db.execute("SELECT value FROM meta WHERE key='seq'").fetchone()[0])
            for row in rows:
                body = json.dumps(row, ensure_ascii=False, sort_keys=True)
                old = db.execute("SELECT body FROM records WHERE id=?", (row["id"],)).fetchone()
                if old and old[0] == body:
                    continue
                seq += 1
                changed += 1
                db.execute("INSERT OR REPLACE INTO records VALUES (?, ?, ?)", (row["id"], seq, body))
            db.execute("UPDATE meta SET value=? WHERE key='seq'", (str(seq),))
        return {"accepted": len(rows), "changed": changed}

    def changes(self, cursor):
        with self.connect() as db:
            db.execute("BEGIN")
            high = int(db.execute("SELECT value FROM meta WHERE key='seq'").fetchone()[0])
            if cursor < 0 or cursor > high:
                raise ValueError("cursor out of range; reset Android sync cursor")
            server_id = db.execute("SELECT value FROM meta WHERE key='server_id'").fetchone()[0]
            # Ingest commits the records and high-water mark atomically.
            rows = []
            if cursor < high:
                rows = db.execute("SELECT seq, body FROM records WHERE seq>? ORDER BY seq LIMIT 500", (cursor,)).fetchall()
        next_cursor = rows[-1][0] if rows else cursor
        return {"schema_version": 1, "server_id": server_id, "cursor": next_cursor,
                "has_more": next_cursor < high, "records": [json.loads(row[1]) for row in rows]}


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(20)

    def log_message(self, *_):
        pass  # Never log tokens, health data or query strings.

    def reply(self, status, obj):
        data = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def authorized(self, role):
        ip = ipaddress.ip_address(self.client_address[0])
        if not (ip.is_private or ip.is_loopback):
            self.reply(403, {"error": "LAN clients only"})
            return False
        expected = "Bearer " + self.server.keys[role]
        supplied = self.headers.get("Authorization", "")
        if not hmac.compare_digest(supplied.encode(), expected.encode()):
            self.reply(401, {"error": "invalid " + role + " token"})
            return False
        return True

    def do_GET(self):
        url = urlsplit(self.path)
        if url.path == "/healthz":
            self.reply(200, {"status": "ok", "service": "chompass-health-bridge", "schema_version": 1})
        elif url.path == "/api/health/changes":
            if not self.authorized("read"):
                return
            try:
                cursor = int(parse_qs(url.query).get("cursor", ["0"])[0])
                self.reply(200, self.server.store.changes(cursor))
            except ValueError as exc:
                self.reply(400, {"error": str(exc)})
        else:
            self.reply(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/api/health/import":
            self.reply(404, {"error": "not found"})
            return
        if not self.authorized("upload"):
            return
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= MAX_BODY:
                self.reply(413, {"error": "body must be 1 byte to 2 MiB"})
                return
            payload = json.loads(self.rfile.read(size))
            self.reply(200, self.server.store.ingest(payload))
        except (ValueError, TypeError, OverflowError) as exc:
            self.reply(400, {"error": str(exc)})


def create_server(host, port, store, keys):
    server = ThreadingHTTPServer((host, port), Handler)
    server.daemon_threads = True
    server.store, server.keys = store, keys
    return server


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--data-dir", type=Path, default=Path(__file__).parent / ".local")
    args = parser.parse_args()
    os.umask(0o077)
    args.data_dir.mkdir(parents=True, exist_ok=True)
    keys_path = args.data_dir / "keys.json"
    if not keys_path.exists():
        keys_path.write_text(json.dumps({"upload": secrets.token_urlsafe(32), "read": secrets.token_urlsafe(32)}, indent=2))
    keys = json.loads(keys_path.read_text())
    store = Store(args.data_dir / "health.sqlite3")
    server = create_server(args.host, args.port, store, keys)
    print(f"Health bridge listening on {args.host}:{args.port}", flush=True)
    print(f"Connection check: http://<computer-LAN-IP>:{args.port}/healthz", flush=True)
    print(f"Private upload/read keys: {keys_path.resolve()}", flush=True)
    print("Local HTTP only. Use trusted Wi-Fi; do not expose this port to the Internet. Ctrl+C stops.", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
