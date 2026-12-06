# External health bridge v1

Single-person, local-only ingestion. This is a separate transport; it does not change diary,
body-metrics or WebDAV contracts. The PWA does not implement this transport.

POST `/api/health/import`, `Authorization: Bearer <upload key>`:

```json
{"schema_version":1,"device_id":"my-iphone","records":[{"type":"weight","value":70.5,"unit":"kg","measured_at":"2026-12-01T08:00:00+08:00","source":"Mi Home"}]}
```

`records`: 1–500 items, request max 2 MiB. `device_id`: nonblank string ≤100 chars;
`source`: nonblank string ≤200 chars. Timestamp must include a timezone and must be
between 1970 and tomorrow. Optional `end_at` defaults to `measured_at`, must not precede it.
All values must be finite JSON numbers, not localized strings or booleans.

| type | exact unit | inclusive value bounds |
|---|---|---|
| weight | kg | 20–500 |
| body_fat | % | 3–65 (20.5 means 20.5%, not 0.205) |
| steps | count | 0–200000, integer |
| active_energy | kcal | 0–30000 |

All records are validated before a transaction. HTTP 200 returns `{accepted,changed}`;
invalid batches return 400 without writes, oversized bodies 413, bad role/token 401.
Unknown types are rejected. These are adult-oriented bounds inherited from body import.

IDs are SHA-256 of the JSON array `[trimmed device_id, trimmed source, type, UTC start,
UTC end]` (`json.dumps(..., ensure_ascii=False)`, default separators). UTC timestamps
are normalized to millisecond ISO 8601 with Z. Value does not affect identity; changed
values replace earlier values. Same identity uploaded twice is a no-op. Do not change
the device/source labels between runs or mix aggregated totals with individual samples.
Records with identical source/type/start/end are treated as the same measurement.

GET `/api/health/changes?cursor=0`, `Authorization: Bearer <read key>`:

```json
{"schema_version":1,"server_id":"persistent-random-id","cursor":1,"has_more":false,"records":[{"id":"64-lowercase-hex","device_id":"my-iphone","type":"weight","value":70.5,"unit":"kg","measured_at":"2026-12-01T00:00:00.000Z","end_at":"2026-12-01T00:00:00.000Z","source":"Mi Home"}]}
```

Sequence increments only on changes. Up to 500 latest record states per page, sorted by
sequence. `cursor` is the sequence of the final returned row, or the input cursor when
empty. `has_more` is evaluated in the same read transaction. Updates move a row to a
new sequence. An out-of-range cursor returns 400. A different database has a different
`server_id`; Android refuses to silently join it to old sync progress. Reset the cursor
explicitly after moving to a new/rebuilt database. Android persists cursor only after
body-repository imports and the provenance cache; interrupted pages replay safely.

This version is upsert-only: Health sample deletions are not propagated. There is no
automatic upload, automatic Android pull, write-back to Health Connect, account service,
remote delete API, or health-to-Coach automatic activity integration. Weight/body fat use
existing repository import paths (including profile updates). Activities are displayed
by local start date and source, not injected into calorie budgets. Credentials reside in
Android encrypted KeyStore; the bridge cache resides in `noBackupFilesDir`.

Fixtures: `testdata/parity/external_health/{upload,page}-v1.json`, used by Python server
and Kotlin decoder tests. See `upload-v1.schema.json` for the upload JSON schema.
