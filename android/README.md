# Android app (spec §5–§8)

Kotlin, Jetpack Compose, Camera2, Hilt, Room + SQLCipher, WorkManager, Retrofit, OpenCV (ArUco/QR), ML Kit OCR.

| Module | What's in it |
|---|---|
| `:core:measure` | Pure Kotlin measurement pipeline: linearise, torch-pair difference, homography, tape segmentation, quality gates, ratio → R_A. Golden-tested against the Python lab code |
| `:core:verdict` | Pure Kotlin threshold rules → PASS / MARGINAL / FAIL / RETAKE, worst-side overall |
| `:core:evidence` | Canonical JSON record, SHA-256, signature sealing/verification |
| `:core:capture` | Camera2: preview + luma analysis stream, locked exposure/ISO/WB/focus, torch OFF→ON pair; OpenCV ArUco + batch-QR detection |
| `:core:config` | Versioned config (thresholds, measure params, device profiles, card batches): fetched, cached, bundled seed for first run, staleness warning |
| `:core:data` | SQLCipher Room DB (append-only), Keystore device key + DB key, frame store (PGM), session/OTP login, sync + config workers |
| `:core:network` | Retrofit API client, token store, presigned frame uploader |
| `:feature:auth` · `:feature:inspect` · `:feature:history` | Login · guided capture → review (tap-to-confirm) → result → sign & save · list, filters, CSV/PDF export |
| `:app` | Hilt app, WorkManager wiring, navigation, home |

```
./gradlew test                     # pure core tests: runs with only a JDK
./gradlew assembleDebug            # needs an Android SDK (local.properties sdk.dir or ANDROID_HOME)
./gradlew assembleDebug -PapiUrl=https://api.example.in/
```

Without an SDK, `settings.gradle.kts` includes only the pure modules, so the core still builds and tests on a plain JDK.

**Device profiles gate measurement.** `Build.MODEL` must match a `device_profiles[].model` in the config, or the app shows "Device not calibrated". The seed config only has a `synth` profile: profile real phones during Phase 0.
