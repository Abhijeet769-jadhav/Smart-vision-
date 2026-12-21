# Glasses and wire contract

> **PERMANENT FIXED-FIRMWARE CONSTRAINT:** The existing `Integration_code.ino` firmware on the XIAO ESP32-S3 Sense is permanently fixed and **cannot be modified or reflashed**. Do not modify any `.ino` files or flash the ESP32. All improvements must be implemented exclusively inside the SmartVision Android application.

Reported mounted XIAO ESP32-S3 Sense with camera (notes conflict between OV2640 and OV3660 — verify optically on the physical board without reflashing), VL53L5CX 8×8 ToF, and six-axis IMU (LSM6DSO / SparkFun Qwiic 6Dof - LSM6DS0). Latest user report specifies one rechargeable 500 mAh supply, superseding earlier battery plans. Phone described as vivo 40, exact variant, OS, RAM and hotspot host pending.

## Primary (Fixed Legacy) Hardware Contract — Wi-Fi Only

| Channel | Reported default | Payload |
|---|---|---|
| Sensors | `GET http://<host>/sensors` (port 80) | `distance[64]` in mm, `ax`, `ay`, `az`, `gx`, `gy`, `gz` |
| Camera | `http://<host>:81/stream` (port 81) | multipart MJPEG |

- Confirm actual assigned hotspot IP each run (observed live at `192.168.4.21` on `2026-12-19`; earlier default `192.168.55.21`).
- Bluetooth serves earbuds only. No BLE sensor fallback.
- The fixed firmware does **not** emit `sv_version: 2`, `boot_id`, `tof_sequence`, `tof_age_ms`, `imu_sequence`, `imu_age_ms`, `target_status[64]`, or battery telemetry.
- **Android-side responsibility:** Basic walking assistance must work without `sv_version: 2`. The Android app tracks monotonic receive timestamps (`elapsedRealtime`), HTTP latency, and response sequence counters labeled `ANDROID_RECEIVE_ONLY`, and never fabricates hardware timestamps or ST `target_status` codes. Identical stationary JSON responses must never be classified as frozen solely because the payloads repeat.
- Optional camera-to-ToF spatial offsets, axis remapping, gravity unit verification, and measured target residuals are handled via the Android-side Calibration Assistant inside the `Test` tab.
