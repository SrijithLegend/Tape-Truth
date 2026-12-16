# Tape-Truth

Phone app that measures whether a vehicle's retro-reflective tape reflects enough light. It uses the phone's own torch, a calibrated reference card and on-device vision, and saves a tamper-evident record of each verdict.

The architecture spec is [claude.md](claude.md). This repo implements it end to end.

| Path | What | Check |
|---|---|---|
| [validation/](validation/) | **Phase 0**: Python measurement core, `analyze.py` exit-criterion report, golden vectors, lab capture app | `cd validation/analysis && python -m pytest -q` |
| [card/](card/) | Reference card layout generator (ArUco + retro/diffuse patches + batch QR) | `python card/make_card.py DEV-0001` |
| [android/](android/) | Inspection app: Kotlin, Compose, Camera2, Hilt, SQLCipher Room, WorkManager | `cd android && ./gradlew test assembleDebug` |
| [backend/](backend/) | FastAPI: OTP/JWT, config service, signed-record ingest, presigned frame uploads, role-scoped queries, workers | `cd backend && python -m pytest -q` |
| [dashboard/](dashboard/) | Next.js: stats, inspection map, filters, record detail, dispute, vehicle history | `cd dashboard && npm install && npm run build` |
| [docker-compose.yml](docker-compose.yml) | Postgres+PostGIS, MinIO, API, worker, dashboard | `docker compose up --build` |

## How the pieces fit

1. **Measure** (`:core:measure`, twin of `validation/analysis/tapetruth/measure.py`): locked-exposure torch-OFF/ON pair → linearise → difference image (sunlight cancels) → card located by ArUco → tape segmented → quality gates (any failure is **Retake**, never a fake verdict) → `R_A ≈ tape/retro-patch × card R_A`.
2. **Judge** (`:core:verdict`): versioned per-colour thresholds → PASS / MARGINAL / FAIL / RETAKE. Overall is the worst side.
3. **Seal** (`:core:evidence`): canonical JSON with frame hashes, settings, pose, device, card batch and threshold version → SHA-256 → ECDSA signature from an Android Keystore key.
4. **Sync**: saved offline first. WorkManager uploads the exact signed bytes. The server re-checks hash and signature, then the frame hashes after the presigned upload. Records are append-only: corrections are new records.

The Python and Kotlin measurement code are pinned together by `validation/datasets/golden/cases.json`. The Kotlin test replays it and must match Python to 1e-6.

## Before real use

- **Run Phase 0 first** (spec §12). The thresholds in `backend/config/latest.json` are placeholders, and the marginal band must come from measured error.
- **Profile each phone model.** The app blocks measurement ("Device not calibrated") until `device_profiles` has its `Build.MODEL`, flash-to-lens offset and gamma curve.
- Production: set `DEV_MODE=0` (no OTP in responses), a 32+ character `JWT_SECRET`, and a real SMS gateway in `backend/services/auth.py`.
