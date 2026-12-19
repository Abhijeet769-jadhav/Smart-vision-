# SmartVision — Pre-Validation Technical Audit

**Audit Type:** Read-Only Technical Audit (No source files modified)  
**Repository Path:** `C:\Users\chava\Documents\Codex\2026-09-27\SmartVision`  
**Reported Baseline Commit:** `68773a7`  
**Current HEAD Commit:** `68773a7cdb496a281610484a11658e986e368277` (`Stabilize startup, simplify 4-tab UI, and align ESP32 Wi-Fi protocol`)  
**Uncommitted Changes:**  
- Modified: `app/src/main/AndroidManifest.xml` (1 stray leading space on line 1 before `<?xml version="1.0" encoding="utf-8"?>`)  
- Untracked: `.kotlin/`, `app/hs_err_pid18784.log`, `app/hs_err_pid2012.log`, `app/hs_err_pid2348.log`, `hs_err_pid3184.log` (historical JVM crash logs)  
**Firmware File Status:** `Integration_code(1).ino` is **not present** in the repository. Hardware behavior below is derived strictly from the Android implementation and previously provided firmware specifications.

---

## 1. Executive Summary

SmartVision is a clean, locally executed Android assistive prototype targeting API 29–35 (`compileSdk = 35`, `minSdk = 29`, `targetSdk = 35`, Kotlin `2.0.21`, Jetpack Compose BOM `2024.11.00`, Hilt `2.52`, LiteRT `1.4.2`). All core AI inference (YOLO26n INT8), tracking, ToF filtering, IMU orientation estimation, sensor fusion, risk grading, and TTS dispatch execute locally on the smartphone with zero paid cloud AI or routing APIs.

**Overall Readiness:** **READY FOR BENCH / CONTROLLED INDOOR VALIDATION — NOT YET READY FOR UNSUPERVISED FIELD TESTING.**

Key pre-validation blockers discovered by code inspection:
1. **P0 — `WalkingAssistanceService` Stop Action Is Disconnected From `GuidanceEngine`:** Tapping `"Stop"` in the foreground notification calls `stopSelf()` only; it does **not** stop `SensorFusionEngine`, camera streaming, or audio alerts (`WalkingAssistanceService.kt:26-30`).
2. **P1 — `TofProcessor.adaptiveSmooth()` Retains Stale Region Distances Indefinitely:** When a region (`LEFT`, `CENTRE`, or `RIGHT`) loses all valid zones (`raw == null`), it returns `previous` unchanged (`TofProcessor.kt:148`). A disappeared obstacle can continue triggering warnings as long as any other zone in the 8×8 frame remains valid.
3. **P1 — `WifiSensorProvider` Stagnant Payload Detection False-Positives on Stationary Hardware:** Comparing raw JSON strings for `STAGNANT_LIMIT = 25` consecutive polls (~2.5 s) without firmware sequence/timestamp fields flags valid stationary readings as `ConnectionState.STALE` (`WifiSensorProvider.kt:296-303`).
4. **P1 — No Synchronized Recording, Offline Replay, or Ground-Truth Benchmarking:** There is no synchronized Camera+ToF+IMU logger or replay harness to tune FOV alignment, thresholds, or latency objectively.
5. **P1 — Region-Level Heuristic Fusion Only (Not Individual Object-Level Depth):** `ObstacleAnalyzer` pairs a detection with the region minimum (`LEFT`/`CENTRE`/`RIGHT`) only when `sameDirCount == 1`, box area `>= 2.5%`, and `|gyroZ| <= 120 °/s`. `ImuFilter` roll/pitch/yaw are **not** used for geometric projection compensation.
6. **P2 — Hardcoded Single Wi-Fi Network Lookup & Foreground-Only Background Verification:** Both `WifiSensorProvider` and `WifiCameraManager` bind to `cm.allNetworks.firstOrNull { hasTransport(TRANSPORT_WIFI) }`. Concurrent Google Maps background coexistence has **not** been validated on a physical smartphone (commit `68773a7` reverted the earlier background-navigation refactor).

---

## 2. Current Implementation Inventory (Audit 1)

### 2.1 Git History (Last 5 Commits)
| Commit | Summary |
|---|---|
| `68773a7` | Stabilize startup, simplify 4-tab UI, and align ESP32 Wi-Fi protocol (**HEAD**) |
| `2c385e7` | Fix delayed process exit by deferring Moonshine ASR and adding LMK guards |
| `fba0d19` | Upgrade SmartVision: YOLO26n INT8, ByteTrack, Madgwick, Sherpa-ONNX KWS/ASR, Google Maps intents, Wi-Fi glasses |
| `331f9ca` | Remove production simulation and auto-BLE, complete real hardware integration, settings cleanup, About SmartVision |
| `b43e440` | Align WifiSensorProvider and WifiCameraManager with ESP32-S3 port 81/82 firmware JSON API |

### 2.2 Build Configuration & Dependencies
- **App ID / Version:** `com.smartvision.app`, `versionCode = 1`, `versionName = "1.0.0-prototype"` (`app/build.gradle.kts:13-18`).
- **SDKs & Java:** `compileSdk = 35`, `minSdk = 29` (Android 10), `targetSdk = 35`, JVM `17`.
- **Release Optimization:** `isMinifyEnabled = true`, `isShrinkResources = true`, `abiFilters = ["arm64-v8a", "armeabi-v7a"]`, `noCompress = ["tflite", "lite"]`.
- **Core Libraries (`gradle/libs.versions.toml`):** AGP `8.7.3`, Kotlin `2.0.21`, KSP `2.0.21-1.0.28`, Hilt `2.52`, Compose BOM `2024.11.00`, Navigation Compose `2.8.4`, Coroutines `1.9.0`, CameraX `1.4.0`, LiteRT `1.4.2` (`litert`, `litert-support`, `litert-gpu`, `litert-gpu-api`), Play Services Location `21.3.0`, OkHttp `4.12.0`, DataStore Preferences `1.1.1`.
- **Testing Libraries:** JUnit `4.13.2`, Robolectric `4.14.1`, `kotlinx-coroutines-test 1.9.0`, `androidx.test:core 1.6.1`, `androidx.test.ext:junit 1.2.1`, Espresso `3.6.1`, Compose UI Test.
- **Permissions (`AndroidManifest.xml`):** `BLUETOOTH_CONNECT`, `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_NETWORK_STATE`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `VIBRATE`, `CAMERA`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`.
- **Network Security (`res/xml/network_security_config.xml`):** `cleartextTrafficPermitted="true"` globally so configurable private LAN ESP32 IPs work in release builds, guarded in app code by `LocalNetworkGuard.CleartextLocalOnlyInterceptor` (permits RFC1918/link-local/loopback only for OkHttp requests).

### 2.3 Implemented Modules & Status
| Package | Files | Status |
|---|---|---|
| `core/` | `AppConfig.kt`, `AppModule.kt`, `LocalNetworkGuard.kt`, `PerformanceProfileManager.kt`, `PermissionHelper.kt`, `TimeUtils.kt` | **IMPLEMENTED** |
| `data/` | `SettingsRepositoryImpl.kt` (DataStore) | **IMPLEMENTED** |
| `domain/` | `AudioGuidanceModels.kt`, `ConnectionState.kt`, `HardwareLabModels.kt`, `NavigationModels.kt`, `PerceptionModels.kt`, `SensorModels.kt`, `Providers.kt` | **IMPLEMENTED** |
| `connectivity/` | `WifiSensorProvider.kt`, `WifiCameraManager.kt`, `PhoneCameraProvider.kt`, `HardwareConnectionManager.kt`, `TofProcessor.kt`, `ImuFilter.kt` | **IMPLEMENTED (Hardware unverified)** |
| `ai/` | `ObjectDetector.kt`, `ModelManager.kt`, `ImagePreprocessor.kt`, `DetectionPostprocessor.kt`, `ObstacleAnalyzer.kt`, `SensorFusionEngine.kt`, `tracking/ByteTracker.kt` | **IMPLEMENTED & EMULATOR TESTED (Detection)** |
| `audio/` | `AudioPriorityManager.kt`, `BluetoothAudioManager.kt`, `TextToSpeechManager.kt`, `SpeechRecognitionManager.kt` | **IMPLEMENTED (BT earbuds unverified)** |
| `guidance/` | `AlertManager.kt`, `GuidanceEngine.kt`, `VoiceIntentParser.kt` | **IMPLEMENTED** |
| `navigation/` | `LocationManager.kt`, `GoogleMapsNavigationLauncher.kt`, `NavigationEngine.kt` | **IMPLEMENTED (Field unverified)** |
| `hardwarelab/` | `HardwareTestManager.kt`, `ComponentTesters.kt`, `SelfTestRunner.kt`, `DiagnosticReportExporter.kt` | **IMPLEMENTED** |
| `services/` | `WalkingAssistanceService.kt` | **PARTIAL (Notification shell only)** |
| `presentation/` | `SmartVisionApp.kt`, `SmartVisionViewModel.kt`, `HomeScreen.kt`, `DevicesScreen.kt`, `NavigationScreen.kt`, `HardwareLabScreen.kt`, `AboutScreen.kt`, `SmartVisionComponents.kt`, `Theme.kt`, `Color.kt` | **IMPLEMENTED & EMULATOR TESTED** |

### 2.4 Dummy, Simulated, Unused, or Incomplete Code Check
- **Production simulation / fake data:** **None present.** `UnavailableSensorProvider` returns `ConnectionState.DISCONNECTED` in `PHONE_CAMERA_ONLY` mode and never fabricates sensor values (`HardwareConnectionManager.kt:30-41`).
- **Stray / unused manifest permissions:** `WAKE_LOCK` is declared (`AndroidManifest.xml:29`) though no `PowerManager.WakeLock` is currently acquired in code. `CHANGE_NETWORK_STATE` is declared (`AndroidManifest.xml:11`) though no `ConnectivityManager.requestNetwork()` call is used. `androidx-camera-view` is in `build.gradle.kts:93`.
- **Legacy config fields kept in `AppSettings`:** `performanceProfile`, `preferGpuAcceleration`, `warningVerbosity`, `detectionConfidenceThreshold`, `alertCooldownMs`, `criticalCooldownMs`, and `calibration` exist in `AppConfig.kt` with no UI screen to mutate them (intentional minimal-UI simplification).

---

## 3. Actual System Architecture & Threading

```text
SmartVisionApplication (onTrimMemory/onLowMemory -> ObjectDetector.releaseActiveInstance())
  └── Hilt @Singleton Graph
       ├── HardwareConnectionManager (CoroutineScope: SupervisorJob + Dispatchers.Default)
       │    ├── WifiSensorProvider (CoroutineScope: SupervisorJob + Dispatchers.IO, OkHttp poll ~10 Hz)
       │    │    └── ImuFilter (6-DoF Madgwick quaternion AHRS)
       │    ├── WifiCameraManager (CoroutineScope: SupervisorJob + Dispatchers.IO, OkHttp MJPEG stream)
       │    └── PhoneCameraProvider (CameraX diagnostic fallback, WeakReference<LifecycleOwner>)
       ├── PerformanceProfileManager (event-driven Thermal API + ActivityManager.MemoryInfo)
       ├── SensorFusionEngine (CoroutineScope: SupervisorJob + Dispatchers.Default)
       │    ├── Single daemon thread: Executors.newSingleThreadExecutor("SmartVision-AI")
       │    ├── ModelManager -> ObjectDetector (LiteRT Interpreter, XNNPACK CPU / optional GPU)
       │    ├── ByteTracker (two-stage IoU + smoothed velocity/area expansion)
       │    ├── TofProcessor (8x8 -> L/C/R, spike rejection, Adaptive EMA, closing speed, TTC)
       │    └── ObstacleAnalyzer (spatial-temporal fusion + dynamic risk engine)
       ├── GuidanceEngine (CoroutineScope: SupervisorJob + Dispatchers.Default)
       │    ├── WalkingAssistanceService (foregroundServiceType="connectedDevice", notification shell)
       │    ├── AlertManager -> AudioPriorityManager (PriorityQueue P0..P4 + cooldowns) -> TextToSpeechManager
       │    ├── BluetoothAudioManager (AudioDeviceCallback, transient ducking focus)
       │    ├── SpeechRecognitionManager (on-demand Android SpeechRecognizer, MainLooper Handler)
       │    └── VoiceIntentParser (12 deterministic intents)
       └── NavigationEngine (CoroutineScope: SupervisorJob + Dispatchers.IO)
            ├── LocationManager (FusedLocationProvider + native fallback)
            └── GoogleMapsNavigationLauncher (google.navigation:q=<dest>&mode=w)
```

---

## 4. ESP32 & Wi-Fi Communication Audit (Audit 2)

- **Source Files:** `WifiSensorProvider.kt`, `WifiCameraManager.kt`, `HardwareConnectionManager.kt`, `AppConfig.kt`.
- **Network Mode & Routing:** Both providers share an `OkHttpClient` bound via `builder.socketFactory(wifiNet.socketFactory)` to the first `Network` returned by `cm.allNetworks.firstOrNull { caps.hasTransport(TRANSPORT_WIFI) }` (`WifiSensorProvider.kt:137-152`, `WifiCameraManager.kt:84-99`).
  - *Limitation:* Does not verify which Wi-Fi network reaches the ESP32 if multiple exist, and uses deprecated `cm.allNetworks`.
- **Sensor Endpoint:** `GET http://<host>/sensors` (default host `192.168.55.21`, port `80`).
- **Accepted Primary JSON Schema:**
  ```json
  { "distance": [64 ints in mm], "ax": 0.01, "ay": 0.02, "az": 1.00, "gx": 0.5, "gy": -0.2, "gz": 12.0 }
  ```
  Also accepts optional extended keys (`sequence`, `timestamp_ms`, `tofReady`, `imuReady`, `cameraReady`, `distanceZones`, `tof.distance_mm`, `tof.validity`, `accelerometer`, `gyroscope`, `imu`).
- **Camera Endpoint:** `GET http://<host>:81/stream` (`multipart/x-mixed-replace` JPEG stream). Single-frame capture (`captureSingleFrame()`) reuses live frame `< 2_000 ms` old or opens `/stream` for `maxFrames = 1`. **No `/capture` endpoint is assumed.**
- **Camera Frame Validation:** Manual SOI (`0xFF 0xD8`) to EOI (`0xFF 0xD9`) byte scan (`WifiCameraManager.kt:167-196`); accepts frames in `256 B .. 512 KB`; decodes to `ARGB_8888` `Bitmap`; emits latest frame only via `MutableStateFlow` (drops older frames).
- **Polling & Timeouts:**
  - Sensor polling loop targets `100 ms` period (`delay((100L - elapsed).coerceAtLeast(30L))`), i.e., **~10 Hz max** (lower if HTTP latency > 70 ms).
  - Sensor HTTP timeouts: `connectTimeout = 2500 ms`, `readTimeout = 2500 ms` (`probeOnce` scan uses `900 ms`).
  - Camera HTTP timeouts: `connectTimeout = 4000 ms`, `readTimeout = 5000 ms`.
  - Camera retry backoff: up to `6` attempts, delay `(retryCount * 1000L).coerceAtMost(4000L)`. `ConnectionState.ERROR` at attempt `4`.
  - Sensor error state: `STALE` after `2` consecutive errors (when previously `LIVE`), `ERROR` after `4` consecutive errors.
- **Timestamps & Synchronization:**
  - If firmware omits `timestamp_ms`, `WifiSensorProvider` assigns `(nowElapsedMs - startedElapsedMs)` (Android arrival time, **not** hardware capture time).
  - Camera frame timestamp is set to `SystemClock.elapsedRealtime()` **after** JPEG decode finishes (`WifiCameraManager.kt:218, 235`), introducing decode + Wi-Fi transfer latency skew relative to sensor timestamps.
  - **No NTP/clock sync** exists between ESP32 and Android.
- **Packet Sequence & Drop Detection:** `estimatedPacketLossPercent` exists on `SensorFrame` (`SensorModels.kt:129`) but is **never populated** (always `0f`). When firmware omits `sequence`, Android increments a local counter.
- **Stagnant Stationary Bug (CONFIRMED):** `WifiSensorProvider.kt:296-303` hashes `rawJson.trim()`. If `>= 25` consecutive polls (~2.5 s) return the exact same string (common for stationary ToF/IMU if rounded), both `tof` and `imu` are nulled out and state becomes `ConnectionState.STALE`.
- **Camera vs. Sensor Contention:** Unknown without live ESP32 profiling; requires hardware bench test with both `:81/stream` and `/sensors` active simultaneously.

---

## 5. AI Object Detection Audit (Audit 3)

- **Source Files:** `ObjectDetector.kt`, `ModelManager.kt`, `ImagePreprocessor.kt`, `DetectionPostprocessor.kt`.
- **Bundled Model Assets (`app/src/main/assets/`):**
  - `models/yolo26n_320_int8.tflite` — `3,100,689 bytes` (2.96 MB)
  - `models/yolo26n_416_int8.tflite` — `3,135,889 bytes` (2.99 MB)
  - `models/yolo26n_640_int8.tflite` — `3,252,330 bytes` (3.10 MB)
  - `labels/coco_labels.txt` — `621 bytes` (80 COCO classes)
- **Model Export / Tensor Contract:** End-to-end NMS-free `[1, 300, 6]` output (`x1, y1, x2, y2, conf, classId`) with `FLOAT32` RGB `[0.0, 1.0]` letterbox input (`Color.rgb(114, 114, 114)` padding). `ObjectDetector` queries runtime tensor shapes via `interp.getInputTensor(0).shape()` and `getOutputTensor(0).shape()`, and supports both transposed `[84, N]` and `[N, 6]`/`[N, 84]` layouts.
  - *Note:* Quantization label `"INT8"` is inferred from the filename containing `"int8"` (`ObjectDetector.kt:198-200`), not read from `Tensor.dataType()`. Input/output tensors are treated as `FLOAT32` (`ByteBuffer` 4 bytes/float).
- **Preprocessing (`ImagePreprocessor.kt`):** Aspect-preserving letterbox to square `inputSize × inputSize`, `Paint.FILTER_BITMAP_FLAG`, `ARGB_8888` -> normalized RGB `FLOAT32` (`0..1`), reusing `letterboxBitmap`, `pixelBuffer`, and direct `ByteBuffer`.
- **Postprocessing (`DetectionPostprocessor.kt`):**
  - Un-letterboxes normalized or pixel coordinates to `[0..1]`.
  - Pre-NMS `[N, 6]` path sorts by confidence and keeps `maxDetections = 20`.
  - Raw `[84, N]`/`[N, 84]` fallback applies class-aware NMS with `iouThreshold = 0.45f`.
  - `DirectionClassifier`: `LEFT` (`< 0.333 + offset`), `CENTRE` (`0.333..0.667 + offset`), `RIGHT` (`> 0.667 + offset`), with overlap tie-breaking (`centreOverlap >= 0.10f`).
- **Thresholds & Scheduling:**
  - Tracker floor passed to detector: `minOf(0.22f, latestSettings.detectionConfidenceThreshold)` (`SensorFusionEngine.kt:141`). Default UI/config confidence threshold: `0.45f`.
  - Single active `Interpreter` loaded lazily on `SmartVision-AI` daemon thread. Released on `SensorFusionEngine.stop()` and `SmartVisionApplication.onTrimMemory`/`onLowMemory`.
- **Acceleration & Fallback:**
  - Default `preferGpuAcceleration = false` (4-thread CPU XNNPACK baseline).
  - When `preferGpu = true` (only in `BALANCED`/`PERFORMANCE` tiers with `preferGpuAcceleration = true`), checks `CompatibilityList.isDelegateSupportedOnThisDevice`, tries `GpuDelegate`, and falls back deterministically to CPU XNNPACK (`coerceIn(2, 4)` threads).
  - **Model Switching (`PerformanceProfileManager.kt:102-119`):**
    - `LITE` (`320`, `280 ms` interval, CPU only): thermal `> 0`, RAM `< 5800 MB`, cores `< 8`, or low battery (`<= 20%`, not charging).
    - `BALANCED` (`416`, `170 ms` interval): `>= 5800 MB` RAM & `>= 8` cores & nominal thermal.
    - `PERFORMANCE` (`640`, `120 ms` interval): `>= 7500 MB` RAM & `>= 8` cores & `>= 2500 MB` avail RAM & nominal thermal.
    - Thermal `MODERATE`: min `320 ms` interval; `SEVERE`: forces `LITE` `320` CPU and min `550 ms` interval.
    - Near obstacle `< 1200 mm`: speeds up inference interval by `× 0.7`, clamped to `>= 80 ms` (`SensorFusionEngine.kt:128-132`).
- **Observed Emulator Inference Results (`RealYoloDetectionTest`, `bus.jpg`, LiteRT CPU 4 threads):**
  - `320`: `92 ms`, 5 detections (`person:0.88@LEFT`, `person:0.82@CENTRE`, `bus:0.79@CENTRE`, `person:0.47@RIGHT`, `person:0.38@LEFT`).
  - `416`: `92 ms`, 6 detections.
  - `640`: `197 ms`, 5 detections.
  - *Caveat:* Measured on x86_64 emulator CPU, **not** physical ARM64 phone or GPU delegate.

---

## 6. Object Tracking Audit (Audit 4)

- **Source File:** `app/src/main/java/com/smartvision/app/ai/tracking/ByteTracker.kt`.
- **Classification:** **Simplified ByteTrack-inspired tracker** (not full ByteTrack with Kalman filter + Hungarian linear assignment).
- **Actual Mechanics:**
  - Two-stage greedy IoU matching: Stage 1 matches `confidence >= 0.45f`; Stage 2 recovers `0.20f <= confidence < 0.45f` against remaining unmatched tracks.
  - Same-class gating only (`if (track.label != det.label) continue`).
  - Match threshold: `matchIouThreshold = 0.25f`.
  - Motion prediction: exponential velocity smoothing (`vx = 0.5*dx + 0.5*vx`, `vy = 0.5*dy + 0.5*vy`) — **not** a Kalman filter.
  - Track lifecycle: created only from unmatched high-confidence detections (`>= 0.45f`); kept alive for `maxLostFrames = 10` missed frames before deletion.
  - Expansion rate: `instantExpansion = ((sqrt(newArea) - sqrt(prevArea)) / sqrt(prevArea)) / dtSec`, clamped `[-3f, 3f]`, EMA-smoothed (`0.45` new / `0.55` old). `dtSec` floored at `30 ms`.
  - **Suspected Issue:** Because `predictBox()` adds `vx`/`vy` in frame-step units (unscaled by `dt`), variable frame rates or dropped frames degrade predicted IoU. Also, greedy matching is order-dependent in dense crowds.

---

## 7. ToF Processing Audit (Audit 5)

- **Source File:** `app/src/main/java/com/smartvision/app/connectivity/TofProcessor.kt`.
- **Zone Layout:** Row-major 8×8 grid (`index = row * 8 + col`, `0..63`), supporting configurable `flipHorizontal` (`false`) and `flipVertical` (`false`).
  - `LEFT`: columns `0..2` (24 zones)
  - `CENTRE`: columns `3..4` (16 zones)
  - `RIGHT`: columns `5..7` (24 zones)
- **Validity Filtering (`SensorModels.kt:23-27`):** Valid iff `distanceMm in 20..4000` AND `validityFlag in {5, 9, 1}`. When firmware omits `validity`, `WifiSensorProvider` defaults all zones in `20..4000 mm` to `5`.
- **Outlier Rejection (`robustRegionMin`, `TofProcessor.kt:130-141`):** If `values.size >= 3` and `(second - first) > 0.35 * second` AND `abs(second - first) > 250 mm`, discards `first` and returns `second`.
  - *Risk:* Can suppress a real thin vertical obstacle (pole/cane-width barrier) appearing in only 1 zone.
  - *Risk:* When `values.size == 1` or `2`, returns raw minimum with no spike rejection.
- **Adaptive EMA (`adaptiveSmooth`, `TofProcessor.kt:147-162`):**
  - `minAlpha = 0.28f`, `maxAlpha = 0.85f`
  - `delta = previous - raw`
  - `delta > 120 mm` (approach) → `alpha = 0.85`
  - `|delta| > 200 mm` (large retreat) → `alpha = (0.28 + 0.85) * 0.6 = 0.678`
  - `|delta| < 35 mm` (stationary) → `alpha = 0.28`
  - `35..200 mm` → linear ramp `0.28..0.85`
  - **CONFIRMED BUG (`TofProcessor.kt:148`):** `if (raw == null) return previous` retains stale regional distance indefinitely if that region goes fully `INV` while other regions stay valid.
- **Closing Speed & TTC (`TofProcessor.kt:164-179`):**
  - `dtSec = ((sampleTime - prevTs).coerceIn(30L, 1_500L)) / 1000f`
  - `instantMps = ((prevMm - currMm) / 1000f) / dtSec`, clamped `[-4.0, 4.0] m/s`
  - EMA smoothed: `0.4 * clamped + 0.6 * prevSpeed`; deadzone `|v| < 0.05 -> 0f`.
  - `TTC = ((distMm / 1000f) / closingSpeedMps).coerceIn(0.1f, 20f)` when `closingSpeedMps >= 0.25f`.
- **Staleness:** `isFresh = (nowElapsedMs - frame.receivedAtElapsedMs) <= 2_000L && sensorStatus == OK`.

---

## 8. IMU Processing Audit (Audit 6)

- **Source File:** `app/src/main/java/com/smartvision/app/connectivity/ImuFilter.kt`.
- **Units & Conversion (`WifiSensorProvider.kt:463-471`):**
  - Accelerometer auto-scaled from `g` to `m/s²` (`× 9.80665`) **only if** vector magnitude `in 0.4f..3.5f`. (Risk: extreme acceleration spikes above `3.5 g` would skip conversion if sensor reports in `g`.)
  - Gyroscope expected in `°/s`; converted internally to `rad/s` (`× π/180`) inside `ImuFilter`.
- **Filter Algorithm:** Standard 6-DoF quaternion **Madgwick AHRS** (`beta = 0.08f`, configurable in `CameraToTofCalibration`). No magnetometer — `relativeYawDeg` drifts over time.
- **Delta-Time:** `dt = ((sample.deviceTimestampMs - prevTs).coerceIn(1L, 500L)) / 1000f`. Relies on Android arrival time when firmware omits `timestamp_ms`.
- **Calibration:** Stationary gyro bias average over up to 25 buffered samples (`calibrateGyroBias()`), plus Euler zero-reference offset (`zeroReference()`). **Neither calibration method is exposed in the current 4-tab UI.**
- **Actual Usage in Fusion:** **ONLY `abs(imuSample.gyroZ) > 120f °/s`** is used as a binary suppression gate (`rapidHeadTurn`). Roll, pitch, and relative yaw are **not** used for spatial projection or horizon tilt compensation.

---

## 9. Sensor Fusion Audit — Highest Priority (Audit 7)

- **Source Files:** `SensorFusionEngine.kt`, `ObstacleAnalyzer.kt`.
- **Fusion Classification:** **Region-level heuristic association** (NOT per-object 2D-to-3D frustum projection).
- **Spatial Calibration Constants (`AppConfig.kt:42-50`):**
  - `cameraHorizontalFovDeg = 62f`, `tofHorizontalFovDeg = 45f`
  - `horizontalOffsetFraction = 0f`, `verticalOffsetFraction = 0f` (vertical offset is declared but **never read**)
  - `tofFovHalf = ((45 / 62) * 0.5).coerceIn(0.25, 0.5) = 0.3629`
  - Horizontal acceptance band: `x ∈ [0.1371, 0.8629]` (or `direction == CENTRE`).
- **Temporal Alignment:** `timeSyncToleranceMs = 350L` (`abs(frameTimestampElapsedMs - tofSummary.timestampElapsedMs) <= 350L`).
- **Association Pseudocode (Actual Implementation):**
  ```text
  rapidHeadTurn = imu != null && abs(imu.gyroZ) > 120 deg/s
  tofFresh = tofSummary != null && tofSummary.isFresh && tofSummary.validZoneCount > 0
  temporalSyncOk = tofFresh && abs(camTs - tofTs) <= 350 ms

  for each detection d in trackedDetections:
      regionDist = tofSummary.minFor(d.direction)        // LEFT / CENTRE / RIGHT min
      sameDirCount = count(det where det.direction == d.direction)
      boxLargeEnough = (d.width * d.height) >= 0.025     // >= 2.5% of frame area
      inFov = d.centerX in [0.137, 0.863] || d.direction == CENTRE

      reliable = temporalSyncOk && !rapidHeadTurn && inFov &&
                 regionDist != null && regionDist <= (awarenessCm * 10 + 500) &&
                 sameDirCount == 1 && boxLargeEnough

      if reliable:
          d.associatedDistanceMm = regionDist
          d.distanceCertain = true
          d.ttc = (regionDist / 1000 / closingSpeed) if closingSpeed >= 0.25 m/s
  ```
- **Known Limitations:**
  - **Multiple objects in same direction (`sameDirCount > 1`):** Distance association is **rejected for all of them** (safe from misattribution, but loses object names during crowds).
  - **Objects in same direction at different depths:** If a small close pole isn't detected by YOLO but a person behind it is, the person can be falsely assigned the pole's closer distance (`regionMin`).
  - **Objects outside vertical ToF FOV** (high/low in frame): `verticalOffsetFraction` and box `centerY` are ignored.
  - **Missing ToF:** Falls back to `buildCameraOnlyHazard()` — ranks by `boxExpansionRate >= 0.35`, priority class (`person`, `car`, `bus`, `truck`, `motorcycle`, `bicycle`, `dog`, `chair`, `bench`, `dining table`, `stop sign`, `traffic light`), `CENTRE`, confidence; warns without numeric distance.

---

## 10. Obstacle Risk & Decision Engine Audit (Audit 8)

- **Effective-Distance Selection (`ObstacleAnalyzer.kt:91-101`):** Across `CENTRE`, `LEFT`, `RIGHT`, chooses region minimizing:
  `effectiveDist = distMm - (closingSpeedMps.coerceAtLeast(0f) * 350f).toInt()`
- **Thresholds (`AppConfig.kt:25-29` & `ObstacleAnalyzer.kt:103-130`):**
  - `CRITICAL` (`P0_CRITICAL`): `distMm < 500` OR `(ttc <= 1.2s && distMm <= 1300)` OR `(closingSpeed >= 1.6 m/s && distMm <= 1000)` OR hysteresis `< 650 mm` (`+150 mm`).
  - `WARNING` (`P1_OBSTACLE_WARNING`): `distMm < 1000` OR `(ttc <= 2.2s && distMm <= 2000)` OR hysteresis `< 1150 mm` (`+150 mm`).
  - `AWARENESS` (`P4_STATUS`): `distMm < 2000`.
  - `NONE`: `>= 2000 mm` (falls through to camera-only hazard).
- **Audio Cooldowns (`AppConfig.kt:62-63`):** `criticalCooldownMs = 1200 ms`, `alertCooldownMs = 2500 ms`.
- **Default Verbosity:** `WarningVerbosity.CONCISE` (`AppConfig.kt:59`) — **note:** concise mode suppresses numeric metres (`"Stop. Obstacle directly ahead."`).
- **Safety-Critical Note:** Walking toward a stationary wall produces positive closing speed identical to an obstacle approaching a stationary user (both escalate properly). Unknown/non-COCO hazards (glass walls, stairs, potholes, curbs) rely purely on ToF geometry; ground drop-offs cannot be detected reliably.

---

## 11. Audio & Navigation Audit (Audit 9)

- **12 Supported Voice Commands (`VoiceIntentParser.kt`):** `START_ASSISTANCE`, `STOP_ASSISTANCE`, `NAVIGATE_TO`, `CONNECT_GLASSES`, `DISCONNECT_GLASSES`, `CONNECT_EARBUDS`, `DISCONNECT_EARBUDS`, `VOLUME_UP`, `VOLUME_DOWN`, `REPEAT_LAST_ALERT`, `CONNECTION_STATUS`, `CANCEL`.
- **Audio Priority (`AudioPriorityManager.kt`):** `P0_CRITICAL` > `P1_OBSTACLE_WARNING` > `P2_NAVIGATION` > `P3_VOICE_RESPONSE` > `P4_STATUS`. Urgent `P0`/`P1` calls `QUEUE_FLUSH` and saves interrupted `P2` navigation events for resume (15 s expiry).
- **Audio Focus (`BluetoothAudioManager.kt:137-153`):** Requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` (`USAGE_ASSISTANCE_ACCESSIBILITY`, `CONTENT_TYPE_SPEECH`) per utterance and abandons on `onDone`/`onError`.
- **Speech Recognition (`SpeechRecognitionManager.kt`):** Tap-to-speak only (`on-device` API 31+ preferred, online fallback if internet present). **Always-on `"Hey Smart Glasses"` wake word was removed in `68773a7`** to eliminate ~361 MB RSS LMK crashes.
- **Navigation (`GoogleMapsNavigationLauncher.kt`, `NavigationEngine.kt`):** Launches official Google Maps (`google.navigation:q=<dest>&mode=w`), browser fallback if missing. Fused Location Provider queried on demand.
- **Foreground Service Gap:** `WalkingAssistanceService` uses `foregroundServiceType="connectedDevice"` and is started by `GuidanceEngine.startWalkingAssistance()`, **but does NOT own the session or stop `GuidanceEngine` when its Stop action is tapped.** Concurrent Google Maps background endurance on a physical phone is **unverified**.

---

## 12. Existing Testing Infrastructure Audit (Audit 10)

- **In-App Diagnostics (`HardwareLabScreen.kt` + `hardwarelab/`):** ESP32 probe, live camera stream + FPS, single-shot YOLO test, ToF nearest mm + 8×8 heatmap, IMU accel/gyro + roll/pitch, audio/mic/GPS checks, `Run All Tests`, TXT/CSV/JSON export (`DiagnosticReportExporter.kt`, PII-free by default).
- **Exported Metrics (`DiagnosticReportExporter.kt`):** `generated_at`, `test_mode`, `packet_rate_hz`, `camera_fps`, `camera_resolution`, per-component `status`, `latency_ms`, `details`, `known_limitations`.
- **Automated Tests:**
  - **JVM Unit Tests (`23/23` passed in prior run):** `AiAndFusionTest` (6), `AudioPriorityTest` (1), `TofAndImuTest` (5), `WifiSensorProviderTest` (4), `NavigationAndHardwareLabTest` (6), `UiAccessibilityTest` (1).
  - **Emulator Instrumentation (`2/2` passed on `Medium_Phone AVD - 16`):** `RealYoloDetectionTest` (real `bus.jpg`/`zidane.jpg` assets across `320`/`416`/`640`), `SmartVisionEndToEndTest` (4 tabs + About navigation).
- **Missing Diagnostics for Real-World Validation:**
  - No synchronized Camera + ToF + IMU frame recorder (timestamped dump).
  - No offline replay / regression harness.
  - No ground-truth confusion matrix / distance error calculator.
  - No end-to-end sensor-to-TTS alert latency profiler.
  - No UI controls for `calibrateGyroBias()`, `zeroReference()`, `flipHorizontal`/`flipVertical`, or threshold tuning.

---

## 13. Technical Risk Register (Audit 11)

| ID | Component | Severity | Evidence | Status | Impact | Validation Test | Proposed Fix |
|---|---|---|---|---|---|---|---|
| `SV-01` | `WalkingAssistanceService` | **P0** | `WalkingAssistanceService.kt:26-30` | Confirmed | Notification **Stop** removes notification while AI/camera/TTS keep running in background | Start assistance → tap Stop in notification → verify audio/camera state | Route `ACTION_STOP` to `GuidanceEngine.stopWalkingAssistance()` via Hilt/singleton entry point |
| `SV-02` | `TofProcessor` | **P1** | `TofProcessor.kt:148` (`if (raw == null) return previous`) | Confirmed | Disappeared obstacle in one region can retain stale close distance & trigger phantom warnings | Place hand in LEFT → pull away so LEFT is all `INV` while CENTRE sees wall | Clear EMA (`return null`) after `N` consecutive missing region frames (e.g., 2–3) |
| `SV-03` | `WifiSensorProvider` | **P1** | `WifiSensorProvider.kt:296-303` (`STAGNANT_LIMIT = 25`) | Confirmed | Stationary glasses emitting identical readings for ~2.5 s get falsely marked `STALE` | Rest glasses on table 10 s on Test tab; watch `ConnectionState` | Add monotonic `sequence`/`timestamp_ms` to ESP32 `/sensors` JSON; compare sequence instead of raw text |
| `SV-04` | `SensorFusionEngine` / `WifiCameraManager` | **P1** | `WifiCameraManager.kt:218, 235` | Confirmed | Frame timestamp recorded *after* JPEG decode skews camera-vs-ToF alignment (`350 ms` window) | Log decode duration + compare against sensor poll timestamps | Stamp frame at JPEG SOI/EOI arrival and log decode latency separately |
| `SV-05` | `ObstacleAnalyzer` | **P1** | `ObstacleAnalyzer.kt:56-77, 139-141` | Confirmed | Foreground pole missed by YOLO can assign pole's distance to background person; vertical offset unused | Test person at 2.0 m behind chair/pole at 0.8 m | Map detections to overlapping 8×8 ToF column/row subset rather than whole-region min |
| `SV-06` | `TofProcessor` | **P2** | `TofProcessor.kt:130-141` | Confirmed | `robustRegionMin` drops a single valid cell `>35%` closer (`>250 mm`), risking missed thin poles | Hold vertical broomstick/pole at 0.8 m in front of 2.5 m wall | Require 2-frame temporal persistence instead of pure single-frame drop |
| `SV-07` | `WifiSensorProvider` / `WifiCameraManager` | **P2** | `WifiSensorProvider.kt:149`, `WifiCameraManager.kt:96` | Confirmed | Deprecated `cm.allNetworks` picks first Wi-Fi network; may fail with multi-network switching or hotspot | Run simultaneous ESP32 hotspot + mobile data + Google Maps test | Migrate to `ConnectivityManager.NetworkCallback` with reachability check |
| `SV-08` | `ByteTracker` | **P2** | `ByteTracker.kt:34-44, 142-143` | Confirmed | `vx`/`vy` unscaled by `dtSec`; jitter/dropped frames shift predicted IoU box | Test tracking under variable 3–10 FPS ESP32 stream | Normalize velocity by `dtSec` or decay on missed frames |
| `SV-09` | `WifiSensorProvider` | **P2** | `WifiSensorProvider.kt:466-471` | Suspected | Auto `g`→`m/s²` scaling (`0.4..3.5`) breaks if real firmware outputs `g` during high-G shock (`>3.5 g`) | Confirm exact LSM6DSO unit in firmware; shake glasses gently | Declare explicit unit in firmware contract and remove magnitude heuristic |
| `SV-10` | `ImuFilter` | **P2** | `ImuFilter.kt:83`, `HardwareConnectionManager.kt:147-157` | Confirmed | IMU orientation not calibrated from UI; `roll`/`pitch` unused for tilt compensation | Place glasses flat, check `Roll`/`Pitch` error on Test tab | Expose calibration button in `Test` tab and add pitch compensation if needed |
| `SV-11` | `HardwareTestManager` / Repo | **P2** | `EngineeringDiagnostics.kt`, `HardwareTestManager.kt` | Confirmed | Contract prepared (`SyncFrameRecord`, `SyncFrameRecorder`, `OfflineReplaySource`, `DeferredSyncSessionRecorder`); full disk recorder/replay deferred to next validation-tool phase | N/A | Implement JSONL + JPEG session writer/reader in next phase |
| `SV-12` | `AndroidManifest.xml` | **P3** | `AndroidManifest.xml:1` | Confirmed (**Fixed**) | Leading whitespace before `<?xml` declaration broke `processDebugMainManifest` XML parsing | XML lint / Gradle build | Leading space trimmed to restore build |
| `SV-13` | `AppConfig` / `ObstacleAnalyzer` | **P1** | `AppConfig.kt:59`, `ObstacleAnalyzer.kt:234-241` | Confirmed | Default `WarningVerbosity.CONCISE` **omits reliable obstacle distances in metres** (`"Stop. Person directly ahead."`) even when `distanceReliable == true`, conflicting with the requirement to announce reliable distances in metres | Verify spoken text for reliable `WARNING` / `AWARENESS` hazard | Switch default to `DETAILED` or include rounded metres in `CONCISE` mode when `distanceReliable` (pending user review) |
| `SV-14` | `ObjectDetector` / LiteRT Models | **P2** | `yolo26n_{320,416,640}_int8.tflite` FlatBuffer inspection | Confirmed | Models are **weight-only INT8** (92 `INT8` weight tensors, 528 `FLOAT32` tensors), NOT full-integer INT8 activation quantization; input `images` and output `Identity` are pure `FLOAT32` with no scale/zero-point quantization params. Filenames imply full INT8 | Verify runtime `inputDataType`/`outputDataType` now logged in `DetectorDiagnostics` | Document clearly; keep models unchanged as instructed |

---

## 16. Post-Audit Follow-Up Findings & Applied Changes

### 16.1 Clock-Domain Timestamp Audit & `SV-04` Fix
| Stage | Clock Domain | Before Fix | After Fix |
|---|---|---|---|
| ESP32 `/sensors` `receivedAtElapsedMs` | `SystemClock.elapsedRealtime()` (ms) | Captured pre-parse on HTTP arrival | Unchanged (monotonic Android clock) |
| ESP32 `/sensors` `deviceTimestampMs` | ESP32 `millis()` if sent, else `nowElapsedMs - startedElapsedMs` | Used only as `dt` delta in `ImuFilter` | Unchanged (never subtracted from camera timestamp) |
| `WifiCameraManager` `CameraFrame.timestampElapsedMs` | `SystemClock.elapsedRealtime()` (ms) | Set **after** `BitmapFactory.decodeByteArray()` (skewed by decode time) | **FIXED:** Set to `startMs` (JPEG SOI `0xFFD8` arrival); decode latency tracked separately in `lastDecodeLatencyMs` |
| `PhoneCameraProvider` `CameraFrame.timestampElapsedMs` | `SystemClock.elapsedRealtime()` (ms) | Set **after** `toBitmap()` + rotation | **FIXED:** Set to `captureElapsedMs` **before** bitmap conversion/rotation |
| `ObstacleAnalyzer` temporal sync | `abs(frameTimestampElapsedMs - tofSummary.timestampElapsedMs)` | Both on `elapsedRealtime`, skewed by decode time | Both on `elapsedRealtime`, aligned at acquisition/arrival |

### 16.2 Actual LiteRT Tensor & Quantization Inspection (Pure FlatBuffer Parse)
All three bundled models were inspected directly without modifying or replacing the assets:
| Asset | Bytes | Total Tensors | Type Breakdown | Input Tensor `0` (`images`) | Output Tensor `696` (`Identity`) |
|---|---:|---:|---|---|---|
| `yolo26n_320_int8.tflite` | `3,100,689` | `697` | `FLOAT32: 528`, `INT8: 92`, `INT32: 45`, `INT64: 31`, `BOOL: 1` | `FLOAT32 [1, 320, 320, 3]`, quant=`None` | `FLOAT32 [1, 300, 6]`, quant=`None` |
| `yolo26n_416_int8.tflite` | `3,135,889` | `697` | `FLOAT32: 528`, `INT8: 92`, `INT32: 45`, `INT64: 31`, `BOOL: 1` | `FLOAT32 [1, 416, 416, 3]`, quant=`None` | `FLOAT32 [1, 300, 6]`, quant=`None` |
| `yolo26n_640_int8.tflite` | `3,252,330` | `697` | `FLOAT32: 528`, `INT8: 92`, `INT32: 45`, `INT64: 31`, `BOOL: 1` | `FLOAT32 [1, 640, 640, 3]`, quant=`None` | `FLOAT32 [1, 300, 6]`, quant=`None` |

### 16.3 Concise Warning Mode Conflict (`SV-13`)
- **Confirmed Conflict:** `AppSettings.warningVerbosity` defaults to `WarningVerbosity.CONCISE` (`AppConfig.kt:59`). In `ObstacleAnalyzer.formatHazardMessage()` (`ObstacleAnalyzer.kt:234-241`), `CONCISE` returns immediately **without `distText` (metres)** even when `distanceReliable == true`.

### 16.4 Added Non-Invasive Engineering Diagnostics & Recording Contract
- Preserved raw unfiltered 64-zone ToF distances + validity flags in `WifiSensorProvider` (`lastRawTofDistancesMm`, `lastRawTofValidity`, `lastRawTofReceivedElapsedMs`).
- Added network/latency/freshness/frame-age/Wi-Fi recovery diagnostics (`EngineeringDiagnosticsSnapshot` exposed via `HardwareConnectionManager.captureEngineeringDiagnostics()` and `HardwareTestManager.captureEngineeringDiagnostics()`).
- Added runtime `inputDataType` / `outputDataType` reporting in `ObjectDetector.DetectorDiagnostics`.
- Prepared `SyncFrameRecord`, `SyncFrameRecorder`, `OfflineReplaySource`, and `DeferredSyncSessionRecorder` in `hardwarelab/EngineeringDiagnostics.kt` (full recording/replay deferred).
- **Zero changes** were made to fusion geometry, AI confidence thresholds, TTC thresholds, EMA gains, or Madgwick parameters.

---

## 14. Information Required From Physical Hardware Team

1. Final flashed `Integration_code(1).ino` (or current ESP32-S3 firmware source) confirming:
   - Exact `/sensors` JSON schema, IMU units (`g` vs `m/s²`, `°/s` vs `rad/s`), and sensor axis directions.
   - Exact OV3660 camera resolution, JPEG quality, and frame rate on `:81/stream`.
   - Whether `sequence`, `timestamp_ms`, `tofReady`, `imuReady`, `cameraReady`, and per-zone `target_status` validity can be added.
2. Physical mounting geometry on glasses frame:
   - Exact horizontal/vertical offset (mm) between OV3660 lens and VL53L5CX aperture.
   - Verified VL53L5CX orientation (`flipHorizontal`/`flipVertical` needed or not).
   - Actual FOV of installed OV3660 lens.
3. Measured simultaneous ESP32 Wi-Fi throughput & power behavior while both `:81/stream` and `/sensors` are polled continuously.

---

## 15. Recommended Step-by-Step Validation Sequence

1. **Pre-test static cleanup & bug fixes (after audit approval):** Fix `SV-01` (notification Stop), `SV-02` (`TofProcessor` null clear), `SV-03` (stagnant sequence handling), and `SV-12` (manifest whitespace).
2. **Firmware & Bench Verification (Stationary):** Verify `/sensors` JSON & `:81/stream` stability over 10 min on Realme X hotspot / Wi-Fi; confirm VL53L5CX orientation using hand at Left/Centre/Right.
3. **3-Distance ToF & IMU Calibration:** Measure flat wall error at `0.5 m`, `1.2 m`, `2.5 m`; verify stationary gyro bias near `0 °/s`.
4. **Camera + AI + Fusion Alignment:** Point at person/chair at `1.5 m` across L/C/R; verify YOLO label, direction, and distance match; test thin pole + foreground/background overlap.
5. **Audio & Latency Profiling:** Measure end-to-end hazard detection → audible Bluetooth earbuds TTS delay and P0 interruption over P2 prompts.
6. **Concurrent Google Maps + Background Soak (Physical Phone, Supervised):** Run 10× navigation launch cycles + 30 min combined session monitoring RSS/PSS, thermal status, and Wi-Fi + cellular coexistence.
