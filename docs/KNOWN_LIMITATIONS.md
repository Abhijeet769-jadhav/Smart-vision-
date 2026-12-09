# Known Limitations & Pending Dependencies

## 1. Physical Hardware Dependencies (Awaiting Hardware Teammate)
- **XIAO ESP32-S3 Sense Firmware**: Physical BLE GATT server, binary packet serialization, Wi-Fi HTTP MJPEG server (`http://192.168.4.1/stream`), and diagnostic command handler (`PING`, `GET_STATUS`, etc.) must be flashed onto the ESP32-S3 by the hardware team.
- **BLE UUID Confirmation**: UUIDs in `BleProtocolConfig` are development defaults (`6e400001-...`). Both teams must finalize before physical integration.
- **Sensor Alignment & Calibration**: Camera-to-VL53L5CX extrinsics and physical mounting orientation (left/centre/right zone mapping) require calibration on the assembled glasses frame.
- **Battery Telemetry**: Only displayed if the hardware circuit and firmware implement voltage/SoC sensing; otherwise displays `"Battery telemetry unavailable."`.

## 2. Local AI Model Asset
- `app/src/main/assets/models/yolov8n.tflite` must be exported using `scripts/export_yolo_model.py` on a workstation with Python + `ultralytics` + `tensorflow` (or placed in assets before release). Without the real `.tflite` file, the app reports `Model Missing` honestly and does not fake AI detections.
- Standard COCO YOLOv8n cannot reliably detect staircases, potholes, transparent glass doors, or drop-offs.

## 3. Navigation & Geocoding Configuration
- Live pedestrian routing via OpenRouteService requires an API key in `local.properties` (`ORS_API_KEY=...`). Without a key or internet, the app uses an explicitly labeled **Demonstration Navigation Provider** and never presents demo routes as real GPS navigation.
- Public Nominatim/OSM tile servers have strict usage policies; production deployments require compliant commercial/self-hosted tiles and geocoding.
- Storing API keys in `BuildConfig` inside a distributed APK is inherently extractable via reverse engineering; acceptable only for restricted prototype testing.

## 4. Audio & Hardware Constraints
- Bluetooth earbuds A2DP vs. HFP/SCO microphone routing varies across Android OEMs and headsets; not all paired Bluetooth audio devices expose a usable microphone.
- LSM6DS0 lacks a magnetometer, so yaw heading drifts over time; only roll, pitch, and short-term relative yaw deltas are estimated.
- SmartVision V1.0 is an experimental prototype and must always supplement—never replace—a white cane, guide dog, and trained mobility skills.
