# SmartVision Testing Strategy & Verification Matrix

## 1. Unit Tests (`app/src/test/`)
- **BLE Protocol & Packet Decoder**: Valid ToF/IMU/Status decoding, CRC-8 mismatch rejection, multi-chunk fragmentation & reassembly, incomplete-frame timeout handling, sequence-gap packet loss.
- **VL53L5CX Processor**: 8×8 zone mapping (left/centre/right), invalid zone filtering (`0xFFFF`/status), outlier suppression, EMA smoothing, freshness timeout.
- **LSM6DS0 Filter**: Complementary filter roll/pitch convergence, gyro bias zero-reference calibration, stationary/rotation checks.
- **AI Postprocessing & Direction**: YOLOv8n tensor decoding, confidence thresholding, IoU NMS, `LEFT`/`CENTRE`/`RIGHT` region classification.
- **Sensor Fusion & Audio Priority**: Camera-ToF association, uncertainty fallback (generic proximity vs semantic distance), hysteresis & cooldowns, P0–P4 interruption and navigation resumption, never asserting safe path.
- **Voice Intent Parser**: Deterministic intent extraction for all required commands, confirmation (`Yes`/`No`), destination extraction, unknown fallback.
- **Navigation Engine**: Route progress tracking, step advancement, off-route detection, arrival detection.
- **Hardware Lab & Export**: Allowlisted command validation, timeout handling, self-test status classification, TXT/CSV/JSON report formatting without PII.

## 2. UI & Compose Semantics Tests (`app/src/test/` with Robolectric & `app/src/androidTest/`)
- Home dashboard rendering, connection state labels, TalkBack content descriptions, touch target sizes, Developer Mode gating to Hardware Testing Lab, Settings toggles.

## 3. Physical Hardware & Field Tests (Pending Physical Hardware)
- XIAO ESP32-S3 Sense BLE GATT connection, Wi-Fi MJPEG stream, VL53L5CX known-distance accuracy, LSM6DS0 orientation, earbuds SCO microphone, real-world GPS walking route, thermal/battery profiling.
- Must be conducted in controlled environments with sighted supervision.
