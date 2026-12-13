# SmartVision — Clean Software Architecture

## Architectural Pattern
SmartVision follows **MVVM + Clean Architecture** with unidirectional data flow (`StateFlow` / `SharedFlow`), Kotlin Coroutines, and **Hilt** dependency injection, built with Jetpack Compose and Material 3 targeting **Android 10+ (API 29+, compile/target SDK 35)**.

## Startup & Memory Discipline
To guarantee fast, crash-free launch on ~2–4 GB RAM devices without low-memory process termination:
- At startup, only `SmartVisionApplication`, Hilt, lightweight DataStore preferences (`SettingsRepositoryImpl`), and the 4-tab Compose shell initialize.
- **Deferred heavy components**: LiteRT (`ObjectDetector`), camera MJPEG/CameraX streaming, ESP32 sensor HTTP polling, GPS location listeners, `WalkingAssistanceService`, and Android `SpeechRecognizer` are initialized **only when explicitly started by the user**.
- `SmartVisionApplication.onTrimMemory` / `onLowMemory` and `SensorFusionEngine.stop()` release active `ObjectDetector` LiteRT interpreters immediately.
- `PhoneCameraProvider` holds a `WeakReference<LifecycleOwner>` so Activity instances cannot leak.

## Layer & Package Breakdown (`com.smartvision.app`)
- `core/`:
  - `AppConfig`: Default Wi-Fi glasses host (`192.168.55.21`), endpoints (`http://<host>/sensors`, `http://<host>:81/stream`), YOLO26n INT8 resolution configuration (`320` / `416` / `640` with `320` CPU XNNPACK baseline), ByteTrack & fusion timings.
  - `PerformanceProfileManager`: Event-driven thermal (`PowerManager.ThermalStatus`), RAM, and battery inspector refreshed on frame processing (no infinite background polling loop).
  - `PermissionHelper`, `LocalNetworkGuard`: Runtime permissions (`CAMERA`, `RECORD_AUDIO`, `ACCESS_FINE_LOCATION`/`COARSE`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`) and private-IP cleartext guard.
- `domain/`: Pure Kotlin domain models (`SensorFrame`, `TofFrame`, `ImuSample`, `DetectionResult`, `ObstacleHazard`, `AudioGuidanceModels`, `NavigationModels`, `HardwareLabModels`, `ConnectionState`) and provider interfaces.
- `connectivity/`:
  - `WifiSensorProvider`: Manual Wi-Fi HTTP/JSON client (`http://<host>/sensors`) parsing `{ "distance": [64 ints], "ax", "ay", "az", "gx", "gy", "gz" }` with finite checks, wrong-length/all-zero rejection, stale unchanged payload detection (`STAGNANT_LIMIT = 25`), shared per-Wi-Fi `OkHttpClient`, and clean `disconnect()` call cancellation.
  - `WifiCameraManager`: Bounded MJPEG stream parser (`http://<host>:81/stream`) with SOI/EOI JPEG validation, single active stream per session, FPS measurement, and latest-frame delivery (zero `/capture` dependency).
  - `PhoneCameraProvider`: Optional CameraX test mode with `WeakReference<LifecycleOwner>`.
  - `TofProcessor`: VL53L5CX 8×8 Left/Centre/Right zone processor, outlier filtering, Adaptive EMA smoothing, closing-speed, and Time-To-Collision calculation.
  - `ImuFilter`: 6-DoF Madgwick quaternion orientation filter + stationary gyro bias calibration.
  - `HardwareConnectionManager`: Unified manual facade exposing ESP32 connection/probe controls and sensor errors.
- `ai/`:
  - `ObjectDetector` & `ModelManager`: **Google LiteRT (`1.4.2`)** running **YOLO26n INT8** (`yolo26n_320_int8.tflite` CPU baseline, plus adaptive `416`/`640`).
  - `DetectionPostprocessor` & `DirectionClassifier`: NMS-free `[1, 300, 6]` decoder + `LEFT`/`CENTRE`/`RIGHT` classification.
  - `tracking/ByteTracker`: Lightweight two-stage IoU multi-object tracker.
  - `ObstacleAnalyzer` & `SensorFusionEngine`: Synchronizes camera detections, ToF zones, and Madgwick IMU orientation on a single dedicated AI worker thread.
- `audio/`:
  - `SpeechRecognitionManager`: On-demand Android on-device `SpeechRecognizer` (online fallback only when internet exists; destroys recognizer on completion/error/stop).
  - `BluetoothAudioManager`, `TextToSpeechManager`, `AudioPriorityManager`: Earbuds detection, volume control, Android Bluetooth Settings launch, and P0–P4 interruption queue.
- `guidance/`:
  - `VoiceIntentParser`: Deterministic parser supporting 12 commands (`START_ASSISTANCE`, `STOP_ASSISTANCE`, `NAVIGATE_TO`, `CONNECT_GLASSES`, `DISCONNECT_GLASSES`, `CONNECT_EARBUDS`, `DISCONNECT_EARBUDS`, `VOLUME_UP`, `VOLUME_DOWN`, `REPEAT_LAST_ALERT`, `CONNECTION_STATUS`, `CANCEL`).
  - `GuidanceEngine`: Coordinates `WalkingAssistanceService`, camera/sensor fusion, audio alerts, and voice actions.
- `navigation/`:
  - `LocationManager` & `GoogleMapsNavigationLauncher` & `NavigationEngine`: On-demand Fused Location + native fallback and official Google Maps pedestrian walking intents (`google.navigation:q=<dest>&mode=w`, zero paid APIs).
- `hardwarelab/`: `ComponentTesters`, `SelfTestRunner`, `HardwareTestManager`, and `DiagnosticReportExporter` (TXT/CSV/JSON).
- `services/`: Single foreground service (`WalkingAssistanceService`).
- `presentation/`: Minimal 4-tab Material 3 Compose UI (`Home`, `Devices`, `Navigate`, `Test`) plus toolbar `About SmartVision` page.
