# SmartVision V1.0 — Intelligent IoT Smart Glasses Android Application

**SmartVision** is a native Android assistive technology prototype designed for visually impaired pedestrians. It pairs wearable IoT smart glasses (**Seeed Studio XIAO ESP32-S3 Sense** + **VL53L5CX** 8×8 ToF sensor + **LSM6DS0** 6-axis IMU) with on-device AI (**Google LiteRT + YOLOv8n**), pedestrian GPS navigation (**OpenStreetMap / OpenRouteService / MapLibre**), **Bluetooth earbuds** audio input/output, and an integrated Arduino IDE-style **Hardware Testing Lab**.

> **Safety Notice**: SmartVision V1.0 is an experimental assistive prototype. It supplements—and must never replace—a white cane, guide dog, or trained mobility practices. It never announces that a path is "safe" or "clear", and does not claim reliable detection of staircases, potholes, drop-offs, or autonomous street crossings.

---

## 1. System Architecture

```text
XIAO ESP32-S3 Sense (Camera + VL53L5CX + LSM6DS0)
   ├── Wi-Fi (HTTP MJPEG/JPEG @ 320x240, 5–10 FPS) ──► WifiCameraManager
   └── BLE GATT (Compact Binary Packets @ ~10 Hz)   ──► BleManager + SensorPacketDecoder
                                                              │
                                                     HardwareConnectionManager
                                            (Switches explicitly: Real / Phone Cam / Simulated)
                                                              │
                     ┌────────────────────────────────────────┴────────────────────────────────────────┐
                     ▼                                                                                 ▼
          Local AI & Sensor Fusion                                                            GPS Pedestrian Navigation
  - ModelManager / ObjectDetector (LiteRT YOLOv8n)                                    - LocationManager (Android GPS/Fused)
  - DirectionClassifier (LEFT / CENTRE / RIGHT)                                       - OpenRouteServiceClient (foot-walking)
  - TofProcessor + ImuFilter (Complementary Filter)                                   - RouteProgressTracker + Rerouting
  - ObstacleAnalyzer (Conservative ToF-AI Association)                                - MapLibre / Vector Fallback Map
                     │                                                                                 │
                     └───────────────────────────────► GuidanceEngine ◄────────────────────────────────┘
                                                             │
                                                   AudioPriorityManager (P0–P4)
                                             ┌───────────────┴───────────────┐
                                             ▼                               ▼
                                    TextToSpeechManager         SpeechRecognitionManager
                                             └───────────────┬───────────────┘
                                                             ▼
                                                  BluetoothAudioManager
                                               (Earbuds Mic + Audio Output)
```

---

## 2. Technology Stack

- **Platform**: Native Android (minSdk 29 / Android 10, targetSdk/compileSdk 35)
- **Language & UI**: Kotlin, Jetpack Compose, Material 3 (High-Contrast + TalkBack semantics)
- **Architecture**: MVVM + Clean Architecture, `StateFlow`, Kotlin Coroutines, Hilt DI
- **Connectivity**: Android BLE/GATT (`BleManager`), OkHttp MJPEG/JPEG (`WifiCameraManager`), CameraX (`PhoneCameraProvider`)
- **Local AI**: Google LiteRT (`com.google.ai.edge.litert`) with pretrained YOLOv8n (100% on-device; zero external AI APIs)
- **Navigation**: Android `LocationManager`, OpenRouteService (`foot-walking`), MapLibre Android SDK
- **Storage**: Room Database (diagnostic logs, recent destinations), DataStore Preferences
- **Background Execution**: Android Foreground Services (`WalkingAssistanceService`, `NavigationForegroundService`)

---

## 3. Hardware Inventory (Target Wearable)

| Component | Qty | Role |
|---|---|---|
| Seeed Studio XIAO ESP32-S3 Sense | 1 | Main IoT controller (integrated Wi-Fi, BLE, camera) |
| VL53L5CX ToF Sensor | 1 | 8×8 (64-zone) multizone distance measurement |
| LSM6DS0 IMU | 1 | 6-axis accelerometer + gyroscope (no magnetometer) |
| 480mAh 3.7V LiPo + Switch + USB-C Charger | 2 / 1 | Portable power (wiring/telemetry owned by hardware team) |

---

## 4. Prerequisites & Installation

- **JDK**: JDK 17–23 (`C:\Program Files\Java\jdk-23`)
- **Android SDK**: Compile SDK 35, Build Tools 35.0.0 (`local.properties` sets `sdk.dir`)
- **Python 3.10+** (optional, only for exporting `yolov8n.tflite`)

---

## 5. Build & Run Instructions

1. Copy `local.properties.example` to `local.properties` and verify `sdk.dir`:
   ```properties
   sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
   ORS_API_KEY=
   MAPLIBRE_STYLE_URL=
   ```
2. Build the Debug APK:
   ```bash
   ./gradlew :app:assembleDebug
   ```
3. Run Unit & Robolectric UI Tests:
   ```bash
   ./gradlew :app:testDebugUnitTest
   ```
4. Install on connected device/emulator:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

---

## 6. Local AI Model Setup (YOLOv8n -> LiteRT)

All object detection runs strictly on-device. To bundle the YOLOv8n `.tflite` model:
```bash
pip install ultralytics tensorflow onnx onnx2tf
python scripts/export_yolo_model.py --weights yolov8n.pt --imgsz 640 --out app/src/main/assets/models/yolov8n.tflite
```
- If `yolov8n.tflite` is not present in `app/src/main/assets/models/`, the app enters an explicit **`Model Missing`** state (never fabricating detections) while continuing independent VL53L5CX proximity warnings.
- See [docs/AI_MODEL_SETUP.md](docs/AI_MODEL_SETUP.md) for tensor details and licensing notes (Ultralytics AGPL-3.0).

---

## 7. GPS Navigation Configuration

- Obtain a free-tier API key from [OpenRouteService](https://openrouteservice.org/dev/) and set `ORS_API_KEY` in `local.properties` (never commit `local.properties`).
- Optionally set `MAPLIBRE_STYLE_URL` for vector map tiles.
- When `ORS_API_KEY` is blank or offline, SmartVision uses `MockNavigationProvider` and explicitly labels every screen and instruction as **`DEMO / SIMULATED ROUTE`**.
- See [docs/NAVIGATION_SETUP.md](docs/NAVIGATION_SETUP.md).

---

## 8. Hardware Connection & Simulation Modes

Switch modes via **Settings -> Developer Mode -> Developer Diagnostics**:
1. **Full Simulation** (default without physical hardware): Uses `MockSensorProvider` (~10 Hz 8×8 ToF + IMU) and `MockCameraProvider` (320×240 @ 8 FPS), all explicitly tagged `SIMULATED`.
2. **Phone Camera + Simulated Sensors**: Runs real CameraX frames through local LiteRT inference paired with simulated ToF/IMU.
3. **Real Hardware (ESP32 BLE + Wi-Fi)**: Connects via BLE GATT (`SmartVision` device, protocol in [docs/HARDWARE_PROTOCOL.md](docs/HARDWARE_PROTOCOL.md)) and Wi-Fi HTTP stream (`http://192.168.4.1/stream`).
4. **GPS Navigation Test**: Uses smartphone GPS + configured pedestrian routing.

---

## 9. Hardware Testing Lab & Diagnostic Commands

Access path: **Settings -> Developer Mode -> Hardware Testing Lab**

Includes:
- **ESP32 Board & BLE Tester** (RSSI, MTU, packet rate, sequence-gap loss, `PING` RTT)
- **Camera & Wi-Fi Tester** (stream start/stop, snapshot capture, FPS, RFC1918 guard, internet coexistence)
- **VL53L5CX ToF Tester** (interactive 8×8 heatmap in mm/cm, zone inspection, guided known-distance test)
- **LSM6DS0 IMU Tester** (live XYZ, complementary roll/pitch, zero-reference)
- **Wireless Serial Monitor** (timestamped severity-filtered logs, search, pause, clear, export)
- **Serial Plotter** (real-time multi-signal chart with bounded buffer and CSV export)
- **Allowlisted Command Console**: `PING`, `GET_STATUS`, `GET_VERSION`, `GET_SENSOR_STATUS`, `TEST_CAMERA`, `TEST_TOF`, `TEST_IMU`, `START_SENSOR_STREAM`, `STOP_SENSOR_STREAM`, `START_CAMERA`, `STOP_CAMERA`, `GET_BATTERY`
- **Run All Tests** & **Export Report** (`TXT`, `CSV`, `JSON` without GPS/camera/mic PII)

---

## 10. Documentation Index

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- [docs/HARDWARE_PROTOCOL.md](docs/HARDWARE_PROTOCOL.md)
- [docs/HARDWARE_TESTING_LAB.md](docs/HARDWARE_TESTING_LAB.md)
- [docs/AI_MODEL_SETUP.md](docs/AI_MODEL_SETUP.md)
- [docs/NAVIGATION_SETUP.md](docs/NAVIGATION_SETUP.md)
- [docs/AUDIO_INTEGRATION.md](docs/AUDIO_INTEGRATION.md)
- [docs/ACCESSIBILITY.md](docs/ACCESSIBILITY.md)
- [docs/TESTING.md](docs/TESTING.md)
- [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md)
- [docs/DECISIONS.md](docs/DECISIONS.md)
- [docs/KNOWN_LIMITATIONS.md](docs/KNOWN_LIMITATIONS.md)
