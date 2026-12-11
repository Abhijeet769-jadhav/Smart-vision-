# SmartVision — Application Modification & Production Cleanup Report

**Date:** 2026-12-11  
**Project Directory:** `SmartVision` (`com.smartvision.app`)  
**Baseline Git Commit:** `b43e440`  
**Build Version:** `versionName = "1.0.0-prototype"`, `versionCode = 1`, `minSdk = 29`, `compileSdk = 35`, `targetSdk = 35`

---

## 1. Executive Summary

The existing SmartVision Android application was modified to remove all production simulation modes, mock providers, dummy sensor/route generators, and automatic BLE connection/reconnection logic, while preserving the Material 3 theme, Compose screens, local Google LiteRT YOLOv8n pipeline, native Android audio/TTS/STT subsystems, GPS navigation stack, and Hardware Testing Lab architecture.

All changes were verified via compilation (`:app:assembleDebug`, `:app:assembleDebugAndroidTest`), all 26 unit tests across 7 Robolectric/JUnit suites, and all 3 Android instrumentation tests executed on the `Medium_Phone` Android emulator (`AVD - 16`). Physical XIAO ESP32-S3 Sense hardware (`VL53L5CX`, `LSM6DS0`, `OV3660`), Bluetooth earbuds, and real-world outdoor GPS/OpenRouteService walking sessions remain awaiting physical hardware/device testing.

---

## 2. Files Added, Modified, and Removed

### Files Removed (Deleted)
1. `app/src/main/java/com/smartvision/app/simulation/MockSensorProvider.kt`
2. `app/src/main/java/com/smartvision/app/simulation/MockCameraProvider.kt`
3. `app/src/main/java/com/smartvision/app/simulation/MockNavigationProvider.kt`

### Files Added
1. `app/src/main/java/com/smartvision/app/presentation/settings/AboutScreen.kt` (`AboutSmartVisionScreen`)
2. `docs/APPLICATION_MODIFICATION_REPORT.md` (this report)

### Files Modified
**Core & Data Persistence:**
- `app/src/main/AndroidManifest.xml` (added `android.permission.VIBRATE`)
- `app/src/main/java/com/smartvision/app/MainActivity.kt` (lifecycle binding for `PhoneCameraProvider`)
- `app/src/main/java/com/smartvision/app/core/config/AppConfig.kt` (`OperatingHardwareMode`, `WarningVerbosity`, removed simulation modes/flags, updated default ESP32 URLs)
- `app/src/main/java/com/smartvision/app/data/database/SmartVisionDatabase.kt` (Room schema v2 without `isSimulated` column)
- `app/src/main/java/com/smartvision/app/data/repositories/SettingsRepositoryImpl.kt` (DataStore persistence for pitch, verbosity, haptics; removed simulated provider defaults)
- `app/src/main/java/com/smartvision/app/domain/models/ConnectionState.kt` (removed `ConnectionState.SIMULATED` and `DataProvenance.SIMULATED`)
- `app/src/main/java/com/smartvision/app/domain/models/HardwareLabModels.kt` (removed `isSimulated` flags; updated `ComponentTestStatus` labels)
- `app/src/main/java/com/smartvision/app/domain/models/NavigationModels.kt` (removed `isSimulatedDemo` flag)
- `app/src/main/java/com/smartvision/app/domain/models/SensorModels.kt` (cleaned provenance defaults)
- `app/src/main/java/com/smartvision/app/domain/repositories/Providers.kt` (removed mock helpers, manual `connect(deviceAddress)` contract)

**Hardware Connectivity:**
- `app/src/main/java/com/smartvision/app/connectivity/BleManager.kt`
- `app/src/main/java/com/smartvision/app/connectivity/WifiCameraManager.kt`
- `app/src/main/java/com/smartvision/app/connectivity/WifiSensorProvider.kt`
- `app/src/main/java/com/smartvision/app/connectivity/HardwareConnectionManager.kt`

**AI, Audio, Guidance & Navigation:**
- `app/src/main/java/com/smartvision/app/ai/ObstacleAnalyzer.kt`
- `app/src/main/java/com/smartvision/app/ai/SensorFusionEngine.kt`
- `app/src/main/java/com/smartvision/app/audio/TextToSpeechManager.kt`
- `app/src/main/java/com/smartvision/app/guidance/GuidanceEngine.kt`
- `app/src/main/java/com/smartvision/app/navigation/LocationManager.kt`
- `app/src/main/java/com/smartvision/app/navigation/NavigationEngine.kt`
- `app/src/main/java/com/smartvision/app/navigation/OpenRouteServiceClient.kt`

**Hardware Testing Lab:**
- `app/src/main/java/com/smartvision/app/hardwarelab/ComponentTesters.kt`
- `app/src/main/java/com/smartvision/app/hardwarelab/DiagnosticCommandManager.kt`
- `app/src/main/java/com/smartvision/app/hardwarelab/DiagnosticReportExporter.kt`
- `app/src/main/java/com/smartvision/app/hardwarelab/HardwareTestManager.kt`
- `app/src/main/java/com/smartvision/app/hardwarelab/SelfTestRunner.kt`
- `app/src/main/java/com/smartvision/app/hardwarelab/SerialMonitorManager.kt`

**Presentation & Tests:**
- `app/src/main/java/com/smartvision/app/presentation/SmartVisionApp.kt`
- `app/src/main/java/com/smartvision/app/presentation/SmartVisionViewModel.kt`
- `app/src/main/java/com/smartvision/app/presentation/assistance/WalkingAssistanceScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/camera/LiveCameraAiScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/components/SmartVisionComponents.kt`
- `app/src/main/java/com/smartvision/app/presentation/devices/DevicesScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/diagnostics/DiagnosticsScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/hardwarelab/HardwareLabScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/home/HomeScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/navigation/NavigationScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/sensors/SensorMonitorScreen.kt`
- `app/src/main/java/com/smartvision/app/presentation/settings/SettingsScreen.kt`
- `app/src/test/java/com/smartvision/app/ai/AiAndFusionTest.kt`
- `app/src/test/java/com/smartvision/app/connectivity/TofAndImuTest.kt`
- `app/src/test/java/com/smartvision/app/navigation/NavigationAndHardwareLabTest.kt`
- `app/src/test/java/com/smartvision/app/presentation/UiAccessibilityTest.kt`
- `app/src/androidTest/java/com/smartvision/app/SmartVisionEndToEndTest.kt`

---

## 3. Dummy, Simulation & Automatic Connection Removal

### Dummy & Simulation Functionality Removed
- Deleted `MockSensorProvider`, `MockCameraProvider`, and `MockNavigationProvider` completely from production source sets.
- Removed `OperatingHardwareMode.FULL_SIMULATION` and `OperatingHardwareMode.NAVIGATION_TEST`; remaining modes in `AppConfig.kt` are strictly `REAL_HARDWARE_WIFI`, `REAL_HARDWARE`, and `PHONE_CAMERA_ONLY`.
- Removed `ConnectionState.SIMULATED`, `DataProvenance.SIMULATED`, `isSimulated`, `isSimulatedDemo`, and `SimulationBanner`.
- Removed `LocationManager.setSimulatedTestLocation()` and demo/sample route fallback behavior.
- Removed all simulated/mock serial monitor log emitters, generated plotter waves, auto-pass component tests, and simulated telemetry tags.
- Replaced production `UnavailableSensorProvider` in `HardwareConnectionManager` for `PHONE_CAMERA_ONLY` mode so unavailable ToF/IMU metrics always report `"Not connected"` / `"Sensor unavailable"` rather than dummy readings.
- Scanned the entire `app/src/main` Kotlin tree for `\bSIMULATED\b`, `Mock*`, `isSimulated`, `isDemo`, `scheduleReconnect`, and `autoReconnect` with zero functional matches remaining.

### Automatic Connection Removal & Manual BLE/Wi-Fi Workflow
- Removed `scheduleReconnect()` and any automatic device selection or fallback in `BleManager.connect()`.
- `BleManager.connect(deviceAddress)` now requires an explicit non-blank selected device MAC address; `null` or blank input is rejected with a warning log (`"Select a discovered BLE device before connecting."`).
- GATT disconnection logs connection loss (`"BLE connection lost (status=...). Use Reconnect Manually."`) without background auto-reconnect loops; `reconnect()` executes only on explicit user action (`Reconnect Manually` button) for the last user-selected device address.
- `GuidanceEngine.startWalkingAssistance()` does not auto-connect BLE glasses when disconnected; instead it notifies `"SmartVision glasses are not connected. Connect your device to start environmental assistance."` (unless running in `PHONE_CAMERA_ONLY` testing mode).
- `DevicesScreen.kt` exposes explicit controls: **Scan for Devices**, **Stop Scanning**, **Connect**, **Disconnect**, and **Reconnect Manually**, plus a clickable list showing only real discovered BLE/Wi-Fi hardware devices.

---

## 4. Actual Hardware Integration Implemented

- **XIAO ESP32-S3 Sense Wi-Fi Integration (`WifiSensorProvider`, `WifiCameraManager`):**
  - Connects to user-configurable ESP32 IP/URL (`http://<host>:81/stream` for MJPEG frames, `http://<host>/capture` single-frame fallback, and `http://<host>:82/api/sensors` polling for ToF + IMU JSON).
  - Decodes both the firmware's current JSON contract (`cameraReady`, `imuReady`, `tofReady`, `accelerometer`, `gyroscope`, `distanceZones`) and structured `tof`/`imu` objects, converting `g` to `m/s^2` where needed and supporting genuine `zeroImuReference()` and stationary `calibrateGyroBias()` operations.
  - Battery telemetry displays `"Battery telemetry unsupported by firmware."` unless real firmware values arrive.
- **BLE GATT Integration (`BleManager`, `SensorPacketDecoder`, `BleProtocolConfig`):**
  - Implements real `BluetoothLeScanner` scanning, device selection, `connectGatt(..., false, ..., TRANSPORT_LE)`, MTU negotiation, service/characteristic discovery, CCCD notification subscription, RSSI polling, binary/chunked VL53L5CX + LSM6DS0 packet decoding, stale stream watchdog, and `DiagnosticCommand` round-trip latency measurement.
- **Local AI & Sensor Fusion (`ObjectDetector`, `ModelManager`, `ObstacleAnalyzer`, `SensorFusionEngine`):**
  - Uses bundled on-device Google LiteRT `app/src/main/assets/models/yolov8n.tflite` (0 external cloud AI APIs).
  - Performs genuine `TofProcessor` 8x8 filtering, outlier rejection, Left/Centre/Right classification, complementary IMU tilt/yaw-rate gating (`ImuFilter`), and distance-to-object association without claiming path safety when unobstructed.
- **GPS Navigation (`NavigationEngine`, `OpenRouteServiceClient`, `LocationManager`, `NavigationScreen`):**
  - Uses Android `LocationManager` GPS/network providers and `OpenRouteServiceClient` (`/geocode/search` and `v2/directions/foot-walking/geojson`) configured via `ORS_API_KEY` in `local.properties` (`local.properties.example` included).
  - Displays explicit error states when `ORS_API_KEY` is missing, internet is unavailable, or GPS fix is pending—never generating fake routes.
  - Renders active route polylines using MapLibre `GeoJsonSource` / `LineLayer` when `MAPLIBRE_STYLE_URL` is configured.
- **Hardware Testing Lab (`HardwareLabScreen`, `HardwareTestManager`, `ComponentTesters`, `SerialPlotterManager`, `SerialMonitorManager`, `DiagnosticReportExporter`):**
  - Retains live 8x8 VL53L5CX heatmap with `mm` / `m` unit toggle and tap-to-inspect individual zones, bounded real-time `SerialPlotterCanvas` with CSV export (`exportPlotCsv()`), Wireless Serial Monitor with severity filtering, search, allowlisted commands, log export (`exportSerialLogsTxt()`), sequential `Run All Tests` using real statuses (`Not tested`, `Testing`, `Passed`, `Failed`, `Hardware not connected`, `Unsupported by firmware`), and TXT/CSV/JSON report export.

---

## 5. Accessibility, Display, Settings & About SmartVision Improvements

### Accessibility & Display (`Theme.kt`, `SettingsScreen.kt`, `SmartVisionComponents.kt`, `GuidanceEngine.kt`, `ObstacleAnalyzer.kt`)
- Material 3 light/dark/system themes plus dedicated High-Contrast Light and High-Contrast Dark color schemes (`Theme.kt`), 1.2x Large Text typography scaling (`largeTypographyMode`), system font scale compatibility, Reduced Motion toggle, and >=48 dp touch targets across primary/settings controls.
- Non-color-only connection status indicators combining icon + text + TalkBack `contentDescription` (`ConnectionStatusBadge`).
- Functional persisted DataStore accessibility settings:
  - Adjustable TTS speech rate (`0.6x`–`1.6x`) -> applied in `TextToSpeechManager.setSpeechRate()`.
  - Adjustable TTS speech pitch (`0.7x`–`1.5x`) -> applied in `TextToSpeechManager.setSpeechPitch()`.
  - Warning verbosity (`Concise` vs `Detailed`) -> applied in `ObstacleAnalyzer`.
  - Haptic hazard feedback toggle (`VIBRATE` permission + `Vibrator` patterns) -> triggered on hazards in `GuidanceEngine`.

### Settings Organization (`SettingsScreen.kt`)
Reorganized cleanly into 8 sections with zero simulation/auto-connect clutter:
1. Accessibility & Display
2. Voice & Audio
3. Assistance Preferences
4. Device Settings
5. Navigation Settings
6. Privacy & Permissions
7. Hardware Testing Lab (guarded by Developer Mode toggle)
8. About SmartVision

### About SmartVision (`AboutScreen.kt` & `SmartVisionRoute.ABOUT`)
Added `AboutSmartVisionScreen` accessible from Settings, accurately documenting tagline, Aim, Mission, Vision, Key Features (explicitly distinguishing on-device verified features from awaiting-hardware items), How SmartVision Works, Technologies Used, Hardware Components (`XIAO ESP32-S3 Sense`, integrated camera, `VL53L5CX`, `LSM6DS0`, two 480 mAh 3.7 V LiPo batteries, USB-C charging, ON/OFF switch, smartphone, Bluetooth earbuds), Privacy (on-device LiteRT vs online GPS routing/speech disclosure), Safety Notice, and dynamic `BuildConfig.VERSION_NAME` / `BuildConfig.VERSION_CODE` with no invented developer/company details.

---

## 6. Tests Performed & Actual Results

### Unit & Robolectric Tests (`./gradlew.bat :app:testDebugUnitTest --no-daemon --offline`)
Executed after final edits (`com.smartvision.app` debug variant):
- `AiAndFusionTest`: **4 tests, 0 failures, 0 errors, 0 skipped**
- `AudioPriorityTest`: **1 test, 0 failures, 0 errors, 0 skipped**
- `SensorPacketDecoderTest`: **7 tests, 0 failures, 0 errors, 0 skipped**
- `TofAndImuTest`: **4 tests, 0 failures, 0 errors, 0 skipped**
- `WifiSensorProviderTest`: **3 tests, 0 failures, 0 errors, 0 skipped** (includes parsing of team's ESP32 `:82/api/sensors` JSON format)
- `NavigationAndHardwareLabTest`: **6 tests, 0 failures, 0 errors, 0 skipped** (includes verification that `BleManager.connect(null)`/`connect("   ")`/`reconnect()` never enter an operational/connecting state and `OpenRouteServiceClient` rejects blank `ORS_API_KEY`)
- `UiAccessibilityTest`: **1 test, 0 failures, 0 errors, 0 skipped** (verifies Compose High-Contrast / Large Text components and TalkBack semantics)
- **Unit Total: 26 tests passed, 0 failed, 0 skipped.**

### Android Instrumentation Tests (`./gradlew.bat :app:connectedDebugAndroidTest --no-daemon --offline`)
Executed on **`Medium_Phone(AVD) - 16`** headless Android emulator after final edits:
- `RealYoloDetectionTest.detectsRealObjectsInControlledPhotographsUsingBundledYolov8nLiteRt`: **PASSED** (initializes bundled `yolov8n.tflite` via LiteRT and detects `bus` + `person` in test assets)
- `SmartVisionEndToEndTest.onboardingToHomeSettingsAndAboutFlow`: **PASSED** (verifies onboarding, disconnected glasses notice on Home dashboard, Settings -> Accessibility & Display, and About SmartVision tagline)
- `SmartVisionEndToEndTest.devicesAndCameraShowRealDisconnectedStatesWithoutFakeData`: **PASSED** (verifies Devices screen displays `Scan for Devices` without fake devices)
- **Instrumentation Total: 3 tests passed, 0 failed, 0 skipped.**

---

## 7. APK Build Verification

- **Build Commands:** `./gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:connectedDebugAndroidTest --no-daemon --offline` (using `JAVA_HOME = C:\Program Files\Java\jdk-23`)
- **Result:** `BUILD SUCCESSFUL`
- **Output APK:** `app/build/outputs/apk/debug/app-debug.apk`
- **Verified APK Size:** `139,138,904` bytes

---

## 8. Remaining Firmware Dependencies & Physical Testing Requirements

1. **Physical ESP32-S3 Sensor Wiring Fix (Hardware Side):**
   Latest serial monitor logs provided by the hardware team (`10.251.147.21`) reported `"LSM6DSO not detected"` and `"VL53L5CX not detected"` (I2C SDA GPIO 5 / SCL GPIO 2) and intermittent `"Camera initialization failed: 0x106"`. Live sensor fusion requires physical ESP32-S3 Sense hardware with working I2C pull-ups/wiring and OV3660 initialization.
2. **BLE GATT Service Firmware vs Wi-Fi HTTP Mode:**
   The team's current ESP32 sketch exposes HTTP `:81/stream` and `:82/api/sensors` (supported out of the box in `REAL_HARDWARE_WIFI` mode). Using `REAL_HARDWARE` (BLE GATT) mode requires flashing corresponding BLE GATT service/characteristic firmware (`BleProtocolConfig` UUIDs must match firmware) and implementing `POST :82/command` if remote diagnostic commands (`TEST_TOF`, `GET_BATTERY`, etc.) are desired over Wi-Fi.
3. **Battery Telemetry:**
   The current ESP32 sketch does not transmit battery voltage or percentage; battery readouts therefore intentionally display unavailable/unsupported until firmware/ADC support is added.
4. **Routing & Map Credentials (`local.properties`):**
   Real outdoor geocoding, OpenRouteService pedestrian routing, and MapLibre map styling require setting `ORS_API_KEY` and `MAPLIBRE_STYLE_URL` in `local.properties`.
5. **Physical Smartphone + Earbuds Field Verification:**
   Bluetooth A2DP/SCO earbud routing, Android on-device `SpeechRecognizer`, real outdoor GPS accuracy, and physical ESP32 Wi-Fi/CameraX walking assistance must be field-tested on a physical Android phone with Bluetooth earbuds before field deployment.

---

## 9. Feature Classification Matrix

| Feature Area | Classification | Notes & Evidence |
|---|---|---|
| Simulation, Dummy Data & Auto-BLE Removal | **Implemented and verified** | Production `simulation/` deleted; zero mock/auto-reconnect paths in `app/src/main`; verified by code scan, unit tests, and emulator launch |
| Local AI (`yolov8n.tflite` via LiteRT) | **Implemented and verified** | Bundled `yolov8n.tflite` verified on emulator via `RealYoloDetectionTest` (0 external cloud AI calls) |
| Manual BLE Scan & Connection Guardrails | **Implemented but awaiting hardware verification** | Enforces manual address selection (verified in `NavigationAndHardwareLabTest`); live GATT connection awaits physical ESP32 BLE firmware |
| Wi-Fi ESP32 Camera (`:81/stream`) & Sensor API (`:82/api/sensors`) | **Implemented but awaiting hardware verification** | `WifiSensorProvider` JSON parsing verified by `WifiSensorProviderTest`; end-to-end Wi-Fi testing awaits physical ESP32-S3 hardware |
| VL53L5CX 8x8 Heatmap & LSM6DS0 IMU Fusion | **Implemented but awaiting hardware verification** | Processing, outlier filtering, complementary filter, and sensor-fusion gating unit-tested (`TofAndImuTest`, `AiAndFusionTest`); physical sensor alignment unverified until I2C hardware responds |
| Accessibility, Display Themes & Settings | **Implemented and verified** | High contrast, large text, pitch/rate/verbosity/haptics persisted in DataStore and verified via Compose UI tests |
| About SmartVision Screen | **Implemented and verified** | Dedicated Compose screen wired from Settings and verified on emulator (`SmartVisionEndToEndTest`) |
| GPS Pedestrian Navigation & MapLibre | **Partially implemented** | `LocationManager` + `OpenRouteServiceClient` + `MapView` polyline implemented and fail safely without keys/offline; live route tests require `ORS_API_KEY`, `MAPLIBRE_STYLE_URL`, and outdoor GPS fix |
| Bluetooth Earbuds Audio, TTS Priority & Voice Intents | **Implemented but awaiting hardware verification** | Deterministic intent parsing and P0–P4 scheduler verified by unit tests (`NavigationAndHardwareLabTest`, `AudioPriorityTest`); physical BT headset SCO/A2DP + live STT require physical phone + earbuds |
| Hardware Testing Lab (Monitor, Plotter, Self-Test, Export) | **Implemented but awaiting hardware verification** | Export formatting (`TXT`/`CSV`/`JSON`), allowlisted commands, and no-fake-data behavior verified in unit tests; live hardware diagnostics require connected ESP32 |
| Battery Telemetry Reporting | **Blocked by firmware or hardware** | Current ESP32-S3 firmware/circuit does not measure or expose battery voltage/percentage; app truthfully reports unavailable |
