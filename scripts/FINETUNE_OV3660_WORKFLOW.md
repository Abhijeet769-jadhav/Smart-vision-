# Offline OV3660 Fine-Tuning & LiteRT Export Workflow

**Status:** **PENDING** — Authorized, independently labeled OV3660 glasses dataset is not yet collected. Existing `yolo26n_{320,416,640}_int8.tflite` weights remain the recoverable baseline.

## 1. Dataset Rules
- Collect **consented OV3660 scenes** matching actual glasses mount height/angle (never train on bystander faces without consent).
- **Split by whole route, session, and person** before augmentation (never random adjacent frames).
- Public driving datasets (nuScenes, Waymo, BDD100K, Argoverse 2) and COCO may only be used for narrow permitted subtasks — check licenses and never claim driving/simulation results represent wearable performance.

## 2. Training & Augmentation (Training Set Only)
- Representative augmentations: low-light darkening, JPEG compression artifacts, sensor noise, slight motion blur, mild exposure shifts.
- Keep validation and held-out test sets unaugmented and frozen.

## 3. Reproducible Export & Parity Check
```bash
# Export YOLO26n weights to LiteRT INT8/mixed-precision using existing script:
python scripts/export_yolo_model.py --weights <best.pt> --sizes 320 416 640 --int8 --data <ov3660_data.yaml> --out-dir build/exported_models
```
- Verify tensor shapes (`[1, S, S, 3]` -> `[1, 300, 6]`), data types, box coordinate range, and export parity on the exact same frozen ESP32 validation frames before replacing assets in `app/src/main/assets/models/`.
- Compare precision/recall (near obstacles, occlusion, dim scenes, glare, clutter), wrong-label rate, FPS, latency, RAM, thermal state, and battery on a physical 4 GB Android 10+ phone.
