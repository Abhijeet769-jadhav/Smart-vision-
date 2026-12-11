# SmartVision — Upgraded Software Architecture

## Architectural Pattern
SmartVision follows **MVVM + Clean Architecture** with unidirectional data flow (`StateFlow` / `SharedFlow`), Kotlin Coroutines, and **Hilt** dependency injection, built with Jetpack Compose and Material 3 targeting Android 10+ (API 29+, target/compile SDK 35) and smartphones with >=4 GB RAM.

## Layer & Package Breakdown (`com.smartvision.app`)
- `core/`:
  - `AppConfig`: Default Wi-Fi glasses endpoint (`192.168.4.1`, `:81/stream`, `:82/api/sensors`), adaptive YOLO26n INT8 resolution config, ByteTrack & sensor-fusion timing, and safety thresholds.
  - `PerformanceProfileManager`: Monitors Android `PowerManager.ThermalStatus` (Android 10+ Thermal API), battery status, and system memory (`ActivityManager.MemoryInfo`) to dynamically select `LITE` (320px), `BALANCED` (416px), or `PERFORMANCE` (640px) profiles and adaptive frame throttling intervals.
  - `PermissionHelper`, `LocalNetworkGuard`, `DiagnosticsLogger`: Runtime permissions (Wi-Fi/network, Location, Camera, Microphone, `BLUETOOTH_CONNECT` for earbuds only — glasses BLE permissions removed) and Wi-Fi/cellular coexistence helpers.
- `domain/`: Pure Kotlin domain models (`SensorFrame`, `TofFrame`, `ImuSample`, `DetectionResult`, `ObstacleHazard`, `AudioAlert`, `NavigationState`, `HardwareTestReport`, `ConnectionState`, `PerformanceTelemetry`) and repository/provider interfaces.
- `connectivity/`:
  - `WifiSensorProvider`: Connects manually to XIAO ESP32-S3 Sense over Wi-Fi (`:82/api/sensors`), parses HTTP JSON telemetry (`cameraReady`, `imuReady`, `tofReady`, 6-axis `accelerometer`/`gyroscope`, 64-zone VL53L5CX `distanceZones`, `nearestDistanceMM`), and supports user-initiated local IP/subnet discovery.
  - `WifiCameraManager`: HTTP MJPEG/JPEG streaming client (`:81/stream`, `/capture`) with private-IP enforcement, frame timestamping, measured FPS/dropped-frame tracking, and latest-frame emission.
  - `TofProcessor`: VL53L5CX 8×8 zone processor with invalid-zone filtering, single-zone outlier rejection, **Adaptive EMA** smoothing (faster alpha on large distance jumps), relative closing-speed (m/s) calculation, and Time-To-Collision (TTC) estimation.
  - `ImuFilter`: 6-DoF **Madgwick quaternion filter** (`beta` calibration, zero-reference reset, stationary gyro bias calibration, accelerometer/gyroscope pitch & roll estimation).
  - `HardwareConnectionManager`: Unified facade managing manual Wi-Fi glasses connectivity and Phone CameraX test mode.
- `ai/`:
  - `ObjectDetector` & `ModelManager`: **Google LiteRT** (`1.4.2`) runtime running **YOLO26n INT8** (`yolo26n_320_int8.tflite`, `yolo26n_416_int8.tflite`, `yolo26n_640_int8.tflite`) with automatic GPU delegate selection (`litert-gpu`) and 4-thread CPU XNNPACK fallback.
  - `DetectionPostprocessor` & `DirectionClassifier`: Decodes YOLO26n NMS-free `[1, 300, 6]` output tensors (plus fallback support for raw multi-anchor tensors), classifies `LEFT` / `CENTRE` / `RIGHT` relative directions, and applies calibrated FOV projection.
  - `tracking/ByteTracker`: Pure-Kotlin multi-object tracker using two-stage high/low-confidence IoU matching, linear velocity prediction, and persistent `trackId` assignment across frames.
  - `ObstacleAnalyzer` & `SensorFusionEngine`: Synchronizes camera detections (with `trackId`), calibrated spatial ToF zones, relative closing-speed / TTC, and Madgwick head-rotation rate for dynamic risk assessment (`CRITICAL`, `HIGH`, `MEDIUM`, `LOW`) and independent proximity fallback alerts when vision is occluded or rapid head movement occurs.
- `audio/`:
  - `SherpaVoiceEngine`: Offline voice pipeline bundled via `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` combining **Silero VAD** (`silero_vad.int8.onnx`), **Keyword Spotting** (`"Hey Smart Glasses"` via Sherpa Zipformer int8), and **Offline Speech Recognition** (Moonshine tiny quantized `.ort`).
  - `SpeechRecognitionManager`: Uses `SherpaVoiceEngine` offline first, with Android on-device `SpeechRecognizer` fallback.
  - `BluetoothAudioManager`, `TextToSpeechManager`, `AudioPriorityManager`: Bluetooth earbuds audio routing/monitoring, Android TTS, and unified P0–P4 priority interruption queue with deduplication and cooldowns.
- `guidance/`:
  - `GuidanceEngine`: Central arbiter merging obstacle hazards, Google Maps navigation launch events, audio/hardware state changes, and hands-free voice actions with **Adaptive Inference Scheduling**.
  - `VoiceIntentParser`: **Hybrid NLP** parser combining deterministic command rules with normalized Levenshtein/token fuzzy matching.
  - `ConversationContextManager` & `ValidatedActionRegistry`: Stateful multi-turn confirmation/slot dialog management (`Confirm`, `Cancel`, `Repeat`) and schema-validated action dispatch.
- `navigation/`:
  - `LocationManager`: **Google Fused Location Provider** (`play-services-location`) with native Android `LocationManager` fallback.
  - `GoogleMapsNavigationLauncher` & `NavigationEngine`: Launches official Google Maps pedestrian walking navigation (`google.navigation:q=<dest>&mode=w`, zero paid APIs) while keeping SmartVision walking assistance active via foreground services.
- `hardwarelab/`: Real hardware diagnostic testers (`BoardTester`, `CameraTester`, `TofSensorTester`, `ImuTester`, `WifiTester`, `AudioTester`, `PowerMonitor`), `SerialMonitorManager`, `SerialPlotterManager`, `SelfTestRunner`, and TXT/CSV/JSON `DiagnosticReportExporter`.
- `services/`: `WalkingAssistanceService` and `NavigationForegroundService` for concurrent background operation.
- `presentation/`: Material 3 accessible Jetpack Compose screens with full TalkBack support, dark/light/high-contrast themes, and hardware calibration controls.
