# SmartVision Testing Strategy & Verification Matrix

## 1. Automated Unit Tests (`app/src/test/`)
Executed via `./gradlew :app:testDebugUnitTest --no-daemon --offline` — **23/23 tests passing (0 failures, 0 skipped, 0 errors)**:
- `AiAndFusionTest` (**6 tests**): `DirectionClassifier` L/C/R partitioning, YOLO tensor decoding + NMS, independent critical ToF hazards without camera detections, rapid head-turn semantic-distance suppression, **ByteTrack** persistent track ID matching across frames, and **PerformanceProfileManager** thermal throttling (`LITE` downgrade under thermal stress).
- `AudioPriorityTest` (**1 test**): P0 obstacle interruption over P2 navigation prompts, deduplication, and `safe` phrasing prohibition.
- `TofAndImuTest` (**5 tests**): VL53L5CX 8×8 L/C/R region mapping & invalid-zone filtering, isolated outlier spike rejection, stale-frame detection, **Madgwick ImuFilter** roll/pitch convergence & zero-reference calibration, and **Adaptive EMA** closing speed + Time-To-Collision estimation.
- `WifiSensorProviderTest` (**3 tests**): ESP32 `:82/api/sensors` JSON parsing, malformed packet rejection, and manual-only connection behavior without auto-reconnect.
- `NavigationAndHardwareLabTest` (**7 tests**): Hybrid NLP `VoiceIntentParser` intent extraction + fuzzy typo matching, `ConversationContextManager` confirmation flow, `GoogleMapsNavigationLauncher` walking URI construction, `DiagnosticReportExporter` PII-free export, and `HardwareTestManager` explicit hardware-not-connected reporting.
- `UiAccessibilityTest` (**1 test**): TalkBack semantics, connection-status labels without relying solely on color, and minimum touch target accessibility checks.

## 2. On-Device / Emulator Instrumentation Tests (`app/src/androidTest/`)
Executed via `./gradlew :app:connectedDebugAndroidTest --no-daemon --offline` on `Medium_Phone(AVD) - 16` — **3/3 tests passing (0 failures, 0 skipped, 0 errors)**:
- `RealYoloDetectionTest.detectsRealObjectsAcrossAdaptiveYolo26nInt8Resolutions` (`4.662s`): Loads all three real quantized models (`320`, `416`, `640`) through `ObjectDetector` on real test assets (`bus.jpg`, `zidane.jpg`) and verifies real `bus` and `person` detections and L/C/R direction assignments. Measured on `Medium_Phone` Android 16 emulator (`LiteRT CPU (4 threads)` fallback on x86_64 emulator GPU-absent environment):
  - `yolo26n_320_int8.tflite`: `159 ms` (`5` detections on `bus.jpg`: `person:0.88@LEFT`, `person:0.82@CENTRE`, `bus:0.79@CENTRE`, `person:0.47@RIGHT`, `person:0.38@LEFT`)
  - `yolo26n_416_int8.tflite`: `188 ms` (`6` detections on `bus.jpg`: `person:0.89@LEFT`, `person:0.89@CENTRE`, `bus:0.83@CENTRE`, `person:0.69@RIGHT`, `person:0.69@RIGHT`, `person:0.50@LEFT`)
  - `yolo26n_640_int8.tflite`: `413 ms` (`5` detections on `bus.jpg`: `bus:0.93@CENTRE`, `person:0.92@LEFT`, `person:0.91@CENTRE`, `person:0.87@RIGHT`, `person:0.54@LEFT`)
- `SmartVisionEndToEndTest.devicesAndCameraShowRealDisconnectedStatesWithoutFakeData` (`18.323s`): Verifies manual Wi-Fi scan UI and real disconnected/unavailable telemetry states without fake sensor/route injection.
- `SmartVisionEndToEndTest.onboardingToHomeSettingsAndAboutFlow` (`7.098s`): Verifies end-to-end navigation across Onboarding, Home, cleaned Settings, and About SmartVision screens.

## 3. Physical Hardware & Field Tests (Pending Physical Hardware)
- Live XIAO ESP32-S3 Sense Wi-Fi MJPEG stream (`:81/stream`) and HTTP JSON polling (`:82/api/sensors`) over local AP / hotspot.
- Physical GPU vs CPU inference latency benchmarking on a 2021+ mid-range ARM64 Android smartphone (emulator lacks hardware GPU Vulkan/OpenGL delegate).
- End-to-end Bluetooth earbuds `"Hey Smart Glasses"` KWS + offline Moonshine ASR voice test in outdoor noise.
- Physical VL53L5CX known-distance calibration, LSM6DS0 Madgwick orientation check, and live Google Maps pedestrian intent handoff under sighted supervision.
