# Local AI Integration & YOLOv8n LiteRT Setup

## Overview
All object detection runs **100% locally on the Android smartphone** via Google LiteRT (`com.google.ai.edge.litert:litert`). Cloud AI APIs (Gemini, OpenAI, Cloud Vision) are strictly prohibited.

## Target Model Specification
- **Baseline Model**: Pretrained YOLOv8n (COCO 80 classes)
- **Expected Asset Location**: `app/src/main/assets/models/yolov8n.tflite`
- **Class Labels**: `app/src/main/assets/labels/coco_labels.txt`
- **Input Tensor**: `[1, 640, 640, 3]` (or `[1, 320, 320, 3]` if exported at `imgsz=320`), `FLOAT32` normalized to `[0.0, 1.0]` RGB with aspect-preserving letterboxing.
- **Output Tensor (Ultralytics raw export)**: `[1, 84, 8400]` (4 box coords `cx, cy, w, h` + 80 class scores) — `ObjectDetector` inspects actual input/output tensor shapes dynamically at load time and applies confidence thresholding + IoU Non-Maximum Suppression (NMS). Also supports `[1, N, 6]` post-NMS exports if present.

## Exporting the Model
Run the provided utility on a machine with Python & `ultralytics`:
```bash
python scripts/export_yolo_model.py --weights yolov8n.pt --imgsz 640 --out app/src/main/assets/models/yolov8n.tflite
```
> **Note**: Do NOT commit fake/placeholder `.tflite` binaries. If `yolov8n.tflite` is absent from `assets/models/`, SmartVision enters an explicit `MODEL_MISSING` state, announces that local object detection is unavailable, and continues independent ToF proximity warnings without fabricating detections.

## Licensing & Safety
- Ultralytics YOLOv8n weights/export tooling are subject to **AGPL-3.0** or Ultralytics Enterprise license terms. Review distribution terms before shipping externally. Alternative Apache-2.0 detector option: YOLOX-Nano.
- Standard COCO pretrained YOLOv8n does **not** reliably detect staircases, potholes, curbs, glass doors, or drop-offs. SmartVision never claims such hazards are detected or that any path is "safe".
