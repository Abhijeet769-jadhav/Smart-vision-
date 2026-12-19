# SmartVision — Phase 1 Defect Fix & Stabilization Report

**Base Commit:** `68773a7cdb496a281610484a11658e986e368277`  
**Scope:** Approved Phase 1 defect fixes (`SV-01`, `SV-02`, `SV-03`, `SV-04`, `SV-12`, `SV-13`), repetitive alert backoff, latency diagnostics, and regression verification.  
**Unchanged by design:** Minimal 4-tab UI, Wi-Fi-only ESP32 communication (`192.168.55.21`), bundled YOLO26n models, fusion geometry, AI confidence thresholds, TTC thresholds, EMA gains, and Madgwick parameters.

---

## 1. Completed Fixes & Enhancements

| ID | Component | Fix Implemented | Status |
|---|---|---|---|
| `SV-01` (P0) | `WalkingAssistanceService.kt`, `GuidanceEngine.kt` | Annotated `WalkingAssistanceService` with `@AndroidEntryPoint`, injected `GuidanceEngine`, and routed `ACTION_STOP` to `guidanceEngine.stopWalkingAssistance(fromService = true)` before `stopForeground()` / `stopSelf()`. Updated `stopIntent` `PendingIntent` flags to `FLAG_IMMUTABLE \| FLAG_UPDATE_CURRENT`. `stopWalkingAssistance()` now calls `audioPriorityManager.clearAll()` before emitting the stop confirmation. | **Fixed & Build-Verified** (physical notification tap pending) |
| `SV-02` (P1) | `TofProcessor.kt` | Added `maxMissingRegionFrames = 3` expiry tracking per region (`LEFT`, `CENTRE`, `RIGHT`) so `ema*Mm`, `prev*Mm`, and `smooth*Speed` are cleared after 3 consecutive fully-invalid frames instead of retaining ghost distances indefinitely. | **Fixed & Unit-Tested** |
| `SV-03` (P1) | `WifiSensorProvider.kt` | Restricted stagnant-payload `ConnectionState.STALE` detection to cases where firmware explicitly supplies `sequence` or `timestamp_ms` that stop advancing for `>= 25` consecutive polls. Valid stationary payloads lacking those fields now stay `LIVE` while incrementing diagnostic `identicalPayloadCount`. | **Fixed & Unit-Tested** |
| `SV-04` (P1) | `WifiCameraManager.kt`, `PhoneCameraProvider.kt` | Timestamped camera frames at acquisition (`startMs` JPEG SOI arrival for ESP32 MJPEG; pre-conversion `elapsedRealtime` for CameraX) on the same monotonic `SystemClock.elapsedRealtime()` clock domain as ToF `receivedAtElapsedMs`. Decode latency is tracked separately (`lastDecodeLatencyMs`). | **Fixed & Build-Verified** |
| `SV-12` (P3) | `AndroidManifest.xml` | Removed stray leading whitespace on line 1 that blocked XML manifest parsing. | **Fixed & Build-Verified** |
| `SV-13` (P1) | `ObstacleAnalyzer.kt` | Updated `WarningVerbosity.CONCISE` to include reliable distance in metres (e.g., `"Caution. Person 0.9 metres directly ahead."`) while still withholding numeric distance when unreliably associated. | **Fixed & Unit-Tested** |
| Repetitive Alerts | `AudioPriorityManager.kt` | Added `lastMessageByKey` tracking with same-message repeat backoff (`sameMessageWarningBackoffMs = 6000 ms` for `P1`, `sameMessageAwarenessBackoffMs = 8000 ms` for `P4`). `P0_CRITICAL` keeps `criticalCooldownMs = 1200 ms`, and changed messages speak immediately after normal cooldown. | **Fixed & Unit-Tested** |
| Diagnostics & Latency | `EngineeringDiagnostics.kt`, `HardwareConnectionManager.kt`, `HardwareTestManager.kt`, `ObjectDetector.kt`, `GuidanceEngine.kt` | Preserved raw unfiltered 64-zone ToF distances/validity flags, added network selection/HTTP latency/freshness/frame age/Wi-Fi recovery/identical-payload counters, added `lastHazardToTtsDispatchMs`, added LiteRT runtime `inputDataType`/`outputDataType` reporting, and prepared the deferred `SyncFrameRecord` / `SyncFrameRecorder` / `OfflineReplaySource` contract. | **Implemented & Build-Verified** |

---

## 2. Latency Investigation Summary

End-to-end hazard latency spans these stages:
1. **ESP32 Sensor HTTP Poll (`WifiSensorProvider`)**: Target `100 ms` period (`30 ms` min delay after HTTP RTT) + network RTT (`lastHttpLatencyMs`).
2. **ESP32 Camera MJPEG Transfer & Decode (`WifiCameraManager`)**: Socket read + `ARGB_8888` `BitmapFactory.decodeByteArray` (`lastDecodeLatencyMs`, `currentFrameAgeMs()`).
3. **Local AI Inference (`ObjectDetector`, `SensorFusionEngine`)**: Previously measured on `Medium_Phone(AVD) - 16` x86_64 CPU (4 threads) at `92 ms` (`320p`), `92 ms` (`416p`), and `197 ms` (`640p`) on `bus.jpg`. Adaptive scheduling targets `280 ms` (`LITE`), `170 ms` (`BALANCED`), `120 ms` (`PERFORMANCE`), speeding up `× 0.7` (floor `80 ms`) when `< 1200 mm`.
4. **Fusion + Audio Dispatch (`ObstacleAnalyzer` → `GuidanceEngine` → `AudioPriorityManager`)**: Now measured via `GuidanceEngine.lastHazardToTtsDispatchMs`.
5. **TTS Synthesis & Bluetooth Earbuds Playback**: Platform/headset-dependent (A2DP vs. HFP/SCO); **must be measured on physical hardware**.

---

## 3. Verification & Build Outputs

- **Command:** `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease --no-daemon --offline`
- **Result:** **BUILD SUCCESSFUL** in `3m 15s`

### Unit Test Summary (`:app:testDebugUnitTest` — **26/26 PASSED**, `0` failures, `0` errors, `0` skipped)
| Suite | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| `com.smartvision.app.ai.AiAndFusionTest` | 7 | 0 | 0 | 0 |
| `com.smartvision.app.audio.AudioPriorityTest` | 2 | 0 | 0 | 0 |
| `com.smartvision.app.connectivity.TofAndImuTest` | 6 | 0 | 0 | 0 |
| `com.smartvision.app.connectivity.WifiSensorProviderTest` | 4 | 0 | 0 | 0 |
| `com.smartvision.app.navigation.NavigationAndHardwareLabTest` | 6 | 0 | 0 | 0 |
| `com.smartvision.app.presentation.UiAccessibilityTest` | 1 | 0 | 0 | 0 |

### Exact APK Artifacts
| Artifact | Exact Path | Size |
|---|---|---:|
| **Debug APK** | `C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\app\build\outputs\apk\debug\app-debug.apk` | `105,629,341 bytes` (`100.74 MB`) |
| **Release APK (R8, unsigned)** | `C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\app\build\outputs\apk\release\app-release-unsigned.apk` | `24,850,106 bytes` (`23.70 MB`) |
| **AndroidTest APK** | `C:\Users\chava\Documents\Codex\2026-09-27\SmartVision\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk` | `2,291,241 bytes` (`2.19 MB`) |

*(Existing lint report generated at `app/build/reports/lint-results-debug.html`; no build-blocking lint errors.)*

---

## 4. Modified & Added Files

**Production source files:**
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/smartvision/app/ai/ObjectDetector.kt`
- `app/src/main/java/com/smartvision/app/ai/ObstacleAnalyzer.kt`
- `app/src/main/java/com/smartvision/app/audio/AudioPriorityManager.kt`
- `app/src/main/java/com/smartvision/app/connectivity/HardwareConnectionManager.kt`
- `app/src/main/java/com/smartvision/app/connectivity/PhoneCameraProvider.kt`
- `app/src/main/java/com/smartvision/app/connectivity/TofProcessor.kt`
- `app/src/main/java/com/smartvision/app/connectivity/WifiCameraManager.kt`
- `app/src/main/java/com/smartvision/app/connectivity/WifiSensorProvider.kt`
- `app/src/main/java/com/smartvision/app/guidance/GuidanceEngine.kt`
- `app/src/main/java/com/smartvision/app/hardwarelab/EngineeringDiagnostics.kt` *(new)*
- `app/src/main/java/com/smartvision/app/hardwarelab/HardwareTestManager.kt`
- `app/src/main/java/com/smartvision/app/services/WalkingAssistanceService.kt`

**Test files:**
- `app/src/test/java/com/smartvision/app/ai/AiAndFusionTest.kt`
- `app/src/test/java/com/smartvision/app/audio/AudioPriorityTest.kt`
- `app/src/test/java/com/smartvision/app/connectivity/TofAndImuTest.kt`
- `app/src/test/java/com/smartvision/app/connectivity/WifiSensorProviderTest.kt`

**Audit & report files:**
- `SMARTVISION_PRE_VALIDATION_AUDIT.md`
- `SMARTVISION_CURRENT_PARAMETERS.json`
- `SMARTVISION_PHASE1_FIX_REPORT.md` *(new)*

---

## 5. Remaining Open Issues & Physical Testing Requirements

- **Open in Risk Register (deferred to next validation/intelligence phase):**
  - `SV-05` (P1): Region-level heuristic fusion vs. per-object 2D-to-3D ToF zone projection; `verticalOffsetFraction` unused.
  - `SV-06` (P2): `robustRegionMin` single-cell spike drop may miss thin vertical poles.
  - `SV-07` (P2): `cm.allNetworks.firstOrNull { TRANSPORT_WIFI }` deprecated lookup.
  - `SV-08` (P2): `ByteTracker` velocity unscaled by `dtSec`.
  - `SV-09` (P2): Auto `g` → `m/s²` heuristic (`0.4..3.5 g`) pending explicit firmware unit contract.
  - `SV-10` (P2): IMU calibration methods exist in code but are not exposed in UI; roll/pitch unused for tilt compensation.
  - `SV-11` (P2): Full JSONL/JPEG synchronized session recorder & offline replay player (contract prepared, implementation deferred).
  - `SV-14` (P2): Bundled `yolo26n_*_int8.tflite` assets are weight-only `INT8` (92 `INT8`, 528 `FLOAT32`, `FLOAT32` I/O tensors).
- **Physical Testing Required (Not Yet Verified on Hardware):**
  1. Install `app-debug.apk` on the target physical Android phone and verify notification **Stop** shuts down camera, fusion, and audio (`SV-01`).
  2. Supply the final flashed ESP32-S3 `.ino` firmware confirming exact `/sensors` JSON schema, IMU units, camera resolution/JPEG quality, and whether `sequence`/`timestamp_ms` can be emitted.
  3. Stationary 10-minute bench test confirming valid stationary ToF/IMU stays `LIVE` (`SV-03`) and measuring actual HTTP RTT, MJPEG FPS, decode ms, and sensor-to-TTS alert delay.
  4. Physical 3-distance ToF check (`0.5 m`, `1.2 m`, `2.5 m`), L/C/R mounting orientation check, vanished-obstacle clearing (`SV-02`), and thin-pole test (`SV-06`).
  5. Live Bluetooth earbuds TTS audio routing, same-message backoff comfort check, and supervised concurrent Google Maps + background walking assistance test.
