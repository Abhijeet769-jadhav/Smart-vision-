# Known Limitations & Pending Physical Hardware Verification

## 1. Physical Hardware & Smartphone Testing Pending (No Physical Device Connected via ADB)
- Live end-to-end Wi-Fi testing against physical **XIAO ESP32-S3 Sense** hardware (`http://192.168.55.21/`, `:81/stream`, `/sensors`), real OV3660 JPEG streaming, real **VL53L5CX** 64-zone distance measurements, and real **LSM6DSO** IMU orientation remain **Pending physical hardware**.
- Live testing on the user's physical Android smartphone (confirming zero background process death under OEM memory policies, Bluetooth earbuds HFP/A2DP routing, and live Google Maps handoff) remains **Pending physical smartphone**.
- Wake-word background detection (`"Hey Smart Glasses"`) was removed in this stability release because bundling `sherpa-onnx` + KWS/Moonshine models caused ~361 MB RSS and low-memory `SIGKILL` crashes on the device. Voice interaction uses lightweight on-tap Android `SpeechRecognizer`.
- Hardware battery percentage/voltage telemetry is not provided by the ESP32 JSON schema and is not fabricated.

## 2. AI & Navigation Scope Boundaries
- Standard COCO **YOLO26n** weights (`yolo26n_320_int8.tflite`) do **not** reliably detect staircases, potholes, curbs, drop-offs, or transparent glass obstacles.
- SmartVision is a **supplemental experimental college prototype** and must never replace a white cane, guide dog, or trained orientation & mobility techniques.
- LSM6DSO has no magnetometer; only roll, pitch, and short-term relative yaw deltas are estimated.
