# Hardware Testing Lab Guide

Access Path: **Settings -> Developer Mode -> Hardware Testing Lab**

## Purpose
Provides an in-app Arduino IDE-style diagnostics suite reusing the same BLE, Wi-Fi camera, sensor, and audio repositories used by Walking Assistance—while blocking disruptive commands whenever an active Walking Assistance session is running.

## Modules
1. **ESP32 Board & BLE Tester**: Device scan, RSSI, negotiated MTU, packet rate, sequence-gap packet loss estimation, service/characteristic inspection, `PING` RTT, uptime, and firmware version.
2. **Camera & Wi-Fi Tester**: Start/stop stream, user-initiated test snapshot capture, resolution, FPS, throughput, dropped frames, reconnection test, and internet coexistence check.
3. **VL53L5CX ToF Tester**: Interactive 8×8 distance heatmap with numeric mm/cm labels, validity flags, min/max/mean, left/centre/right regions, update rate, and guided known-distance verification.
4. **LSM6DS0 IMU Tester**: Live accel/gyro XYZ, complementary-filtered roll/pitch, zero-reference calibration, and guided stationary/rotation check.
5. **Wireless Serial Monitor**: Timestamped INFO/DATA/WARN/ERROR/RAW logs, pause/resume, auto-scroll, search, severity filter, clear, export, and allowlisted diagnostic command bar (`PING`, `GET_STATUS`, `GET_VERSION`, `GET_SENSOR_STATUS`, `TEST_CAMERA`, `TEST_TOF`, `TEST_IMU`, `START_SENSOR_STREAM`, `STOP_SENSOR_STREAM`, `START_CAMERA`, `STOP_CAMERA`, `GET_BATTERY`).
6. **Serial Plotter**: Multi-signal real-time chart (Accel X/Y/Z, Gyro X/Y/Z, Roll, Pitch, Min/Left/Centre/Right ToF distance, Packet Rate) with bounded ring buffer, pause/resume, time window, auto-scaling, and CSV export.
7. **Audio & Power Monitor**: Earbuds detection, TTS test, mic/STT test, and battery telemetry (displays `"Battery telemetry unavailable."` when hardware/firmware does not provide it).
8. **Run All Tests & Export**: Sequential self-test (`PASS`, `FAIL`, `NOT CONNECTED`, `NOT SUPPORTED`, `NOT TESTED`, with explicit `SIMULATED` badges when running on mock providers) and report export in **TXT**, **CSV**, and **JSON** (omitting GPS location, camera images, and mic audio by default).
