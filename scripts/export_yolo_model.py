"""
SmartVision YOLO26n -> LiteRT INT8 (.tflite) Multi-Resolution Export Utility

Converts a pretrained Ultralytics YOLO26n PyTorch checkpoint (.pt) into INT8
quantized TFLite/LiteRT models at adaptive resolutions (320, 416, 640) for
SmartVision's on-device ObjectDetector.

Prerequisites (install in an isolated venv):
    pip install "ultralytics>=8.4.0" tensorflow onnx onnx2tf

Usage:
    python scripts/export_yolo_model.py --weights yolo26n.pt --sizes 320 416 640 --int8 --data coco128.yaml --out-dir app/src/main/assets/models

Notes:
- Verify Ultralytics AGPL-3.0 or enterprise licensing before commercial distribution.
- YOLO26n exports end-to-end NMS-free predictions with tensor shapes
  [1, imgsz, imgsz, 3] (FLOAT32) -> [1, 300, 6] (FLOAT32: [x1, y1, x2, y2, conf, cls]).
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
    parser = argparse.ArgumentParser(description="Export YOLO26n INT8 models to LiteRT/TFLite for SmartVision")
    parser.add_argument("--weights", default="yolo26n.pt", help="Path or model name (default: yolo26n.pt)")
    parser.add_argument(
        "--sizes",
        type=int,
        nargs="+",
        default=[320, 416, 640],
        help="Square input dimensions for adaptive resolution profiles (default: 320 416 640)",
    )
    parser.add_argument("--half", action="store_true", help="Export FP16 weights instead of INT8")
    parser.add_argument("--int8", action="store_true", default=True, help="Export INT8 quantized model (default: True)")
    parser.add_argument("--no-int8", dest="int8", action="store_false", help="Disable INT8 quantization")
    parser.add_argument("--data", default="coco128.yaml", help="Calibration dataset YAML when --int8 is enabled")
    parser.add_argument(
        "--out-dir",
        default="app/src/main/assets/models",
        help="Destination directory inside Android assets",
    )
    args = parser.parse_args()

    try:
        from ultralytics import YOLO
    except ImportError:
        print(
            "ERROR: 'ultralytics' package is not installed.\n"
            "Install it in a Python virtual environment with:\n"
            '  pip install "ultralytics>=8.4.0" tensorflow onnx onnx2tf',
            file=sys.stderr,
        )
        return 1

    print(f"Loading model weights: {args.weights}")
    model = YOLO(args.weights)
    out_dir = pathlib.Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    suffix = "int8" if args.int8 else ("fp16" if args.half else "fp32")

    for imgsz in args.sizes:
        export_kwargs = {
            "format": "tflite",
            "imgsz": imgsz,
            "half": args.half,
            "int8": args.int8,
        }
        if args.int8 and args.data:
            export_kwargs["data"] = args.data

        print(f"Exporting {args.weights} at {imgsz}x{imgsz} with args={export_kwargs}...")
        exported_path = pathlib.Path(model.export(**export_kwargs))
        if not exported_path.exists():
            print(f"ERROR: Export reported '{exported_path}' but file does not exist.", file=sys.stderr)
            return 2

        out_path = out_dir / f"yolo26n_{imgsz}_{suffix}.tflite"
        shutil.copy2(exported_path, out_path)

        digest = sha256_file(out_path)
        size_mb = out_path.stat().st_size / (1024 * 1024)
        print(f"Export complete: {out_path} ({size_mb:.2f} MB) | SHA-256: {digest}")

    print("Verify input/output tensor metadata inside SmartVision -> Developer Mode -> Developer Diagnostics.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
