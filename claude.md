# Tape-Truth — Mobile App Architecture

> **One line:** A phone app that measures whether a vehicle's retro-reflective tape actually reflects enough light, using the phone's own light, a calibrated reference card, and on-device vision, and saves a tamper-evident record of each verdict.

**Status:** Concept. Not yet validated on real tape. This document assumes **Phase 0 (validation) runs first** (see §12).

---

## 1. Design principles

1. **Measurement first, app second.** The camera pipeline is the product. Everything else is plumbing around one number: tape brightness ÷ reference brightness.
2. **Offline-first.** Highways, mill gates and rural RTOs have bad connectivity. Every inspection must complete and save with no network.
3. **On-device processing.** No image goes to a server to get a verdict. Faster, works offline, and fewer privacy problems.
4. **Evidence-grade records.** Every verdict can be audited later: raw frames, capture settings, device, card batch, threshold version and a cryptographic hash.
5. **Fail loudly, not silently.** If the capture is bad (glare, wrong distance, card not visible), the app says **"Retake"**, never a fake Pass or Fail.
6. **Config, not code.** Thresholds, device profiles and card batches come from versioned server config, so they can change without an app release.

---

## 2. Platform decision

| Option | Verdict | Why |
|---|---|---|
| **Native Android (Kotlin + CameraX/Camera2)** | **v1 — chosen** | Inspectors and fleet staff mostly use Android. Camera2 gives manual exposure, ISO, white balance, torch control and RAW on many devices. |
| Native iOS (Swift + AVFoundation) | v2 | Possible (torch + locked exposure), but less device variety to calibrate and a smaller user base in this market. |
| Flutter / React Native | UI only, later | Fine for screens, but the camera measurement path must stay native. Cross-platform camera plugins don't expose the low-level controls needed. |

**Shared core:** Write the image math (detection, ratio, quality gates) as a **platform-independent module**: Kotlin first, portable to C++/OpenCV or Kotlin Multiplatform when iOS arrives. Use the same module in the validation desktop tool (§12) so the lab and the app compute identical numbers.

---

## 3. System overview

```mermaid
flowchart LR
    subgraph Phone["Mobile App (Android)"]
        UI[UI Layer] --> INSP[Inspection Flow]
        INSP --> CAM[Capture Engine]
        CAM --> MEAS[Measurement Core]
        MEAS --> VER[Verdict Engine]
        VER --> EVD[Evidence Builder]
        EVD --> DB[(Local DB<br/>Room/SQLite)]
        DB --> SYNC[Sync Worker]
        CFG[Config Cache] --> MEAS
        CFG --> VER
    end

    subgraph Cloud["Backend"]
        API[REST API]
        API --> PG[(Postgres + PostGIS)]
        API --> OBJ[(Object Storage<br/>images)]
        API --> CONF[Config Service<br/>thresholds · device profiles · card batches]
        DASH[Web Dashboard<br/>supervisors · fleet owners]
        DASH --> API
    end

    SYNC <-->|HTTPS, when online| API
    CONF -->|versioned config| CFG
```

---

## 4. The reference card (hardware part of the system)

The card is what makes a phone measurement trustworthy. Design it so the software can find and verify it automatically.

```
┌──────────────────────────────────────┐
│ [ArUco]                     [ArUco]  │   ← 4 fiducial markers: give position,
│                                      │     distance and angle (pose)
│   ┌──────────────┐  ┌────────────┐   │
│   │ RETRO PATCH  │  │ WHITE      │   │   ← retro patch: known R_A (calibrated)
│   │ (known R_A)  │  │ DIFFUSE    │   │     diffuse patch: catches ambient light /
│   └──────────────┘  └────────────┘   │     exposure problems
│                                      │
│ [ArUco]     [QR: batch ID]  [ArUco]  │   ← QR holds batch ID → server lookup
└──────────────────────────────────────┘     of the calibrated R_A and expiry
```

- **ArUco markers** (square black-and-white codes that computers can locate precisely) let the app compute **distance and angle** from the photo. This replaces "stand at exactly 1.7 m" with live guidance.
- **Retro patch** is the actual reference. It must be retro-reflective, not just a white card, or the ratio won't cancel out the geometry.
- **Batch QR** links to a server record: patch R_A, manufacture date, expiry. Expired or unknown cards return **"Card invalid"**.
- Cards wear out and can be faked. Treat them like a consumable with a replacement schedule.

---

## 5. Mobile app — layered architecture

Clean Architecture, three layers. Dependencies point inward only.

```
┌─────────────────────────────────────────────────────────┐
│ PRESENTATION   Jetpack Compose screens + ViewModels      │
│                (Login, Home, Inspect, Result, History)    │
├─────────────────────────────────────────────────────────┤
│ DOMAIN         Pure Kotlin. No Android imports.          │
│                Use cases: RunInspection, EvaluateVerdict, │
│                BuildEvidence, SyncRecords                 │
│                Models: Inspection, Measurement, Verdict   │
├─────────────────────────────────────────────────────────┤
│ DATA           Camera (Camera2/CameraX), Room DB,         │
│                Retrofit API client, Keystore signer,      │
│                Config cache, ML Kit OCR                   │
└─────────────────────────────────────────────────────────┘
```

### 5.1 Modules (Gradle)

| Module | Responsibility |
|---|---|
| `:app` | Navigation, DI wiring (Hilt), entry point |
| `:feature:inspect` | Guided capture UI, live overlay, retake prompts |
| `:feature:history` | Past inspections, filters, export |
| `:feature:auth` | Phone OTP login, role selection |
| `:core:capture` | Camera control: locked exposure, torch on/off pair, frame delivery |
| `:core:measure` | **Pure image math.** Marker detection, tape segmentation, linearization, ratio, quality gates |
| `:core:verdict` | Threshold rules → Pass / Marginal / Fail / Retake |
| `:core:evidence` | Hashing, signing, record assembly |
| `:core:data` | Room DB, repositories, sync queue |
| `:core:network` | API client, auth tokens |
| `:core:config` | Downloads and caches versioned thresholds, device profiles, card batches |

`:core:measure` and `:core:verdict` have **zero Android dependencies** and are unit-testable on a laptop with saved images.

---

## 6. The measurement pipeline (the core)

```mermaid
flowchart TD
    A[Guided framing<br/>live ArUco pose overlay] --> B{Distance & angle<br/>in range for this device?}
    B -- no --> A
    B -- yes --> C[Lock exposure · ISO · WB · focus]
    C --> D[Frame 1: torch OFF]
    D --> E[Frame 2: torch ON]
    E --> F[Linearize<br/>RAW or inverse gamma]
    F --> G[Difference image = ON − OFF<br/>removes sunlight]
    G --> H[Locate card patches via ArUco]
    G --> I[Segment tape regions]
    H --> J[Quality gates]
    I --> J
    J -- fail --> R[RETAKE + reason]
    J -- pass --> K[Ratio = tape_signal / retro_patch_signal]
    K --> L[Estimated R_A = ratio × card R_A × geometry correction]
    L --> M[Verdict Engine]
```

### 6.1 Step-by-step

1. **Guided framing.** Live preview detects ArUco markers and estimates distance and angle. An overlay shows "Move closer / back / straighter" until both are inside the device's target window.
2. **Lock camera settings.** Exposure time, ISO, white balance and focus are locked *before* capture, so both frames are directly comparable.
3. **Torch pair.** Capture one frame with the torch off and one with it on, back to back (under 300 ms apart to limit hand shake). **Use the torch (continuous LED), not the flash pulse.** It's controllable on both Android and iOS and avoids flash-sync timing problems.
4. **Linearize.** Use RAW/DNG where the device supports it. Otherwise use YUV with a per-device inverse-gamma curve from the device profile. **Never compute ratios on gamma-encoded JPEG values.**
5. **Difference image.** ON − OFF leaves only the light the torch sent back, so sunlight cancels.
6. **Locate.** The ArUco corners give the exact pixel regions of the retro patch and diffuse patch.
7. **Segment tape.**
   - **v1:** In the difference image, retro tape is by far the brightest region. Use thresholding + connected components + shape filters (long strips), with a manual tap-to-confirm.
   - **v2:** A small on-device segmentation model (TFLite, ~1–3 MB), trained on images collected in v1.
8. **Quality gates** (§6.2).
9. **Ratio → estimated R_A.** Use the median of tape pixels divided by the median of retro-patch pixels, times the card batch R_A, with a small geometry correction from the device profile.

### 6.2 Quality gates (any failure → RETAKE with reason)

| Gate | Check | User message |
|---|---|---|
| Saturation | < 1% of tape or patch pixels at sensor max | "Too bright — step back" |
| Signal | Torch-ON minus OFF above a noise floor | "Too much sunlight — shade the card or move closer" |
| Pose | Distance and angle within device window | "Hold straighter" |
| Blur | Marker corner sharpness above threshold; frames aligned | "Hold still" |
| Card | All 4 markers found, batch QR valid and not expired | "Card not recognised / expired" |
| Coverage | Tape area above minimum pixel count | "Move closer to the tape" |

### 6.3 Why the distance depends on the phone

The **observation angle** (flash → tape → lens) is what retroreflection depends on.

```
target_distance = flash_to_lens_offset / tan(target_observation_angle)

Example: offset = 1.0 cm, target angle = 0.33°
         distance ≈ 0.010 / 0.00576 ≈ 1.74 m
```

Each device profile stores its `flash_lens_offset_mm`, so the app computes its own target distance. An unknown device gets **"Device not calibrated"** until it's profiled. Verify the exact angles to target against the AIS 090 test geometry during Phase 0.

---

## 7. Verdict engine

Pure function, fully determined by its inputs:

```kotlin
fun evaluate(m: Measurement, rules: ThresholdSet): Verdict
// Verdict = PASS | MARGINAL | FAIL | RETAKE(reason)
```

- `ThresholdSet` is **versioned** (e.g. `thresholds-2027.01`), so each record says which rules judged it.
- Thresholds apply **per tape colour** (white, yellow, red behave differently).
- **Marginal** is a deliberate band around the threshold that absorbs measurement uncertainty. Its width comes from Phase 0 error measurements, not a guess.
- Each vehicle side (rear, left, right) gets its own verdict. The overall verdict is the worst of them.

---

## 8. Evidence & integrity

A verdict that can't be trusted in a dispute is useless. Each record contains:

| Field | Purpose |
|---|---|
| Raw torch-OFF and torch-ON frames (or DNG) | Re-measure later |
| Capture settings (exposure, ISO, WB, focus) | Reproducibility |
| Device model + profile version | Calibration traceability |
| Card batch ID | Reference traceability |
| Pose (distance, angle) | Geometry check |
| Measurement values + threshold version | How the verdict was reached |
| GPS, device time, inspector ID, plate number | Context |
| **SHA-256 hash** of all of the above | Tamper evidence |
| **Signature** with a device key in Android Keystore | Proves which device made it |
| Server receipt timestamp (on sync) | Independent time anchor |

Records are **append-only**. A correction creates a new record that references the old one. Nothing is edited in place.

---

## 9. Data model

```mermaid
erDiagram
    ORGANISATION ||--o{ USER : has
    ORGANISATION ||--o{ VEHICLE : owns_or_inspects
    USER ||--o{ INSPECTION : performs
    VEHICLE ||--o{ INSPECTION : receives
    INSPECTION ||--o{ MEASUREMENT : contains
    INSPECTION }o--|| DEVICE_PROFILE : captured_with
    MEASUREMENT }o--|| CARD_BATCH : referenced_by
    INSPECTION }o--|| THRESHOLD_SET : judged_by

    INSPECTION {
        uuid id
        string plate_number
        float lat
        float lng
        datetime captured_at
        string overall_verdict
        string record_hash
        string device_signature
        string sync_status
    }
    MEASUREMENT {
        uuid id
        string side
        string tape_colour
        float ratio
        float est_ra
        string verdict
        string frame_off_uri
        string frame_on_uri
    }
    DEVICE_PROFILE {
        string model
        float flash_lens_offset_mm
        json gamma_curve
        bool raw_supported
        int version
    }
    CARD_BATCH {
        string batch_id
        float patch_ra
        date expires_on
    }
    THRESHOLD_SET {
        string version
        json rules
        date effective_from
    }
```

---

## 10. Backend

Keep it boring and small.

| Component | Choice | Notes |
|---|---|---|
| API | **FastAPI (Python)** | Shares Python/OpenCV code with the Phase 0 validation tooling |
| Database | **Postgres + PostGIS** | Location queries ("failures on NH-44 this month") |
| Images | S3-compatible object storage (e.g. Cloudflare R2) | Presigned upload URLs; the phone uploads directly |
| Auth | Phone OTP → JWT, role-based | Roles: inspector, fleet owner, supervisor, admin |
| Config service | Versioned JSON documents | Threshold sets, device profiles, card batches |
| Dashboard | Next.js web app | Supervisors: inspection map, failure rates. Fleet owners: their trucks' status |
| Jobs | Background worker | Re-verify signatures, recompute flagged records, expire cards |

### 10.1 Key endpoints

```
POST /auth/otp/request        POST /auth/otp/verify
GET  /config/latest           → thresholds, device profiles, card batches (with versions)
POST /inspections             → metadata + hash + signature; returns presigned upload URLs
PUT  <presigned URL>          → raw frames straight to object storage
POST /inspections/{id}/complete
GET  /inspections?plate=&from=&to=&verdict=&bbox=
GET  /vehicles/{plate}/history
GET  /cards/{batch_id}        → validity check
```

### 10.2 Sync

- Inspections save locally first with `sync_status = PENDING`.
- A WorkManager job syncs when a network is available, with retry and backoff.
- The server verifies the hash and signature on receipt and rejects mismatches.
- Config is pulled on app start and daily. The app works on cached config and warns if it's older than N days.

---

## 11. Security & privacy

- **Plate numbers + GPS + photos are personal data** under India's DPDP Act, 2023. Collect only what the verdict needs, state the purpose, and set a retention period (e.g. delete raw frames after N months unless a record is under dispute).
- Blur faces and background people in stored frames, or crop frames to the vehicle rear and card region.
- Encrypt the local DB (SQLCipher) and use TLS everywhere.
- Device keys live in Android Keystore and are revoked server-side when a device is lost.
- Use role-based access: fleet owners see only their own vehicles.

---

## 12. Build phases

| Phase | Goal | Deliverable | Exit criterion |
|---|---|---|---|
| **0 — Validate** | Prove the physics | **Lab capture app** (raw capture + CSV export, no UI polish) + desktop script using `:core:measure` logic | On ~10 tape samples × 3 phones vs a real retroreflectometer: correct pass/fail ranking every time, correlation r > 0.8 per phone |
| **1 — MVP** | One inspector, one flow | Android app: guided capture, verdict, local history, PDF/CSV export. No backend | 50 real trucks inspected; retake rate < 20% |
| **2 — Connected** | Records leave the phone | Backend, sync, evidence signing, config service, basic dashboard | Records survive a full sync round-trip with valid signatures |
| **3 — Scale** | Multiple orgs, more devices | Fleet-owner role, ML tape segmentation, 10+ device profiles, iOS | A pilot with one RTO, mill or fleet |

**Do not start Phase 1 until Phase 0 passes.** If the phone can't rank tapes correctly against a real meter, no amount of app polish saves it.

---

## 13. Repository layout

```
tape-truth/
├── android/
│   ├── app/
│   ├── feature/{inspect,history,auth}/
│   └── core/{capture,measure,verdict,evidence,data,network,config}/
├── backend/
│   ├── api/            # FastAPI routes
│   ├── models/         # SQLAlchemy + PostGIS
│   ├── services/       # signature verification, config, sync
│   └── workers/
├── dashboard/          # Next.js
├── validation/         # Phase 0
│   ├── capture-app/    # minimal Android raw-capture tool
│   ├── analysis/       # notebooks/scripts, same math as :core:measure
│   └── datasets/       # sample images + meter readings
├── card/               # reference card design files + ArUco IDs
└── docs/
    └── architecture.md # this file
```

---

## 14. Testing strategy

| Layer | How |
|---|---|
| `:core:measure` | Golden-image tests: saved frame pairs → expected ratio within tolerance |
| `:core:verdict` | Table-driven tests on threshold edges (just above, at, just below each threshold) |
| Capture | Instrumented tests on real devices: settings actually lock; torch timing is within budget |
| Evidence | Tamper tests: change one byte → hash/signature check fails |
| Sync | Offline → online cycles, duplicate uploads, partial uploads |
| Field | Same truck, 3 inspectors, 3 phones → verdict agreement rate |

---

## 15. Open questions

1. Which observation and entrance angles in AIS 090 should the phone imitate, and can a handheld phone get close enough?
2. Who manufactures and calibrates reference cards, and what does a card cost?
3. How much do weather, dirt and wet tape move the reading, compared with real night visibility?
4. Who is the first paying user: RTOs, fleet owners or mills? This changes which features come first.
5. What does a verdict need to hold up in a dispute with a vehicle owner?