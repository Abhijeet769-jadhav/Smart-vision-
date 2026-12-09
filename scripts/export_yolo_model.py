"""
SmartVision YOLOv8n -> LiteRT (.tflite) Model Export Utility

Converts a pretrained Ultralytics YOLOv8n PyTorch checkpoint (.pt) into a TFLite/LiteRT
model compatible with SmartVision's on-device ObjectDetector.

Prerequisites (install in an isolated venv):
    pip install ultralytics tensorflow onnx onnx2tf

Usage:
    python scripts/export_yolo_model.py --weights yolov8n.pt --imgsz 640 --int8 false --out app/src/main/assets/models/yolov8n.tflite

Notes:
- Verify Ultralytics AGPL-3.0 or enterprise licensing before commercial distribution.
- Inspect exported tensor shapes (typically [1, 84, 8400] float32 for 640x640 COCO)
  and update ModelConfig in Kotlin if you change --imgsz or export with nms=True.
- Do NOT claim desktop accuracy equals mobile performance without benchmarking on device.
"""

import argparse
import hashlib
import pathlib
import shutil
import sys


def sha256_file(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description="Export YOLOv8n to LiteRT/TFLite for SmartVision")
    parser.add_argument("--weights", default="yolov8n.pt", help="Path or model name (e.g., yolov8n.pt)")
    parser.add_argument("--imgsz", type=int, default=640, help="Square input dimension (default: 640; 320 for faster CPU)")
    parser.add_argument("--half", action="store_true", help="Export FP16 weights where supported")
    parser.add_argument("--int8", action="store_true", help="Export INT8 quantized model (requires --data calibration YAML)")
    parser.add_argument("--data", default=None, help="Calibration dataset YAML if --int8 is enabled")
    parser.add_argument(
        "--out",
        default="app/src/main/assets/models/yolov8n.tflite",
        help="Destination path inside Android assets",
    )
    args = parser.parse_args()

    try:
        from ultralytics import YOLO
    except ImportError:
        print(
            "ERROR: 'ultralytics' package is not installed.\n"
            "Install it in a Python virtual environment with:\n"
            "  pip install ultralytics",
            file=sys.stderr,
        )
        return 1

    print(f"Loading model weights: {args.weights}")
    model = YOLO(args.weights)

    export_kwargs = {
        "format": "tflite",
        "imgsz": args.imgsz,
        "half": args.half,
        "int8": args.int8,
    }
    if args.int8 and args.data:
        export_kwargs["data"] = args.data

    print(f"Exporting to TFLite/LiteRT with args={export_kwargs}...")
    exported_path = pathlib.Path(model.export(**export_kwargs))
    if not exported_path.exists():
        print(f"ERROR: Export reported '{exported_path}' but file does not exist.", file=sys.stderr)
        return 2

    out_path = pathlib.Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(exported_path, out_path)

    digest = sha256_file(out_path)
    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(f"Export complete: {out_path} ({size_mb:.2f} MB)")
    print(f"SHA-256: {digest}")
    print("Verify input/output tensor metadata inside SmartVision -> Developer Mode -> Developer Diagnostics.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
