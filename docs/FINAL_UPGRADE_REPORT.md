# SmartVision V1.0 — Final Upgrade & Implementation Report

## 1. Executive Summary
SmartVision (`com.smartvision.app`) has been directly upgraded to the finalized production technology stack without rebuilding the project from scratch. Legacy BLE glasses code (`BleManager`, `BleProtocolConfig`, `SensorPacketDecoder`), MapLibre/OpenRouteService routing (`OpenRouteServiceClient`, `RouteProgressTracker`), and `yolov8n.tflite` were removed cleanly after validating their replacements.

All core computer vision, sensor fusion, multi-object tracking, wake-word spotting, speech recognition, and NLP command parsing run **100% locally on the Android smartphone**, while turn-by-turn pedestrian navigation is handed off via free Google Maps Android Intents alongside concurrent SmartVision foreground obstacle assistance.

---

## 2. Final Implemented Technology Stack

| Subsystem | Implemented Technology | Verification Status |
|---|---|---|
| Local AI Runtime | Google LiteRT `1.4.2` (`litert`, `litert-gpu:1.4.2`) | **Verified** on Android 16 emulator |
| Object Detector | **YOLO26n INT8** (`320`, `416`, `640` adaptive models, COCO 80 classes, NMS-free `[1, 300, 6]`) | **Verified** (`RealYoloDetectionTest` passed across all 3 sizes) |
| Hardware Acceleration | Automatic LiteRT `GpuDelegate` with 4-thread CPU XNNPACK fallback | **Verified** (CPU fallback tested on emulator; physical GPU test pending arm64 phone) |
| Multi-Object Tracking | Pure-Kotlin **ByteTrack** (`ByteTracker.kt`, IoU two-stage matching + velocity prediction) | **Verified** via unit tests (`AiAndFusionTest`) |
| Distance Sensor Filter | **Adaptive EMA** + outlier rejection + closing-speed (m/s) & **TTC** (`TofProcessor.kt`) | **Verified** via unit tests (`TofAndImuTest`) |
| IMU Orientation Filter | 6-DoF **Madgwick quaternion filter** (`ImuFilter.kt`, tunable `beta`, zero-ref calibration) | **Verified** via unit tests (`TofAndImuTest`) |
| Sensor Fusion & Safety | Calibrated spatial-temporal camera/ToF/IMU fusion + **Dynamic Risk Assessment** (`ObstacleAnalyzer.kt`, `SensorFusionEngine.kt`) | **Verified** via unit tests (`AiAndFusionTest`) |
| Glasses Connectivity | **Wi-Fi only**: HTTP MJPEG (`:81/stream`) + HTTP JSON (`:82/api/sensors`), BLE glasses code removed | **Verified** (Unit + UI disconnected-state tests; live ESP32 hardware test pending) |
| Voice Pipeline | **sherpa-onnx 2.0.4** (`sherpa-onnx-static-link-onnxruntime-2.0.4.aar`): Silero VAD + `"Hey Smart Glasses"` KWS + Moonshine Tiny quantized ASR + Android fallback | **Compiled & Packaged** (`SherpaVoiceEngine`, assets bundled; live mic test pending device/earbuds) |
| NLU & Dialog | **Hybrid NLP** (`VoiceIntentParser.kt`), `ConversationContextManager`, `ValidatedActionRegistry` | **Verified** via unit tests (`NavigationAndHardwareLabTest`) |
| Audio Output & Routing | Android `TextToSpeech` + `AudioPriorityManager` (`P0`–`P4`) + `BluetoothAudioManager` (earbuds retained) | **Verified** (`AudioPriorityTest`; physical earbuds test pending) |
| GPS & Navigation | Google **Fused Location Provider** (`play-services-location:21.3.0`) + **Google Maps Android Walking Intents** (`google.navigation:q=...&mode=w`) | **Verified** (`NavigationAndHardwareLabTest`, `<queries>` manifest checked) |
| Performance & Thermals | Android **Thermal API** (`PowerManager.ThermalStatus`), `PerformanceProfileManager` (`LITE`/`BALANCED`/`PERFORMANCE`), **Adaptive Inference Scheduling** | **Verified** via unit tests (`AiAndFusionTest`) |
| UI & Architecture | Kotlin, Jetpack Compose, Material 3, Hilt, Room, DataStore, Coroutines, StateFlow, MVVM + Clean Architecture | **Verified** (`assembleDebug`, `assembleRelease`, `SmartVisionEndToEndTest`) |

---

## 3. Bundled Offline Model & Native Asset Inventory

| Asset Path | Size (Bytes) | Role |
|---|---|---|
| `app/src/main/assets/models/yolo26n_320_int8.tflite` | 3,100,689 | YOLO26n INT8 Lite profile detector |
| `app/src/main/assets/models/yolo26n_416_int8.tflite` | 3,135,889 | YOLO26n INT8 Balanced profile detector |
| `app/src/main/assets/models/yolo26n_640_int8.tflite` | 3,252,330 | YOLO26n INT8 Performance profile detector |
| `app/src/main/assets/labels/coco_labels.txt` | 621 | COCO 80-class labels |
| `app/src/main/assets/sherpa-vad/silero_vad.int8.onnx` | 212,860 | Silero Voice Activity Detection |
| `app/src/main/assets/sherpa-kws/encoder.int8.onnx` | 4,000,908 | Keyword Spotter encoder (`Hey Smart Glasses`) |
| `app/src/main/assets/sherpa-kws/decoder.onnx` | 1,063,189 | Keyword Spotter decoder |
| `app/src/main/assets/sherpa-kws/joiner.int8.onnx` | 163,380 | Keyword Spotter joiner |
| `app/src/main/assets/sherpa-kws/tokens.txt` | 5,006 | Keyword Spotter SentencePiece vocabulary |
| `app/src/main/assets/sherpa-kws/keywords.txt` | 35 | Encoded trigger (`▁HE Y ▁S M AR T ▁G LA S S ES`) |
| `app/src/main/assets/sherpa-asr/encoder_model.ort` | 13,281,600 | Moonshine Tiny quantized ASR encoder |
| `app/src/main/assets/sherpa-asr/decoder_model_merged.ort` | 30,412,256 | Moonshine Tiny quantized merged decoder |
| `app/src/main/assets/sherpa-asr/tokens.txt` | 549,350 | Moonshine BPE vocabulary |

---

## 4. Test & Benchmark Results (Final Build State)

### 4.1 Unit Tests (`:app:testDebugUnitTest`)
- **Total**: **23 tests**, **0 failures**, **0 skipped**, **0 errors**:
  - `AiAndFusionTest`: 6/6 passed
  - `AudioPriorityTest`: 1/1 passed
  - `TofAndImuTest`: 5/5 passed
  - `WifiSensorProviderTest`: 3/3 passed
  - `NavigationAndHardwareLabTest`: 7/7 passed
  - `UiAccessibilityTest`: 1/1 passed

### 4.2 Instrumentation Tests (`:app:connectedDebugAndroidTest` on `Medium_Phone(AVD) - 16`)
- **Total**: **3 tests**, **0 failures**, **0 skipped**, **0 errors**:
  - `RealYoloDetectionTest.detectsRealObjectsAcrossAdaptiveYolo26nInt8Resolutions` (`4.662s`):
    - **320x320 INT8** (`LiteRT CPU (4 threads)`): **159 ms**, `5` detections on `bus.jpg` (`person:0.88@LEFT`, `person:0.82@CENTRE`, `bus:0.79@CENTRE`, `person:0.47@RIGHT`, `person:0.38@LEFT`)
    - **416x416 INT8** (`LiteRT CPU (4 threads)`): **188 ms**, `6` detections on `bus.jpg` (`person:0.89@LEFT`, `person:0.89@CENTRE`, `bus:0.83@CENTRE`, `person:0.69@RIGHT`, `person:0.69@RIGHT`, `person:0.50@LEFT`)
    - **640x640 INT8** (`LiteRT CPU (4 threads)`): **413 ms**, `5` detections on `bus.jpg` (`bus:0.93@CENTRE`, `person:0.92@LEFT`, `person:0.91@CENTRE`, `person:0.87@RIGHT`, `person:0.54@LEFT`)
  - `SmartVisionEndToEndTest.devicesAndCameraShowRealDisconnectedStatesWithoutFakeData` (`18.323s`): Passed
  - `SmartVisionEndToEndTest.onboardingToHomeSettingsAndAboutFlow` (`7.098s`): Passed

*(Note: Emulator timings use CPU fallback due to absence of physical mobile GPU hardware; physical 2021+ Android hardware is expected to achieve significantly lower latency with LiteRT GPU acceleration and should be benchmarked in Hardware Testing Lab.)*

### 4.3 Generated APK Deliverables
- **Debug APK**: `app/build/outputs/apk/debug/app-debug.apk` — **278,530,489 bytes (~265.63 MiB)**
- **Optimized Release APK**: `app/build/outputs/apk/release/app-release-unsigned.apk` — **119,388,926 bytes (~113.86 MiB)** (built with R8 code minification, resource shrinking, `lintVitalRelease` clean, and ARM ABI filtering `arm64-v8a` + `armeabi-v7a`). *(Note: Unsigned because release signing keystore is intentionally outside source control.)*

---

## 5. Removed Legacy Code, Models, Settings & Dependencies
- Removed Bluetooth glasses stack: `BleManager.kt`, `BleProtocolConfig.kt`, `SensorPacketDecoder.kt`, `SensorPacketDecoderTest.kt`, and `BLUETOOTH` / `BLUETOOTH_ADMIN` / `BLUETOOTH_SCAN` / `bluetooth_le` manifest requirements.
- Removed paid/external-route stack: `OpenRouteServiceClient.kt`, `RouteProgressTracker.kt`, `maplibre-android` dependency, `ORS_API_KEY`, and `MAPLIBRE_STYLE_URL` build fields.
- Removed obsolete `yolov8n.tflite` after verifying all three `yolo26n_{320,416,640}_int8.tflite` models on Android.
- Cleaned Settings UI to 7 focused sections, removing obsolete navigation key status and the non-functional Reduced Motion toggle while adding Hardware Calibration (`Madgwick beta`, zero-reference) and Performance Profile telemetry controls.

---

## 6. Pending Physical Hardware Verification
1. Live Wi-Fi connection between an Android smartphone and physical XIAO ESP32-S3 Sense running HTTP MJPEG (`:81/stream`) and HTTP JSON (`:82/api/sensors`) with populated `VL53L5CX` + `LSM6DS0` I2C hardware.
2. End-to-end physical voice test (`"Hey Smart Glasses"` wake-word + offline ASR) over paired Bluetooth earbuds.
3. On-device ARM GPU delegate latency & thermal stability testing on physical target Android 10–15 smartphones (4 GB+ RAM).
