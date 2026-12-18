# Backend (spec §10)

FastAPI + SQLAlchemy. Postgres+PostGIS and S3-compatible storage in production (`docker compose up` at repo root); SQLite + local disk for development and tests.

```
pip install -r requirements.txt
python -m pytest -q                         # API tests (SQLite)
ADMIN_PHONE=+910000000001 uvicorn api.main:app --reload
python -m workers.jobs                      # signature re-verify + frame retention, hourly
python seed_demo.py                         # dev only: 14 signed demo inspections for the dashboard
```

| Endpoint | Who | Notes |
|---|---|---|
| `POST /auth/otp/request`, `/auth/otp/verify` | anyone | Users must be provisioned first. In `DEV_MODE=1` the code is returned in the response. 5 attempts per code, 5 min TTL |
| `POST /admin/orgs`, `/admin/users`, `PUT /vehicles/{plate}` | admin (supervisors may add inspectors to their org) | |
| `POST /devices`, `DELETE /devices/{id}` | any user | Register the Keystore P-256 public key; revoke when lost |
| `GET /config/latest`, `POST /config` | anyone / admin | Versioned, immutable config docs: thresholds, measure params, device profiles, card batches. Seed: `config/latest.json` |
| `GET /cards/{batch_id}` | anyone | Validity from `expires_on` |
| `POST /inspections` | inspector | Body `{record, record_hash, signature, device_id}`. `record` is the exact UTF-8 JSON the phone hashed (SHA-256) and signed (ECDSA P-256, DER, base64). Returns presigned frame upload URLs. Idempotent per record id; same id + different content → 409 |
| `PUT <upload url>` | phone | Frames straight to storage |
| `POST /inspections/{id}/complete` | uploader | Checks every frame exists and matches its hash in the signed record |
| `GET /inspections?plate=&from=&to=&verdict=&bbox=` · `GET /inspections/{id}` · `GET /vehicles/{plate}/history` · `GET /stats/summary` | scoped by role | admin: all · supervisor: own org · inspector: own · fleet_owner: own org's vehicles |
| `POST /inspections/{id}/dispute` | supervisor/admin | Holds frames past retention |

Records are append-only: corrections are new records with `corrects: <old id>`.
