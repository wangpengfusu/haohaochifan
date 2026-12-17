import copy
from contextlib import closing
import json
import sqlite3
from pathlib import Path
import tempfile
import threading
import unittest
from urllib.request import Request, urlopen
from urllib.error import HTTPError

from server import Store, validate, create_server

FIXTURES = Path(__file__).resolve().parents[2] / "testdata/parity/external_health"


class StoreTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "health.sqlite3"
        self.store = Store(self.path)
        self.payload = json.loads((FIXTURES / "upload-v1.json").read_text())

    def test_shared_fixture(self):
        self.store.ingest(self.payload)
        expected = json.loads((FIXTURES / "page-v1.json").read_text())
        page = self.store.changes(0)
        for key in ("schema_version", "cursor", "has_more", "records"):
            self.assertEqual(expected[key], page[key])

    def test_retry_correction_and_restart(self):
        self.assertEqual(4, self.store.ingest(self.payload)["changed"])
        self.assertEqual(0, self.store.ingest(self.payload)["changed"])
        self.payload["records"][0]["value"] = 72
        self.assertEqual(1, self.store.ingest(self.payload)["changed"])
        delta = Store(self.path).changes(4)
        self.assertEqual(1, len(delta["records"]))
        self.assertEqual(72, delta["records"][0]["value"])
        self.assertEqual(4, len(self.store.changes(0)["records"]))

    def test_existing_database_keeps_its_cursor_and_accepts_corrections(self):
        path = Path(self.temp.name) / "old.sqlite3"
        with closing(sqlite3.connect(path)) as db:
            db.execute("CREATE TABLE records (id TEXT PRIMARY KEY, seq INTEGER NOT NULL, body TEXT NOT NULL)")
        old = Store(path)
        old.ingest(self.payload)
        first = old.changes(0)
        reopened = Store(path)
        self.assertEqual([], reopened.changes(first["cursor"])["records"])
        self.payload["records"][0]["value"] = 72
        self.assertEqual(1, reopened.ingest(self.payload)["changed"])
        delta = reopened.changes(first["cursor"])
        self.assertEqual(first["server_id"], delta["server_id"])
        self.assertEqual(first["cursor"] + 1, delta["cursor"])
        self.assertEqual([72], [record["value"] for record in delta["records"]])

    def test_new_database_pages_by_sequence_without_sorting(self):
        with self.store.connect() as db:
            columns = db.execute("PRAGMA table_info(records)").fetchall()
        self.assertEqual(["seq"], [col[1] for col in columns if col[5]])

    def test_timezone_normalization_deduplicates(self):
        self.store.ingest(self.payload)
        self.payload["records"][0]["measured_at"] = "2026-12-01T00:00:00Z"
        self.assertEqual(0, self.store.ingest(self.payload)["changed"])

    def test_invalid_batch_is_atomic(self):
        self.payload["records"][-1]["unit"] = "kJ"
        with self.assertRaises(ValueError):
            self.store.ingest(self.payload)
        self.assertEqual([], self.store.changes(0)["records"])

    def test_invalid_values_and_time(self):
        for field, value in [("value", True), ("value", float("nan")), ("value", -1),
                             ("value", "70"), ("measured_at", "2026-12-01T08:00:00"),
                             ("source", ""), ("type", "sleep")]:
            with self.subTest(field=field, value=value):
                payload = copy.deepcopy(self.payload)
                payload["records"][0][field] = value
                with self.assertRaises(ValueError):
                    validate(payload)

    def test_pagination_and_invalid_cursor(self):
        for batch in range(2):
            payload = copy.deepcopy(self.payload)
            row = payload["records"][0]
            payload["records"] = [dict(row, source=f"source-{batch}-{i}") for i in range(300)]
            self.store.ingest(payload)
        page = self.store.changes(0)
        self.assertEqual(500, len(page["records"]))
        self.assertTrue(page["has_more"])
        last = self.store.changes(page["cursor"])
        self.assertEqual(100, len(last["records"]))
        self.assertFalse(last["has_more"])
        with self.assertRaises(ValueError):
            self.store.changes(601)

    def test_http_permissions_and_roundtrip(self):
        server = create_server("127.0.0.1", 0, self.store, {"upload": "writer", "read": "reader"})
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        def cleanup():
            server.shutdown()
            server.server_close()
            thread.join()
        self.addCleanup(cleanup)
        base = f"http://127.0.0.1:{server.server_port}"
        def call(path, token=None, data=None):
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + token
            request = Request(base + path, headers=headers,
                              data=json.dumps(data).encode() if data is not None else None)
            with urlopen(request, timeout=3) as response:
                return json.load(response)
        self.assertEqual("ok", call("/healthz")["status"])
        for path, token, data in [("/api/health/changes", None, None),
                                  ("/api/health/changes", "writer", None),
                                  ("/api/health/import", "reader", self.payload)]:
            with self.assertRaises(HTTPError) as ctx:
                call(path, token, data)
            self.assertEqual(401, ctx.exception.code)
        self.assertEqual(4, call("/api/health/import", "writer", self.payload)["changed"])
        self.assertEqual(4, len(call("/api/health/changes", "reader")["records"]))


if __name__ == "__main__":
    unittest.main()
