# Local AI Integration & YOLO26n INT8 LiteRT Setup

## Overview
All object detection, multi-object tracking, and sensor fusion execute **100% locally on the Android smartphone** via **Google LiteRT** (`com.google.ai.edge.litert:litert:1.4.2`). External AI inference APIs are strictly prohibited.

## Adaptive YOLO26n INT8 Model Suite
Pretrained Ultralytics **YOLO26n** (COCO 80 classes) exported as **end-to-end NMS-free INT8 quantized `.tflite`** models:
- `app/src/main/assets/models/yolo26n_320_int8.tflite` (`[1, 320, 320, 3]` -> `[1, 300, 6]`) — **Default stability baseline (CPU XNNPACK)**
- `app/src/main/assets/models/yolo26n_416_int8.tflite` (`[1, 416, 416, 3]` -> `[1, 300, 6]`) — Automatic `BALANCED` tier when thermal/RAM headroom allow
- `app/src/main/assets/models/yolo26n_640_int8.tflite` (`[1, 640, 640, 3]` -> `[1, 300, 6]`) — Automatic `PERFORMANCE` tier on >=7.5 GB 8-core devices at nominal thermal status
- Class Labels: `app/src/main/assets/labels/coco_labels.txt` (80 COCO classes)

## Runtime Stability & Lifecycle Rules
- Models are **not** loaded at application launch. Only one interpreter is loaded when assistance or Hardware Test object detection runs, and is released on `SensorFusionEngine.stop()` and `SmartVisionApplication.onTrimMemory()`.
- CPU XNNPACK (4 threads) is the default stable baseline; optional GPU acceleration falls back cleanly to CPU if unsupported.
- `SensorFusionEngine` runs inference on a single dedicated worker thread (`Executors.newSingleThreadExecutor`) so inference jobs cannot overlap.
- If a model asset fails to load, SmartVision reports an explicit error and preserves independent VL53L5CX proximity alerts without fabricating detections.

## Safety Notice
Standard COCO pretrained weights do **not** reliably detect staircases, potholes, curbs, drop-offs, or transparent glass barriers. SmartVision never asserts that a path is safe or unobstructed.
