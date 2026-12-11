# Local AI Integration & YOLO26n INT8 LiteRT Setup

## Overview
All object detection, multi-object tracking, and sensor fusion execute **100% locally on the Android smartphone** via **Google LiteRT** (`com.google.ai.edge.litert:litert:1.4.2`) and `litert-gpu:1.4.2`. External AI inference APIs are strictly prohibited.

## Adaptive YOLO26n INT8 Model Suite
Pretrained Ultralytics **YOLO26n** (COCO 80 classes) exported as **end-to-end NMS-free INT8 quantized `.tflite`** models at three adaptive resolutions matching SmartVision's `Lite`, `Balanced`, and `Performance` runtime profiles:
- `app/src/main/assets/models/yolo26n_320_int8.tflite` (**3,100,689 bytes**) — `LITE` profile / thermal fallback (`[1, 320, 320, 3]` FLOAT32 -> `[1, 300, 6]` FLOAT32)
- `app/src/main/assets/models/yolo26n_416_int8.tflite` (**3,135,889 bytes**) — `BALANCED` profile (`[1, 416, 416, 3]` FLOAT32 -> `[1, 300, 6]` FLOAT32)
- `app/src/main/assets/models/yolo26n_640_int8.tflite` (**3,252,330 bytes**) — `PERFORMANCE` profile (`[1, 640, 640, 3]` FLOAT32 -> `[1, 300, 6]` FLOAT32)
- Class Labels: `app/src/main/assets/labels/coco_labels.txt` (80 COCO classes)

## Runtime Acceleration & Fallback
1. `ObjectDetector` attempts to attach `GpuDelegate` (`com.google.ai.edge.litert:litert-gpu`) first when enabled.
2. If GPU initialization throws or is unsupported (such as software emulators or unsupported GPUs), `ObjectDetector` automatically falls back to **4-thread CPU XNNPACK**.
3. `ModelManager` + `PerformanceProfileManager` switch input resolution automatically across `320` / `416` / `640` based on `PowerManager.ThermalStatus`, battery state, and RAM headroom.

## Exporting / Re-Exporting Models
Run in a Python virtual environment with `ultralytics>=8.4.0`, `tensorflow`, `onnx`, and `onnx2tf`:
```bash
python scripts/export_yolo_model.py --weights yolo26n.pt --sizes 320 416 640 --int8 --data coco128.yaml --out-dir app/src/main/assets/models
```
If the active `.tflite` asset is absent or invalid, SmartVision enters an explicit `MODEL_MISSING` / `ERROR` state, alerts the user, and maintains independent VL53L5CX proximity warnings without fabricating detections.

## Offline Voice Models (`sherpa-onnx 2.0.4`)
- **Silero VAD**: `app/src/main/assets/sherpa-vad/silero_vad.int8.onnx` (`212,860 bytes`)
- **Keyword Spotting (`"Hey Smart Glasses"`)**: `app/src/main/assets/sherpa-kws/` (`encoder.int8.onnx`, `decoder.onnx`, `joiner.int8.onnx`, `tokens.txt`, `keywords.txt`)
- **Offline ASR (Moonshine Tiny Quantized)**: `app/src/main/assets/sherpa-asr/` (`encoder_model.ort`, `decoder_model_merged.ort`, `tokens.txt`)

## Licensing & Safety
- Ultralytics YOLO26n weights and export tooling are licensed under **AGPL-3.0** (or commercial enterprise license); verify licensing terms prior to commercial release.
- Standard COCO pretrained weights do **not** reliably detect staircases, potholes, curbs, drop-offs, or transparent glass barriers. SmartVision never claims a path is clear or safe.
