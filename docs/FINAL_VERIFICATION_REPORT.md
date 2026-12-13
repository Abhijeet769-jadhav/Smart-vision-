# SmartVision Final Verification & Stability Report

## 1. Root Cause Fixed (Startup Process Termination ~14–20s)
- Previously bundled `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` (42 MB) + ~49 MB of Silero VAD, Zipformer KWS, and Moonshine ASR models initialized eagerly at launch alongside continuous background thermal polling (`PerformanceProfileManager`) and strong `LifecycleOwner` references (`PhoneCameraProvider`), pushing RSS to ~361 MB and triggering Android `lowmemorykiller` process death.
- **Resolution implemented and verified**:
  - Removed Sherpa ONNX AAR/assets/engine, Room `SmartVisionDatabase`, `NavigationForegroundService`, `ConversationContextManager`, `ValidatedActionRegistry`, `SerialMonitorManager`, `SerialPlotterManager`, `DiagnosticCommandManager`, and 7 complex legacy UI screens.
  - Deferred all heavy initialization (LiteRT interpreter, ESP32 polling/streaming, CameraX, GPS, SpeechRecognizer) strictly to explicit user actions (`Start Assistance`, `Navigate`, `Test`).
  - Fixed `PhoneCameraProvider` Activity leak (`WeakReference<LifecycleOwner>`), removed `PerformanceProfileManager` infinite `while(true)` polling loop, enforced single worker thread + interpreter release on `stop()` and `onTrimMemory()`.

## 2. Firmware Alignment (`192.168.55.21`)
- Aligned `AppSettings`, `WifiSensorProvider`, and `WifiCameraManager` to the ESP32 firmware:
  - Telemetry: `http://192.168.55.21/sensors` (port 80 `/sensors`), primary JSON `{distance: [64], ax, ay, az, gx, gy, gz}`
  - Camera MJPEG: `http://192.168.55.21:81/stream` (single-frame capture reads directly from `/stream`, no `/capture` assumption)
  - Rejects all-zero sensors, non-64-zone arrays, non-finite values, and stagnant unchanged telemetry (`STAGNANT_LIMIT = 25`).

## 3. Clean 4-Tab Material 3 UI & Scope
- `Home`: Connection & earbuds badges, Start/Stop Assistance, Navigate, Voice Command, Connect Glasses prompt when disconnected.
- `Devices`: Configurable IP (`192.168.55.21`), Connect/Disconnect/Probe/Save IP, Bluetooth earbuds status + `Open Android Bluetooth Settings`, Camera/ToF/IMU availability.
- `Navigate`: Destination text/voice input, `Start Walking Navigation`, `Open Google Maps`, GPS/assistance status.
- `Test`: ESP32 connection probe, live camera preview + object detection test, VL53L5CX nearest distance + 8×8 heatmap, IMU X/Y/Z + orientation, Audio/Mic/GPS tests, `Run All Tests`, TXT/JSON export.
- `About SmartVision`: Accessible via TopAppBar Info button.

## 4. Measured Verification Summary
| Check | Scope / Environment | Result |
|---|---|---|
| `:app:testDebugUnitTest` | JVM + Robolectric | **23/23 PASSED** (0 failed, 0 skipped) |
| `:app:lintDebug` & `:app:assembleRelease` | R8 + resource shrink | **BUILD SUCCESSFUL** (`24,850,106` B / `23.70 MB`) |
| `:app:assembleDebug` | Debug universal APK | **BUILD SUCCESSFUL** (`105,612,957` B / `100.72 MB`) |
| `:app:connectedDebugAndroidTest` | `Medium_Phone(AVD) - 16` | **2/2 PASSED** (`RealYoloDetectionTest` 92/92/197ms, `SmartVisionEndToEndTest`) |
| Cold-Launch Stress (`app-debug.apk`) | `Medium_Phone(AVD) - 16` | **10/10 PASSED** (zero crashes) |
| Foreground Idle Memory Sample | `Medium_Phone(AVD) - 16` | **300s observed** before session cancel (`121.5 -> 123.8 MB` PSS; `221.4 -> 223.6 MB` RSS; zero death) |
| Physical Phone / Live ESP32-S3 / Earbuds | Physical hardware (ADB offline) | **NOT TESTED / PENDING PHYSICAL HARDWARE** |
