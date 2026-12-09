# SmartVision V1.0 — Software Architecture

## Architectural Pattern
SmartVision follows **MVVM + Clean Architecture** with unidirectional data flow (`StateFlow` / `SharedFlow`), Kotlin Coroutines, and **Hilt** dependency injection.

## Layer & Package Breakdown (`com.smartvision.app`)
- `core/`: App configuration (`AppConfig`, `BleProtocolConfig`), runtime permission manager, network routing helpers (`LocalNetworkGuard`, Wi-Fi/internet coexistence), and diagnostics utilities.
- `domain/`: Pure Kotlin domain models (`SensorFrame`, `TofFrame`, `ImuSample`, `DetectionResult`, `ObstacleHazard`, `AudioAlert`, `NavigationState`, `HardwareTestReport`, `ConnectionState`) and provider/repository interfaces.
- `connectivity/`:
  - `BleManager`: Android BLE GATT scanning, connection, MTU negotiation, notification subscription, auto-reconnect with bounded backoff, RSSI/packet loss tracking.
  - `SensorPacketDecoder`: Binary protocol parser + fragmentation reassembly + CRC-8 validation.
  - `WifiCameraManager`: HTTP MJPEG/JPEG streaming client with private-IP enforcement, frame timestamping, FPS/dropped-frame metrics, and latest-frame emission.
  - `HardwareConnectionManager`: Unified facade switching cleanly between Real Hardware, Phone Camera, and explicitly labeled Simulation providers.
- `ai/`:
  - `ModelManager` & `ObjectDetector`: Google LiteRT (`Interpreter`) YOLOv8n inference with letterboxing, normalization, NMS, CPU/NNAPI/GPU fallback, and explicit missing-model state (never fabricates detections).
  - `DirectionClassifier`: Maps bounding boxes into `LEFT` (0–33%), `CENTRE` (33–66%), `RIGHT` (66–100%) and aligns with calibrated ToF zones.
  - `SensorFusionEngine`: Synchronizes camera detections, VL53L5CX distances, and LSM6DS0 complementary-filtered roll/pitch with freshness checks, association uncertainty handling, and independent proximity warnings.
- `audio/`:
  - `BluetoothAudioManager`: Detects connected A2DP/SCO/BLE audio devices, routes communication microphone, monitors disconnects.
  - `TextToSpeechManager`, `SpeechRecognitionManager`, `AudioPriorityManager`: Priority queue (`P0`..`P4`) with interruption, cooldowns, expiration, and navigation resumption.
- `guidance/`:
  - `GuidanceEngine`: Central arbiter merging AI/ToF hazards, GPS navigation steps, connectivity/audio errors, and voice responses.
  - `VoiceIntentParser`: Deterministic offline intent parser supporting walking, navigation, status, and confirmation commands.
- `navigation/`:
  - `LocationManager`: Native Android `LocationManager` (`GPS_PROVIDER` / `FUSED_PROVIDER`) with accuracy monitoring.
  - `OpenRouteServiceClient` & `GeocodingService`: Pedestrian (`foot-walking`) routing and geocoding, plus explicitly labeled `MockNavigationProvider` when offline or unconfigured.
  - `NavigationEngine` & `RouteProgressTracker`: Step progression, remaining distance/ETA, off-route detection, and rerouting.
- `hardwarelab/`:
  - Individual component testers (`BoardTester`, `CameraTester`, `TofSensorTester`, `ImuTester`, `BluetoothTester`, `WifiTester`, `AudioTester`, `PowerMonitor`), `SerialMonitorManager`, `SerialPlotterManager`, `DiagnosticCommandManager`, `SelfTestRunner`, and `DiagnosticReportExporter` (TXT/CSV/JSON).
- `simulation/`: Explicitly labeled mock providers (`MockSensorProvider`, `MockCameraProvider`, `MockNavigationProvider`, `MockDiagnosticProvider`).
- `services/`: `WalkingAssistanceService` and `NavigationForegroundService` for continuous background operation with persistent notifications.
- `presentation/`: Material 3 accessible Jetpack Compose screens (12 screens) with high-contrast and TalkBack semantics.
