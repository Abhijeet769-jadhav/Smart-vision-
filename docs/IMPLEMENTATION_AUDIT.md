# SmartVision V1.0 — Real Implementation & Hardware Connectivity Audit

**Audit Date**: 2026-12-10  
**Audited Repository**: `SmartVision` (HEAD commit `d07efaa` + `RealYoloDetectionTest` verification)  
**Audited APK**: `app/build/outputs/apk/debug/app-debug.apk` (139,237,332 bytes, 611 ZIP entries)  
**Verification Environment**: JDK 23.0.2, Gradle 8.11.1, Android Emulator `Medium_Phone` (`emulator-5554`, Android 16 x86_64). **No physical XIAO ESP32-S3 Sense hardware, VL53L5CX, LSM6DS0, physical smartphone, or physical Bluetooth earbuds were connected during this audit.**

---

## Executive Summary

SmartVision V1.0 is **not** a dummy UI or fake prototype. Real Android implementations exist across BLE GATT, binary packet framing/CRC-8/fragmentation, Wi-Fi MJPEG/JPEG streaming, CameraX, Google LiteRT (`yolov8n.tflite`), VL53L5CX 8×8 processing, LSM6DS0 complementary filtering, Bluetooth audio/TTS/STT routing, native `LocationManager`, OpenRouteService Retrofit client, Room/DataStore persistence, Foreground Services, and all 12 Material 3 Compose screens.

At the same time, this audit identified **specific real gaps, partial implementations, and hardware-blocked components**:
1. **No physical hardware tested**: BLE GATT (`BleManager`), ESP32 Wi-Fi camera (`WifiCameraManager`), physical VL53L5CX/LSM6DS0 sensors, and physical Bluetooth earbuds SCO microphone remain `REAL BUT UNVERIFIED` awaiting ESP32 firmware and physical device testing.
2. **Navigation routing keys unconfigured**: `ORS_API_KEY` and `MAPLIBRE_STYLE_URL` in `local.properties` are blank (`""`), so runtime navigation executes `MockNavigationProvider` (explicitly badged `DEMO NAVIGATION MODE`).
3. **Specific code defects / partial implementations uncovered**:
   - `HardwareConnectionManager.zeroImuReference()` only resets `mockSensorProvider.zeroImuReference()`; `BleManager` keeps its `ImuFilter` private and has no exposed `zeroImuReference()` or `calibrateGyroBias()` method for `REAL_HARDWARE` mode.
   - `BleManager.resolveCommandResponse()` sets `latencyMs = 0L` on BLE command responses instead of computing round-trip time from `startedAt` in `sendCommand()`.
   - `PhoneCameraProvider.bindLifecycle()` is only called inside `LiveCameraAiScreen`; starting `PHONE_CAMERA_TEST` mode from `HomeScreen -> WalkingAssistanceScreen` without first opening `LiveCameraAiScreen` puts CameraX into `DEGRADED`.
   - `NavigationScreen`'s `MapLibreContainer` loads `styleUrl` and moves the camera, **but does not add a `GeoJsonSource`/`LineLayer` to draw the route polyline on the MapLibre map** (only the vector `Canvas` fallback draws the polyline).
   - `SerialMonitorManager` writes logs to Room `DiagnosticLogDao`, but never reloads prior persisted logs on startup; `SerialPlotterManager.exportCsv()` and `SerialMonitorManager.exportLogsAsText()` exist in code but are not wired to standalone export buttons in `HardwareLabScreen` (only `HardwareTestManager.exportReport()` is wired).
   - `GuidanceEngine.startVoiceCommandListening()` calls `speechRecognitionManager.startListening()` with default `"en-US"` without passing `settings.languageCode`; Vosk offline STT is not bundled (Android on-device `SpeechRecognizer` is used).
   - `yolov8n.tflite` FP32 (`640×640`) measured **1,223 ms** inference latency (~0.8 FPS) on the 2-thread x86_64 emulator CPU, which is slower than the 5–10 FPS target on emulated CPU and requires physical ARM64 / 320×320 / GPU-delegate benchmarking.

---

## 1. Source Code Scan: Mocks, Dummy Data, Hardcoded Values & Empty Handlers

### Static Scan Findings
- **External AI APIs**: **0 matches** (`openai`, `gemini`, `anthropic`, `vertexai`, `chatgpt` absent across `app/src/main` and Gradle files).
- **TODO / FIXME / NotImplemented**: **0 matches** in `app/src/main`.
- **Empty `onClick` handlers**: **0 matches**. Only one empty method exists: `override fun onBeginningOfSpeech() {}` inside Android `RecognitionListener` (`SpeechRecognitionManager.kt:122`).
- **Random generators**: **0 matches** (synthetic ToF/IMU waveforms in `MockSensorProvider` are deterministic `sin`/`cos` functions explicitly tagged `DataProvenance.SIMULATED`).

### Explicit Separation of Simulation vs Real Hardware
| Component | Location | Restriction / Isolation |
|---|---|---|
| `MockSensorProvider` | `app/src/main/java/com/smartvision/app/simulation/MockSensorProvider.kt` | Selected in `HardwareConnectionManager` only when `OperatingHardwareMode` is `FULL_SIMULATION`, `PHONE_CAMERA_TEST`, or `NAVIGATION_TEST`. Never selected in `REAL_HARDWARE`. Every packet sets `DataProvenance.SIMULATED` and `ConnectionState.SIMULATED`. |
| `MockCameraProvider` | `app/src/main/java/com/smartvision/app/simulation/MockCameraProvider.kt` | Selected only in `FULL_SIMULATION` / `NAVIGATION_TEST`. Draws explicit `"SIMULATED CAMERA FRAME"` banner; sets `DataProvenance.SIMULATED`. |
| `MockNavigationProvider` | `app/src/main/java/com/smartvision/app/simulation/MockNavigationProvider.kt` | Used when `ORS_API_KEY` is blank or offline/failing. Marks every candidate `isDemo = true`, route `isSimulatedDemo = true`, and UI shows `DEMO NAVIGATION MODE`. |
| `MockSensorProvider.sendCommand` | `MockSensorProvider.kt:220-278` | Returns synthetic JSON (`"simulated":true`, hardcoded `latencyMs = 45L`) and `GET_BATTERY -> NOT_SUPPORTED`. Only active when `HardwareConnectionManager` selects `MockSensorProvider` as `DiagnosticTransportProvider`. |

---

## 2. Generated APK Inspection (`app/build/outputs/apk/debug/app-debug.apk`)

- **Size**: `139,237,332` bytes (~132.8 MB)
- **Verified Embedded Assets**:
  - `assets/models/yolov8n.tflite`: `12,865,846` bytes (12.27 MB)
  - `assets/labels/coco_labels.txt`: `621` bytes (80 COCO labels)
- **Verified Native Libraries (`.so` for `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`)**:
  - `libtensorflowlite_jni.so` (Google LiteRT runtime)
  - `libmaplibre.so` (MapLibre Android SDK)
  - `libimage_processing_util_jni.so` (CameraX)
  - `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`
- **Note**: On the Android 16 16 KB page-size emulator image (`google_apis_playstore_ps16k`), Android displays a one-time `"page size compatible mode"` dialog on first launch because prebuilt third-party `.so` binaries in `litert:1.0.1` / `maplibre:11.5.2` are 4 KB ELF aligned.

---

## 3. Classification Legend

- **REAL AND VERIFIED**: Actual implementation exists and passed automated or emulator verification in this audit.
- **REAL BUT UNVERIFIED**: Actual implementation exists for real hardware/external services, but physical device, ESP32 firmware, or API credentials are unavailable for live verification.
- **PARTIALLY IMPLEMENTED**: Core implementation exists, but part of the end-to-end flow or wiring is missing/incomplete.
- **SIMULATION ONLY**: Feature currently executes against mock/demo providers due to missing hardware or API keys.
- **UI ONLY**: Visual shell with no functional backing.

---

## 4. Detailed Feature-by-Feature Audit Matrix

### A. ESP32 BLE Connectivity & Protocol

| Field | Details |
|---|---|
| **Feature name** | BLE Scanning, GATT Connection, Notifications, Reconnection & Binary Packet Decoding |
| **Implementation status** | **REAL BUT UNVERIFIED** (`SensorPacketDecoder` is **REAL AND VERIFIED** via unit tests; `BleManager` awaits physical ESP32-S3) |
| **Source file path** | `app/src/main/java/com/smartvision/app/connectivity/BleManager.kt`, `SensorPacketDecoder.kt`, `core/config/BleProtocolConfig.kt`, `connectivity/HardwareConnectionManager.kt` |
| **Class and function** | `BleManager.startScan`, `connect`, `disconnect`, `reconnect`, `sendCommand`, `gattCallback`, `handleNotification`, `startWatchdog`; `SensorPacketDecoder.feedNotification`, `decodePayload` |
| **Data source** | Real Android `BluetoothLeScanner` & `BluetoothGatt` in `REAL_HARDWARE` mode; `BleProtocolConfig` default UUIDs: Service `6e400001-b5a3-f393-e0a9-e50e24dcca9e`, ToF `6e400002-...`, IMU `6e400003-...`, Status `6e400004-...`, Log `6e400005-...`, CmdWrite `6e400006-...`, CmdResp `6e400007-...` |
| **Actual implementation evidence** | `BleManager` executes real `BluetoothLeScanner.startScan`, `device.connectGatt(..., TRANSPORT_LE)`, `requestMtu(512)`, `discoverServices()`, sequential CCCD descriptor writes, `readRemoteRssi()`, sequence-gap packet loss computation, 2s stale watchdog, and exponential-backoff reconnect (`maxReconnectAttempts = 5`). `SensorPacketDecoder` parses 4-byte framing headers (`0xA1`), reassembles out-of-order fragments with 250 ms timeout, and checks CRC-8/MAXIM. |
| **Test performed** | Unit tests in `SensorPacketDecoderTest` (7 test cases). No physical ESP32 BLE peripheral available. |
| **Test result** | `SensorPacketDecoderTest`: 7/7 PASSED. Live `BleManager` GATT transfer: NOT TESTED (no physical ESP32). |
| **Missing functionality** | `BleManager.resolveCommandResponse` sets `latencyMs = 0L` instead of measuring round-trip time from `startedAt` in `sendCommand`. `BleProtocolConfig` UUIDs are not yet editable in UI. |
| **Hardware or firmware dependency** | Requires XIAO ESP32-S3 Sense firmware advertising `"SmartVision"` and implementing `docs/HARDWARE_PROTOCOL.md`. |
| **Recommended correction** | Compute `latencyMs = SystemClock.elapsedRealtime() - startedAt` inside `BleManager.sendCommand` upon `deferred.await()` completion. |

---

### B. VL53L5CX 8×8 ToF Distance Integration

| Field | Details |
|---|---|
| **Feature name** | VL53L5CX 64-Zone Distance Decoding, Region Summarization & 8×8 Heatmap |
| **Implementation status** | **REAL BUT UNVERIFIED** (Processing & Heatmap UI: **REAL AND VERIFIED**; Physical VL53L5CX BLE input: **REAL BUT UNVERIFIED**) |
| **Source file path** | `connectivity/SensorPacketDecoder.kt`, `connectivity/TofProcessor.kt`, `presentation/components/SmartVisionComponents.kt`, `presentation/sensors/SensorMonitorScreen.kt` |
| **Class and function** | `SensorPacketDecoder.decodeTof`, `TofProcessor.summarize`, `TofProcessor.robustRegionMin`, `TofHeatmapGrid` |
| **Data source** | `DataProvenance.REAL_HARDWARE` 203-byte binary BLE packets in `REAL_HARDWARE` mode; `MockSensorProvider` sweeping `sin`/`cos` pattern in `FULL_SIMULATION` mode. |
| **Actual implementation evidence** | Decodes 64 `uint16` mm values and 64 `uint8` validity flags (`5`, `9`, `1` accepted; `0xFFFF` rejected), applies horizontal/vertical flip mapping, divides into Left (`0..2`), Centre (`3..4`), Right (`5..7`), rejects isolated single-zone spikes (>35% & >250 mm jump), applies EMA smoothing (`alpha = 0.45f`), tracks 2,000 ms freshness, and renders interactive clickable 8×8 heatmap in mm/cm. |
| **Test performed** | `TofAndImuTest` (3 ToF tests), `SensorPacketDecoderTest`, and emulator UI inspection (`sv_lab2.png`). |
| **Test result** | All unit tests PASSED; emulator heatmap dynamically updates from simulated 10 Hz stream and supports zone tap inspection. |
| **Missing functionality** | Configurable flip/column calibration in `TofZoneMappingConfig` is not exposed in Settings UI (uses defaults). |
| **Hardware or firmware dependency** | Physical VL53L5CX wiring, orientation confirmation, and ESP32 BLE framing. |
| **Recommended correction** | Expose `TofZoneMappingConfig` flip toggles in Developer Diagnostics once physical glasses mounting orientation is finalized. |

---

### C. LSM6DS0 6-Axis IMU Integration

| Field | Details |
|---|---|
| **Feature name** | LSM6DS0 Accel/Gyro Decoding, Complementary Filter, Live Plotter & Zero Reference |
| **Implementation status** | **PARTIALLY IMPLEMENTED** (Decoding, filter & plotter: **REAL AND VERIFIED**; Zero-reference in Real Hardware mode: **MISSING**; Physical IMU: **UNVERIFIED**) |
| **Source file path** | `connectivity/SensorPacketDecoder.kt`, `connectivity/ImuFilter.kt`, `connectivity/BleManager.kt`, `connectivity/HardwareConnectionManager.kt`, `hardwarelab/SerialPlotterManager.kt` |
| **Class and function** | `SensorPacketDecoder.decodeImu`, `ImuFilter.update`, `ImuFilter.zeroReference`, `ImuFilter.calibrateGyroBias`, `HardwareConnectionManager.zeroImuReference` |
| **Data source** | Real BLE 34-byte float32 packets in `REAL_HARDWARE` mode; `MockSensorProvider` `sin`/`cos` curves in `FULL_SIMULATION`. |
| **Actual implementation evidence** | Decodes 6 IEEE-754 floats (`m/s²`, `°/s`), rejects NaN/Infinity, computes complementary-filtered roll/pitch (`alpha = 0.98f`) and relative yaw delta (explicitly documented as drifting without magnetometer), and plots bounded live waveforms in `SerialPlotterCanvas`. |
| **Test performed** | `TofAndImuTest.complementaryFilterEstimatesFlatOrientationAndZerosReference`, `SensorPacketDecoderTest`, and emulator Serial Plotter (`sv_lab2.png`, `sv_lab3.png`). |
| **Test result** | Unit tests PASSED; emulator plotter rendered 100+ live samples smoothly. |
| **Missing functionality** | **Defect**: `HardwareConnectionManager.zeroImuReference()` only calls `mockSensorProvider.zeroImuReference()` and skips `BleManager.imuFilter` when in `REAL_HARDWARE` mode. Also `ImuFilter.calibrateGyroBias()` is implemented in `ImuFilter.kt` but has no UI trigger. |
| **Hardware or firmware dependency** | Physical LSM6DS0 breakout on I2C/SPI with ESP32-S3 Sense. |
| **Recommended correction** | Add `fun zeroImuReference()` and `fun calibrateGyroBias(samples)` to `BleManager` and invoke them from `HardwareConnectionManager.zeroImuReference()` when in `REAL_HARDWARE` mode. |

---

### D. ESP32 Wi-Fi Camera & Smartphone CameraX

| Field | Details |
|---|---|
| **Feature name** | ESP32 HTTP MJPEG/JPEG Stream & Smartphone CameraX Provider |
| **Implementation status** | **REAL BUT UNVERIFIED** (`WifiCameraManager` and `PhoneCameraProvider` both contain real implementations; ESP32 stream untested without hardware, CameraX untested on physical camera UI flow) |
| **Source file path** | `connectivity/WifiCameraManager.kt`, `connectivity/PhoneCameraProvider.kt`, `core/network/LocalNetworkGuard.kt` |
| **Class and function** | `WifiCameraManager.startStream`, `parseMjpegStream`, `emitDecodedJpeg`, `captureSingleFrame`; `PhoneCameraProvider.startStream`, `processImageProxy` |
| **Data source** | ESP32 HTTP endpoint (`http://192.168.4.1/stream` & `/capture`) bound to `TRANSPORT_WIFI` `Network.socketFactory`; CameraX `ImageAnalysis` (`STRATEGY_KEEP_ONLY_LATEST`, `RGBA_8888`) in `PHONE_CAMERA_TEST`. |
| **Actual implementation evidence** | `WifiCameraManager` binds OkHttp to Android's `TRANSPORT_WIFI` network so cellular internet stays usable, enforces RFC1918-only cleartext via `LocalNetworkGuard`, parses JPEG `0xFFD8`..`0xFFD9` boundaries, measures real FPS/kbps/dropped frames/latency, and retries with bounded backoff. |
| **Test performed** | `NavigationAndHardwareLabTest.enforcesLocalCleartextOnlyAndDiagnosticAllowlist` (`LocalNetworkGuard`). ESP32 HTTP stream & CameraX physical camera NOT tested. |
| **Test result** | `LocalNetworkGuard` unit test PASSED. Live MJPEG/CameraX hardware capture unverified. |
| **Missing functionality** | **Defect**: `PhoneCameraProvider.bindLifecycle(owner)` is only called in `LiveCameraAiScreen`. Launching `WalkingAssistanceScreen` in `PHONE_CAMERA_TEST` directly from `HomeScreen` leaves `boundLifecycleOwner == null` and puts CameraX in `DEGRADED`. Also `parseMjpegStream` scans raw `FFD8`/`FFD9` markers rather than multipart boundaries (`Content-Length`). |
| **Hardware or firmware dependency** | Physical ESP32-S3 OV2640/OV3660 HTTP MJPEG server; physical phone or webcam-backed emulator camera verification. |
| **Recommended correction** | Bind `PhoneCameraProvider` to `MainActivity` lifecycle (or active `ComponentActivity`) when starting `PHONE_CAMERA_TEST` from anywhere in the app, and add multipart `Content-Length` parsing in `WifiCameraManager`. |

---

### E. Local AI Object Detection & Sensor Fusion

| Field | Details |
|---|---|
| **Feature name** | On-Device YOLOv8n LiteRT Inference, Direction Classification & Sensor Fusion |
| **Implementation status** | **REAL AND VERIFIED** (Inference on real controlled images + postprocessing + fusion verified; physical glasses calibration pending) |
| **Source file path** | `assets/models/yolov8n.tflite`, `ai/ObjectDetector.kt`, `ai/ModelManager.kt`, `ai/ImagePreprocessor.kt`, `ai/DetectionPostprocessor.kt`, `ai/ObstacleAnalyzer.kt`, `ai/SensorFusionEngine.kt` |
| **Class and function** | `ObjectDetector.initialize`, `detect`, `ImagePreprocessor.preprocess`, `DetectionPostprocessor.decodeYoloOutput`, `DirectionClassifier.classify`, `ObstacleAnalyzer.associateAndAnalyze`, `SensorFusionEngine.start` |
| **Data source** | Local asset `yolov8n.tflite` (12.27 MB, `[1, 640, 640, 3]` -> `[1, 84, 8400]`) + `coco_labels.txt` + `HardwareConnectionManager` frames/sensors. Zero cloud AI calls. |
| **Actual implementation evidence** | Performs aspect-preserving RGB letterboxing to `FLOAT32 [0..1]`, runs LiteRT `Interpreter` (2 CPU threads), decodes `[84, 8400]` / `[N, 6]`, executes class-aware IoU NMS (`0.45f`), maps `LEFT`/`CENTRE`/`RIGHT`, associates ToF only on fresh single-object non-rapid-head-turn (`|gyroZ| <= 120 °/s`) conditions, applies 150 mm hysteresis, and runs independent 10 Hz ToF hazard checks. |
| **Test performed** | `AiAndFusionTest` (4 unit tests), `SmartVisionEndToEndTest.localYoloLiteRtInitializesAndRunsOnSimulatedCamera`, and new `RealYoloDetectionTest` on emulator `Medium_Phone` using real COCO photographs (`bus.jpg`, `zidane.jpg`). |
| **Test result** | **PASSED**: On `bus.jpg`, LiteRT detected 4 real objects (`person:0.89@RIGHT`, `person:0.88@CENTRE`, `person:0.88@LEFT`, `bus:0.84@CENTRE`, inference latency `1223 ms` on 2-thread x86_64 emulator CPU). On `zidane.jpg`, detected 2 objects (`person:0.83@CENTRE`, `person:0.83@RIGHT`). |
| **Missing functionality** | `ObjectDetector` uses CPU only (`setUseNNAPI(false)`); 640×640 FP32 CPU inference took `1223 ms` on emulator (~0.8 FPS vs 5–10 FPS target). `SensorFusionEngine` does not yet invoke ByteTrack ID tracking. |
| **Hardware or firmware dependency** | Physical ARM64 device benchmarking and camera-to-VL53L5CX extrinsic calibration. |
| **Recommended correction** | Benchmark `yolov8n` at `--imgsz 320` or FP16/GPU delegate on target ARM64 smartphone to meet 5–10 FPS real-time latency. |

---

### F. Bluetooth Earbuds, TTS, STT & Audio Priority

| Field | Details |
|---|---|
| **Feature name** | Bluetooth Audio Routing, TTS, Speech Recognition, Voice Intent Parser & Priority Arbitration |
| **Implementation status** | **REAL AND VERIFIED** (Intent parsing, priority arbitration, TTS init) / **REAL BUT UNVERIFIED** (Physical BT earbuds HFP/SCO microphone & live spoken recognition) |
| **Source file path** | `audio/BluetoothAudioManager.kt`, `audio/TextToSpeechManager.kt`, `audio/SpeechRecognitionManager.kt`, `audio/AudioPriorityManager.kt`, `guidance/VoiceIntentParser.kt`, `guidance/GuidanceEngine.kt` |
| **Class and function** | `BluetoothAudioManager.refreshAudioDevices`, `enableBluetoothVoiceRouting`, `AudioPriorityManager.submit`, `TextToSpeechManager.speak`, `SpeechRecognitionManager.startListening`, `VoiceIntentParser.parse`, `GuidanceEngine.processVoiceTranscript` |
| **Data source** | Android `AudioManager`, `AudioDeviceCallback`, `TextToSpeech`, `SpeechRecognizer` (`createOnDeviceSpeechRecognizer` on API 31+ with `EXTRA_PREFER_OFFLINE`). |
| **Actual implementation evidence** | Inspects both `GET_DEVICES_OUTPUTS` and `GET_DEVICES_INPUTS` independently; enforces `P0`..`P4` preemption, duplicate cooldowns, stale expiration, and interrupted navigation resumption; stops TTS before opening mic (echo guard); parses 14+ offline voice intents deterministically. |
| **Test performed** | `AudioPriorityTest`, `NavigationAndHardwareLabTest` (intent parser), emulator `SelfTestRunner` (`TTS=Ready, OnDeviceSTT=true`). |
| **Test result** | Unit tests PASSED; emulator verified `TTS=Ready` and `OnDeviceSTT=true`. Physical BT earbuds NOT connected (`Bluetooth Earbuds: NOT CONNECTED`). |
| **Missing functionality** | `GuidanceEngine.startVoiceCommandListening()` does not forward `settings.languageCode` to `SpeechRecognitionManager.startListening()`. Bundled Vosk offline STT fallback is not integrated (relies on Android system on-device STT). |
| **Hardware or firmware dependency** | Physical smartphone + paired Bluetooth earbuds with HFP/BLE Headset mic. |
| **Recommended correction** | Pass `settings.languageCode` into `speechRecognitionManager.startListening(...)` and verify HFP/SCO routing on physical earbuds. |

---

### G. GPS Navigation & MapLibre Visualization

| Field | Details |
|---|---|
| **Feature name** | Android GPS, OpenRouteService Walking Routing, Rerouting & Map Display |
| **Implementation status** | **PARTIALLY IMPLEMENTED** / **SIMULATION ONLY at runtime without API keys** |
| **Source file path** | `navigation/LocationManager.kt`, `navigation/OpenRouteServiceClient.kt`, `navigation/RouteProgressTracker.kt`, `navigation/NavigationEngine.kt`, `simulation/MockNavigationProvider.kt`, `presentation/navigation/NavigationScreen.kt` |
| **Class and function** | `LocationManager.startUpdates`, `OpenRouteServiceClient.searchDestinations`, `buildWalkingRoute`, `RouteProgressTracker.evaluateProgress`, `NavigationEngine`, `MapLibreContainer` |
| **Data source** | Real Android `LocationManager` (`FUSED_PROVIDER`/`GPS_PROVIDER`/`NETWORK_PROVIDER`) + OpenRouteService HTTP API (`foot-walking`) when `ORS_API_KEY` is configured; currently defaults to `MockNavigationProvider` (`DEMO / SIMULATED ROUTE`) because `local.properties` has blank `ORS_API_KEY` and `MAPLIBRE_STYLE_URL`. |
| **Actual implementation evidence** | Real Haversine progress/off-route (>28 m)/arrival (<=15 m) tracker, real Retrofit GeoJSON & Pelias parser, and real Android `LocationManager` listeners exist. |
| **Test performed** | `NavigationAndHardwareLabTest` (GeoJSON parsing, progress, off-route, arrival) and emulator `NavigationScreen` (`sv_nav.png`). |
| **Test result** | Unit tests PASSED. On emulator, `NavigationScreen` displays `DEMO NAVIGATION MODE: ORS_API_KEY not configured` and vector fallback canvas. Live ORS HTTP requests not executed (no API key). |
| **Missing functionality** | **Gap**: `NavigationScreen`'s `MapLibreContainer` configures `map.setStyle(styleUrl)` and camera position, **but does not render the `WalkingRoute.polyline` on MapLibre** via `GeoJsonSource`/`LineLayer`. Also `NavigationEngine` automatically falls back to `MockNavigationProvider` on ORS failure, which should be gated carefully if a user configured a real key and expects an explicit offline/quota error instead of a demo route. |
| **Hardware or firmware dependency** | Valid `ORS_API_KEY` & `MAPLIBRE_STYLE_URL` in `local.properties` + outdoor GPS fix. |
| **Recommended correction** | Add `GeoJsonSource` + `LineLayer` polyline rendering inside `MapLibreContainer.getMapAsync`, and surface explicit error state when `ORS_API_KEY` is configured but network/API fails rather than silently switching to demo candidates. |

---

### H. Hardware Testing Lab (Serial Monitor, Plotter, Testers & Export)

| Field | Details |
|---|---|
| **Feature name** | Developer Mode Hardware Testing Lab |
| **Implementation status** | **REAL AND VERIFIED** (Lab logic, heatmap, plotter, monitor, allowlist, self-test, TXT/CSV/JSON export verified on simulated mode) / **REAL BUT UNVERIFIED** against physical ESP32 |
| **Source file path** | `hardwarelab/HardwareTestManager.kt`, `ComponentTesters.kt`, `SerialMonitorManager.kt`, `SerialPlotterManager.kt`, `DiagnosticCommandManager.kt`, `SelfTestRunner.kt`, `DiagnosticReportExporter.kt`, `presentation/hardwarelab/HardwareLabScreen.kt` |
| **Class and function** | `BoardTester`, `BluetoothTester`, `WifiTester`, `CameraTester`, `TofSensorTester`, `ImuTester`, `AudioTester`, `PowerMonitor`, `SerialMonitorManager`, `SerialPlotterManager`, `DiagnosticCommandManager.executeRawInput`, `SelfTestRunner.runAllTests`, `DiagnosticReportExporter.writeReportFile` |
| **Data source** | Reuses `HardwareConnectionManager` (`BleManager` + `WifiCameraManager` in `REAL_HARDWARE`; `MockSensorProvider` + `MockCameraProvider` in `FULL_SIMULATION`). |
| **Actual implementation evidence** | Disconnected devices return `NOT_CONNECTED`; missing battery telemetry returns `NOT_SUPPORTED` (`"Battery telemetry unavailable."`); disruptive commands (`TEST_CAMERA`, `TEST_TOF`, `TEST_IMU`, `STOP_SENSOR_STREAM`, `STOP_CAMERA`) return `BUSY_ASSISTANCE_ACTIVE` while Walking Assistance runs; non-allowlisted commands are blocked locally (`UNSUPPORTED_COMMAND`); guided `Verify ToF` compares centre zone against known target cm; exports TXT/CSV/JSON without GPS/images/audio. |
| **Test performed** | `NavigationAndHardwareLabTest` (allowlist & exporter), emulator walkthrough (`sv_lab1.png`..`sv_lab3.png`, `sv_selftest.png`). |
| **Test result** | PASSED on emulator in Full Simulation: Board/BLE/Wi-Fi/Camera/ToF/IMU reported `PASS [SIMULATED]`, Audio reported `NOT CONNECTED` (no BT earbuds), Battery reported `NOT SUPPORTED [SIMULATED]`. |
| **Missing functionality** | `SerialPlotterManager.exportCsv()` and `SerialMonitorManager.exportLogsAsText()` are not exposed as dedicated UI buttons on `HardwareLabScreen` (only full report `TXT`/`CSV`/`JSON` export is wired). `SerialMonitorManager` does not reload historical logs from Room `DiagnosticLogDao` on launch. |
| **Hardware or firmware dependency** | Physical XIAO ESP32-S3 Sense firmware for live wireless logs and real diagnostic command ACKs. |
| **Recommended correction** | Add `Export Plot CSV` and `Export Logs` buttons in `HardwareLabScreen` and load recent `DiagnosticLogDao` rows on `SerialMonitorManager` init if desired. |

---

### I. Background Services, Persistence & 12 UI Screens

| Field | Details |
|---|---|
| **Feature name** | Foreground Services, Room/DataStore & 12 Compose Screens |
| **Implementation status** | **REAL AND VERIFIED** (12 screens & preferences verified; background lock-screen persistence on physical OEM device **UNVERIFIED**) |
| **Source file path** | `services/WalkingAssistanceService.kt`, `services/NavigationForegroundService.kt`, `data/database/SmartVisionDatabase.kt`, `data/repositories/SettingsRepositoryImpl.kt`, `presentation/**` |
| **Class and function** | `WalkingAssistanceService.onStartCommand`, `NavigationForegroundService.onStartCommand`, `SmartVisionApp`, `SmartVisionViewModel` |
| **Data source** | DataStore Preferences, Room SQLite, Hilt singleton engines. |
| **Actual implementation evidence** | All 12 screens exist and are wired to `SmartVisionViewModel`: Splash, FirstTimeSetup, Home, Devices, WalkingAssistance, LiveCameraAi, SensorMonitor, Navigation, VoiceAssistant, Settings, HardwareLab, Diagnostics. Every button invokes a working ViewModel action. |
| **Test performed** | `UiAccessibilityTest`, `SmartVisionEndToEndTest`, and emulator visual inspection across Onboarding, Home, Walking Assistance, Settings, Hardware Lab, Self-Test, Navigation. |
| **Test result** | PASSED. |
| **Missing functionality** | `SettingsScreen` displays `"Language: English"` as static text without an interactive selector (since Hindi/Marathi lexicons are deferred). `WalkingAssistanceService` declares `connectedDevice|camera|microphone` in manifest but only passes `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` in `startForeground(...)`. |
| **Hardware or firmware dependency** | Long-running locked-screen Doze/thermal testing on physical Android phone. |
| **Recommended correction** | Pass dynamic `ServiceInfo` foreground service flags matching active camera/mic/connectedDevice usage on API 34+, and test locked-screen operation on physical device. |

---

## 5. Automated & Emulator Verification Summary Executed During Audit

| Check | Command | Scope | Result |
|---|---|---|---|
| Unit & Robolectric Tests | `./gradlew :app:testDebugUnitTest` | `AiAndFusionTest` (4), `AudioPriorityTest` (1), `SensorPacketDecoderTest` (7), `TofAndImuTest` (4), `NavigationAndHardwareLabTest` (5), `UiAccessibilityTest` (1) | **22/22 PASSED** (0 failures, 0 skipped) |
| Instrumentation & Real AI Verification | `./gradlew :app:connectedDebugAndroidTest` | `SmartVisionEndToEndTest` (2) + `RealYoloDetectionTest` (1, using `bus.jpg` & `zidane.jpg` on bundled `yolov8n.tflite`) | **3/3 PASSED** on `Medium_Phone(AVD) - 16` |
| Debug APK Verification | ZIP inspection of `app/build/outputs/apk/debug/app-debug.apk` | `yolov8n.tflite` (12.27 MB), `coco_labels.txt`, `libtensorflowlite_jni.so`, `libmaplibre.so`, `libimage_processing_util_jni.so` | **VERIFIED** |
| Physical Hardware Tests | N/A | ESP32 BLE, Wi-Fi MJPEG, physical VL53L5CX/LSM6DS0, physical BT earbuds, live ORS routing | **NOT TESTED** (hardware & API keys absent) |
