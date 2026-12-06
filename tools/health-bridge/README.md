# Local health bridge

User setup: [详细中文 SOP](../../docs/HEALTH_BRIDGE_SOP.md).

```sh
python3 server.py
```

Python 3.9+; no dependencies. Default bind `0.0.0.0:8765`; local state under `.local/`.
The server creates private upload/read tokens in `.local/keys.json`; never commit that
directory. Use only a trusted LAN. This development HTTP server is not an Internet-facing
deployment. No CORS is enabled and no browser client is provided.

`GET /healthz` is an unauthenticated connection check (no personal data).
All health endpoints require role-specific bearer keys. A single server/database is
for one person. Do not share keys across different users.

```sh
python3 -m unittest -v test_server.py
```

Tests use disposable databases and loopback sockets; they do not upload sample health
data into the real `.local/` database. Protocol: [external-health v1](../../contracts/external-health/README.md).
