Historical report. Later handoff in 12_CURRENT_DEVELOPMENT_STATE.md takes precedence.

list all currently apllied functionalities and all 

Here is the current, code-verified state of **SmartVision** as of commit `68773a7` (`Stabilize startup, simplify 4-tab UI, and align ESP32 Wi-Fi protocol`).

---

### **1. Latest Updates, Current Standard & Progress**

- **Latest Milestone (`68773a7`)**: Stabilized startup by removing heavy eager-loading components (`sherpa-onnx` AAR + \~49 MB KWS/VAD/Moonshine models, Room DB, legacy screens, and background thermal polling), simplified the UI to 4 tabs + About, and aligned Wi-Fi communication to the actual ESP32-S3 firmware (`http://192.168.55.21/sensors` and `http://192.168.55.21:81/stream`).
- **Note on recent changes**: The uncommitted concurrent Google Maps background-service changes were reverted back to `68773a7`. One minor stray leading space exists in AndroidManifest.xml.
- **Verified Status** (from FINAL_VERIFICATION_REPORT.md):      
  - **Unit Tests**: `23/23` passed (`0` failed, `0` skipped)
  - **Builds & Lint**: `:app:lintDebug`, `:app:assembleDebug` (`100.72 MB`), and R8-shrunk `:app:assembleRelease` (`23.70 MB`) all succeed
  - **Emulator Instrumentation (`Medium_Phone AVD - 16`)**: `2/2` passed (`RealYoloDetectionTest` at `92 ms` / `92 ms` / `197 ms` on LiteRT 4-thread CPU; `SmartVisionEndToEndTest`)
  - **Stability on Emulator**: `10/10` consecutive cold launches passed; foreground idle held steady through **300 s** (`121.5 → 123.8 MB` PSS, `221.4 → 223.6 MB` RSS, zero crashes)
  - **Not yet verified / Pending**: Live end-to-end physical smartphone + ESP32-S3 field soak, full 10–30 min background/Google Maps coexistence testing on physical hardware, and GitHub remote push (no Git remote configured yet).

---

### **2. Where the Core Modules & Core Compute Live**

**All core AI and sensor-fusion compute runs 100% locally on the Android smartphone** (zero cloud vision APIs). The XIAO ESP32-S3 Sense glasses act strictly as the wireless sensor/camera capture unit.

| Layer / Module            | Key File(s)                                                                    | Responsibility                                                                                                                            |
| ------------------------- | ------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------------------------------------------------------- |
| **Config & Thresholds**   | AppConfig.kt                                                                   | Default ESP32 IP/URLs, distance thresholds (`50 / 100 / 200 cm`), FOV calibration (`62°` cam vs `45°` ToF), cooldowns (`1.2 s` / `2.5 s`) |
| **Performance Scheduler** | PerformanceProfileManager.kt                                                   | Thermal API, RAM, CPU, and battery checks to select `320` / `416` / `640` input size and inference interval                               |
| **Hardware I/O**          | WifiSensorProvider.kt, WifiCameraManager.kt, PhoneCameraProvider.kt            | ESP32 `/sensors` JSON polling, `:81/stream` MJPEG frame parsing, and optional CameraX diagnostic mode                                     |
| **Signal Processing**     | TofProcessor.kt, ImuFilter.kt                                                  | VL53L5CX outlier filtering, Adaptive EMA, closing speed & TTC; 6-DoF Madgwick IMU quaternion filter                                       |
| **Local AI Compute**      | ObjectDetector.kt, ByteTracker.kt                                              | Google LiteRT **YOLO26n INT8** (`yolo26n_320_int8.tflite` / `416` / `640`, COCO 80 labels) + two-stage IoU object tracker                 |
| **Fusion & Risk Engine**  | SensorFusionEngine.kt, ObstacleAnalyzer.kt                                     | Single-thread AI worker (`SmartVision-AI`), spatial-temporal alignment, dynamic risk grading, spoken hazard generation                    |
| **Decision & Guidance**   | GuidanceEngine.kt, VoiceIntentParser.kt                                        | Central coordinator for walking assistance lifecycle, voice command routing, and foreground service control                               |
| **Audio Arbitration**     | AudioPriorityManager.kt, BluetoothAudioManager.kt, SpeechRecognitionManager.kt | P0–P4 priority queue, cooldowns, TTS dispatch, earbuds routing, and on-tap Android `SpeechRecognizer`                                     |
| **Navigation**            | GoogleMapsNavigationLauncher.kt, NavigationEngine.kt, LocationManager.kt       | Fused Location Provider + official Google Maps walking intent (`google.navigation:q=<dest>&mode=w`)                                       |
| **Hardware Lab**          | HardwareTestManager.kt, ComponentTesters.kt, DiagnosticReportExporter.kt       | Live sensor/camera/AI diagnostics and TXT/CSV/JSON report export                                                                          |
| **Bundled AI Assets**     | `app/src/main/assets/`                                                         | `yolo26n_320_int8.tflite` (3.10 MB), `yolo26n_416_int8.tflite` (3.14 MB), `yolo26n_640_int8.tflite` (3.25 MB), `coco_labels.txt` (621 B)  |

---

### **3. How the Sensor Fusion Model & Decision Engines Work**

```
text
```

ESP32 Camera (:81/stream) ──► YOLO26n INT8 (LiteRT) ──► ByteTrack (trackId + expansion rate)

ESP32 ToF (/sensors)      ──► TofProcessor (8x8 → L/C/R, outlier filter, Adaptive EMA, speed, TTC)

ESP32 IMU (/sensors)      ──► ImuFilter (Madgwick 6-DoF quaternion, roll/pitch/yaw rate)

                                        │

                                        ▼

                           ObstacleAnalyzer (Spatial-Temporal Fusion)

                                        │

                                        ▼

                          GuidanceEngine ──► AudioPriorityManager (P0–P4) ──► Bluetooth Earbuds TTS

1. **Sensor Preprocessing**
   - **ToF (`TofProcessor`)**: Splits the 8×8 grid into **LEFT (cols 0–2)**, **CENTRE (cols 3–4)**, and **RIGHT (cols 5–7)**. Filters invalid zones and isolated single-cell spikes, applies **Adaptive EMA smoothing** (`alpha` `0.28`–`0.85`), and calculates per-region **closing speed (m/s)** and **Time-To-Collision (TTC)**.
   - **IMU (`ImuFilter`)**: Runs a **6-DoF Madgwick quaternion filter** (`beta = 0.08`) to compute roll, pitch, relative yaw, and yaw rotation rate (`gyroZ`), with stationary gyro bias calibration.
   - **Camera + AI (`SensorFusionEngine` + `ByteTracker`)**: Runs inference on a single daemon thread (`SmartVision-AI`) with adaptive scheduling (speeds up by 30%, down to `80 ms` floor, when an obstacle is `< 1.2 m`). Feeds detections down to `0.22` confidence into `ByteTracker` for two-stage IoU matching so occluded objects retain IDs and expansion rates.
2. **Fusion & Association Rules (`ObstacleAnalyzer`)**
   - An object detection is paired with a ToF distance **only if all guards pass**:      
     - ToF frame is fresh (`<= 2.0 s` stale limit) and within `350 ms` of the camera frame timestamp.
     - No rapid head turn (`|gyroZ| <= 120 °/s`).
     - Bounding box is inside the calibrated ToF horizontal FOV (`45°` inside the camera's `62°`) or in `CENTRE`.
     - Bounding box area is `>= 2.5%` of the frame and only one object occupies that direction (prevents assigning a single ToF distance to multiple objects).
3. **Dynamic Risk Decision Engine (`ObstacleAnalyzer`)**
   - **ToF-First Safety Priority**: Evaluates `LEFT`, `CENTRE`, and `RIGHT` using effective distance `distMm - (closingSpeedMps * 350)` so approaching hazards escalate earlier.
   - **Thresholds** (defaults from `AppConfig.kt`, with `150 mm` hysteresis to prevent flicker):      
     - **`CRITICAL` (`P0`)**: `< 50 cm`, or dynamic escalation (`TTC <= 1.2 s` within `130 cm`, or closing speed `>= 1.6 m/s` within `100 cm`) → *"Stop. ..."*
     - **`WARNING` (`P1`)**: `< 100 cm`, or dynamic escalation (`TTC <= 2.2 s` within `200 cm`) → *"Caution. ..."*
     - **`AWARENESS` (`P4`)**: `< 200 cm` → object/obstacle location notice
   - **Fallback Modes**:      
     - If **camera/AI misses an obstacle** → ToF still fires urgent distance warnings.
     - If **ToF drops out** → falls back to **camera-only** alerts (object + direction, using box expansion rate to flag fast approaches, with no distance number announced).
4. **Audio Arbitration Engine (`AudioPriorityManager`)**
   - Priority queue: `P0_CRITICAL` > `P1_OBSTACLE_WARNING` > `P2_NAVIGATION` > `P3_VOICE_RESPONSE` > `P4_STATUS`.
   - Urgent `P0`/`P1` warnings interrupt lower-priority speech immediately; per-key cooldowns (`1.2 s` critical, `2.5 s` default) suppress spam; expired alerts are dropped.

---

### **4. All Currently Implemented Functionalities**

- **4-Tab Minimal Material 3 UI**: **Home**, **Devices**, **Navigate**, **Test** (Hardware Test), plus **About SmartVision** in the top toolbar.
- **Manual Wi-Fi Glasses Integration**: Configurable IP (default `192.168.55.21`), Save IP, Probe Glasses, Connect/Disconnect, live `/sensors` JSON validation (rejects non-64-zone, non-finite, all-zero, and stagnant `>= 25` unchanged payloads), and `:81/stream` MJPEG streaming.
- **Local On-Device AI & Sensor Fusion**: YOLO26n INT8 (`320` default CPU baseline, adaptive `416`/`640`), ByteTrack tracking, VL53L5CX 8×8 ToF processing, Madgwick IMU orientation, dynamic TTC risk engine, and rapid-head-turn suppression.
- **Voice & Audio**: Tap-to-speak Android `SpeechRecognizer` with **12 deterministic voice commands**, Bluetooth earbuds status/routing, Android TTS, and P0–P4 priority interruption.
- **Navigation**: Fused Location Provider + official Google Maps walking navigation intents (`google.navigation:q=...&mode=w`, zero paid APIs).
- **Hardware Testing Lab**: Live camera preview + FPS, one-tap YOLO detection test, VL53L5CX 8×8 interactive heatmap + nearest obstacle, live IMU X/Y/Z + Roll/Pitch, Audio/Mic/GPS checks, `Run All Tests`, and TXT/CSV/JSON export.
- **Stability & Memory Safeguards**: Deferred startup (zero heavy models/polling at launch), single AI worker thread, `WeakReference<LifecycleOwner>` in `PhoneCameraProvider`, and LiteRT release on `stop()` and `onTrimMemory()`.
