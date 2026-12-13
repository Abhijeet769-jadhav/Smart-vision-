# SmartVision Testing Strategy & Verification Matrix

## 1. Automated Unit Tests (`app/src/test/`)
Executed via `./gradlew :app:testDebugUnitTest --no-daemon` — **23/23 tests passed (0 failures, 0 errors, 0 skipped)**:
- `AiAndFusionTest` (**6 tests**): `DirectionClassifier` L/C/R partitioning, YOLO tensor decoding + NMS, independent critical ToF hazards without camera detections, rapid head-turn semantic-distance suppression, `ByteTracker` track persistence, and `PerformanceProfileManager` thermal throttling.
- `AudioPriorityTest` (**1 test**): P0 interruption over P2 navigation, deduplication, and `safe` wording prohibition.
- `TofAndImuTest` (**5 tests**): VL53L5CX 8×8 L/C/R zone mapping, outlier filtering, stale detection, Madgwick `ImuFilter` orientation & zero calibration, and Adaptive EMA closing speed + TTC.
- `WifiSensorProviderTest` (**4 tests**): Port 80 `http://<host>/sensors` URL construction (default `192.168.55.21`), primary firmware `{distance:[64], ax..gz}` JSON parsing, all-zero and malformed array rejection, and stagnant unchanging telemetry detection (`ConnectionState.STALE`).
- `NavigationAndHardwareLabTest` (**6 tests**): Deterministic parsing for all 12 `VoiceIntentType` commands, `GoogleMapsNavigationLauncher` walking URIs, `PerformanceProfileManager` 320p baseline + thermal fallback, `LocalNetworkGuard` private-IP enforcement, `DiagnosticReportExporter` PII-free TXT/CSV/JSON reports, and disconnected initial `WifiSensorProvider` state.
- `UiAccessibilityTest` (**1 test**): TalkBack `contentDescription` semantics and non-color-only status labels (`Connected`, `Not Connected`).

## 2. Emulator Instrumentation Tests (`app/src/androidTest/`)
Executed via `./gradlew :app:connectedDebugAndroidTest --no-daemon --offline` on `Medium_Phone(AVD) - 16` — **2/2 tests passed (0 failures, 0 errors, 0 skipped)**:
- `RealYoloDetectionTest`: Loads real quantized `yolo26n_320_int8.tflite`, `yolo26n_416_int8.tflite`, and `yolo26n_640_int8.tflite` via LiteRT CPU (4 threads) on `bus.jpg`:
  - `YOLO26n-320`: `92 ms` (`5` detections: `person:0.88@LEFT`, `person:0.82@CENTRE`, `bus:0.79@CENTRE`, `person:0.47@RIGHT`, `person:0.38@LEFT`)
  - `YOLO26n-416`: `92 ms` (`6` detections)
  - `YOLO26n-640`: `197 ms` (`5` detections)
- `SmartVisionEndToEndTest`: Navigates across Home -> Devices (`192.168.55.21`, Open Android Bluetooth Settings) -> Navigate (`Walking Navigation`, `Open Google Maps`) -> Hardware Test (`Run All Tests`) -> `About SmartVision` -> `Back`, confirming real disconnected states with zero dummy data.

## 3. Emulator Launch & Memory Stability Run (Exact Built `app-debug.apk` on `Medium_Phone`)
- **10 Consecutive Cold Launches** (`am force-stop` + `am start -W` + 4s settle): **10/10 succeeded** with zero process deaths (`TotalTime`: `10065 ms`, `4556 ms`, `4225 ms`, `3951 ms`, `3902 ms`, `3849 ms`, `3451 ms`, `3296 ms`, `3264 ms`, `7209 ms`).
- **Continuous Foreground Idle Observation** (`PID 7089`): Observed through **300s (5 minutes)** before external session interruption (`TOTAL PSS`: `121.5 MB -> 123.8 MB`; `TOTAL RSS`: `221.4 MB -> 223.6 MB`; `Native Heap`: `10.6 MB`; `Dalvik Heap`: `8.8 MB`; zero crash/restarts). Note: the remaining 300s of a full 10-minute idle soak and live physical device tests did not complete because no physical ADB phone was connected and the earlier 10-minute background wait was canceled at T+300s.

## 4. Build & Artifact Verification
- `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, `:app:assembleRelease` (`minifyEnabled = true`, `shrinkResources = true`): **BUILD SUCCESSFUL**.
- `app-debug.apk`: **105,612,957 bytes (100.72 MB)**
- `app-release-unsigned.apk`: **24,850,106 bytes (23.70 MB)**

## 5. Pending Physical Hardware Verification Matrix
- Live XIAO ESP32-S3 Wi-Fi dashboard (`/`), MJPEG stream (`:81/stream`), and sensor telemetry (`/sensors`): **Pending physical hardware**
- Physical smartphone multi-hour stability + OEM Bluetooth earbuds routing + live Google Maps walking handoff: **Pending physical device**
