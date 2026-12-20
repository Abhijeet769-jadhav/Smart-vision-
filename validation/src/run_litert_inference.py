"""Phase 2 LiteRT YOLO26n inference runner on continuous SANPO-Real sequences.

Runs the EXACT production `.tflite` models from `app/src/main/assets/models/`:
  - yolo26n_320_int8.tflite
  - yolo26n_416_int8.tflite
  - yolo26n_640_int8.tflite

Preprocesses frames identically to `ImagePreprocessor.kt`:
  - Aspect-preserving letterbox resize to (S, S) with gray padding (114, 114, 114)
  - RGB float32 normalized [0.0, 1.0]
  - Optional experimental low-light enhancement (brightness_gain / CLAHE) — OFF by default.

Saves raw [N, 6] float32 model rows (conf >= 0.05) + letterbox metadata so the ACTUAL
Kotlin production pipeline (DetectionPostprocessor -> ByteTracker -> TofProcessor ->
ObstacleAnalyzer -> HazardStateMachine -> AudioPriorityManager) performs all decoding,
tracking, fusion, risk grading, and speech suppression.
"""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path
from typing import Any

import cv2
import numpy as np
from ai_edge_litert.interpreter import Interpreter

DEFAULT_MODELS_DIR = Path("SmartVision/app/src/main/assets/models")
MODEL_FILES = {
    320: "yolo26n_320_int8.tflite",
    416: "yolo26n_416_int8.tflite",
    640: "yolo26n_640_int8.tflite",
}


def letterbox_rgb_float32(
    bgr: np.ndarray,
    input_size: int,
    brightness_gain: float = 1.0,
    low_light_mode: str = "none",
) -> tuple[np.ndarray, dict[str, Any]]:
    """Exact match to ImagePreprocessor.kt (with optional experimental low-light modes)."""
    h, w = bgr.shape[:2]
    work = bgr
    mean_luma = float(np.mean(cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)))

    applied_enhancement = "none"
    if low_light_mode == "adaptive_gain" and mean_luma < 75.0:
        gain = min(1.8, max(1.0, 95.0 / max(mean_luma, 25.0)))
        brightness_gain = gain
        applied_enhancement = f"adaptive_gain_{gain:.2f}"
    elif low_light_mode == "clahe" and mean_luma < 85.0:
        lab = cv2.cvtColor(bgr, cv2.COLOR_BGR2LAB)
        l_ch, a_ch, b_ch = cv2.split(lab)
        clahe = cv2.createCLAHE(clipLimit=2.0, tileGridSize=(8, 8))
        l_ch = clahe.apply(l_ch)
        work = cv2.cvtColor(cv2.merge((l_ch, a_ch, b_ch)), cv2.COLOR_LAB2BGR)
        applied_enhancement = "clahe_lab"

    scale = min(input_size / max(w, 1), input_size / max(h, 1))
    new_w = max(1, int(round(w * scale)))
    new_h = max(1, int(round(h * scale)))
    pad_x = (input_size - new_w) // 2
    pad_y = (input_size - new_h) // 2

    resized = cv2.resize(work, (new_w, new_h), interpolation=cv2.INTER_LINEAR)
    canvas = np.full((input_size, input_size, 3), 114, dtype=np.uint8)
    canvas[pad_y : pad_y + new_h, pad_x : pad_x + new_w] = resized

    rgb = cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
    if brightness_gain != 1.0:
        rgb = np.clip(rgb * brightness_gain, 0.0, 1.0)

    transform = {
        "input_size": input_size,
        "scale": float(scale),
        "pad_x": float(pad_x),
        "pad_y": float(pad_y),
        "source_width": int(w),
        "source_height": int(h),
        "mean_luma": round(mean_luma, 2),
        "applied_enhancement": applied_enhancement,
    }
    return rgb[np.newaxis, ...], transform


def run_model(
    seq_root: Path,
    models_dir: Path,
    resolution: int,
    out_path: Path,
    low_light_mode: str = "none",
    brightness_gain: float = 1.0,
    min_raw_conf: float = 0.05,
    max_sessions: int | None = None,
    threads: int = 4,
    only_dev_partition: str | None = None,
) -> dict[str, Any]:
    model_path = models_dir / MODEL_FILES[resolution]
    if not model_path.exists():
        raise FileNotFoundError(f"Model not found: {model_path}")

    manifest = json.loads((seq_root / "manifest.json").read_text(encoding="utf-8"))
    sessions = manifest["sessions"]
    if only_dev_partition:
        sessions = [s for s in sessions if s["dev_partition"] == only_dev_partition]
    if max_sessions is not None:
        sessions = sessions[:max_sessions]

    interp = Interpreter(model_path=str(model_path), num_threads=threads)
    interp.allocate_tensors()
    in_det = interp.get_input_details()[0]
    out_det = interp.get_output_details()[0]

    # Warmup (excluded from latency stats)
    dummy = np.zeros(in_det["shape"], dtype=in_det["dtype"])
    interp.set_tensor(in_det["index"], dummy)
    interp.invoke()

    out_path.parent.mkdir(parents=True, exist_ok=True)
    latencies: list[float] = []
    total_frames = 0
    total_raw_rows = 0
    enhanced_frames = 0

    t_start = time.perf_counter()
    with out_path.open("w", encoding="utf-8") as fout:
        for s_summary in sessions:
            sid = s_summary["session_id"]
            if s_summary.get("official_split") != "train":
                raise RuntimeError(f"SPLIT ISOLATION VIOLATION: {sid} split={s_summary.get('official_split')}")
            sdir = seq_root / sid
            sdata = json.loads((sdir / "session_data.json").read_text(encoding="utf-8"))
            for fr in sdata["frames"]:
                img_path = sdir / fr["frame_file"]
                bgr = cv2.imread(str(img_path), cv2.IMREAD_COLOR)
                if bgr is None:
                    raise RuntimeError(f"Failed to read {img_path}")

                t0 = time.perf_counter()
                inp, tf = letterbox_rgb_float32(
                    bgr, resolution, brightness_gain=brightness_gain, low_light_mode=low_light_mode
                )
                interp.set_tensor(in_det["index"], inp)
                interp.invoke()
                raw_out = interp.get_tensor(out_det["index"])[0]  # [300, 6]
                inf_ms = (time.perf_counter() - t0) * 1000.0
                latencies.append(inf_ms)
                total_frames += 1
                if tf["applied_enhancement"] != "none":
                    enhanced_frames += 1

                # Keep all rows >= min_raw_conf so Kotlin DetectionPostprocessor handles thresholding
                kept = raw_out[raw_out[:, 4] >= min_raw_conf]
                rows = [[round(float(v), 5) for v in r] for r in kept]
                total_raw_rows += len(rows)

                rec = {
                    "session_id": sid,
                    "dev_partition": sdata["dev_partition"],
                    "official_split": sdata["official_split"],
                    "frame_idx": fr["frame_idx"],
                    "frame_file": f"{sid}/{fr['frame_file']}",
                    "timestamp_ms": fr["timestamp_ms"],
                    "resolution": resolution,
                    "low_light_mode": low_light_mode,
                    "applied_enhancement": tf["applied_enhancement"],
                    "inference_ms_desktop": round(inf_ms, 2),
                    "mean_luma": fr["mean_luma"],
                    "blur_var": fr["blur_var"],
                    "low_light": fr["low_light"],
                    "transform": tf,
                    "raw_rows": rows,
                    "tof_8x8_mm_proxy": fr["tof_8x8_mm_proxy"],
                    "tof_valid_count": fr["tof_valid_count"],
                    "gyro_z_proxy_dps": fr.get("gyro_z_proxy_dps", 0.0),
                    "ego_speed_proxy_mps": fr.get("ego_speed_proxy_mps", 0.0),
                    "h_fov_deg": sdata["h_fov_deg"],
                    "v_fov_deg": sdata["v_fov_deg"],
                }
                fout.write(json.dumps(rec) + "\n")

    wall_s = time.perf_counter() - t_start
    lat_arr = np.array(latencies, dtype=np.float64) if latencies else np.array([0.0])
    stats = {
        "model": MODEL_FILES[resolution],
        "resolution": resolution,
        "low_light_mode": low_light_mode,
        "brightness_gain": brightness_gain,
        "sessions": len(sessions),
        "total_frames": total_frames,
        "enhanced_frames": enhanced_frames,
        "total_raw_rows_ge_005": total_raw_rows,
        "wall_sec": round(wall_s, 2),
        "throughput_fps_desktop": round(total_frames / max(wall_s, 1e-6), 2),
        "latency_p50_ms_desktop": round(float(np.percentile(lat_arr, 50)), 2),
        "latency_p95_ms_desktop": round(float(np.percentile(lat_arr, 95)), 2),
        "latency_max_ms_desktop": round(float(np.max(lat_arr)), 2),
        "input_shape": in_det["shape"].tolist(),
        "input_dtype": in_det["dtype"].__name__,
        "output_shape": out_det["shape"].tolist(),
        "output_dtype": out_det["dtype"].__name__,
        "output_file": str(out_path),
    }
    print(json.dumps(stats, indent=2), flush=True)
    return stats


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--seq-root", default="SmartVision/validation/data/sanpo_sequences")
    ap.add_argument("--models-dir", default=str(DEFAULT_MODELS_DIR))
    ap.add_argument("--res", type=int, choices=[320, 416, 640], required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--low-light-mode", default="none", choices=["none", "adaptive_gain", "clahe"])
    ap.add_argument("--brightness-gain", type=float, default=1.0)
    ap.add_argument("--min-raw-conf", type=float, default=0.05)
    ap.add_argument("--max-sessions", type=int, default=None)
    ap.add_argument("--dev-partition", default=None)
    args = ap.parse_args()

    run_model(
        seq_root=Path(args.seq_root),
        models_dir=Path(args.models_dir),
        resolution=args.res,
        out_path=Path(args.out),
        low_light_mode=args.low_light_mode,
        brightness_gain=args.brightness_gain,
        min_raw_conf=args.min_raw_conf,
        max_sessions=args.max_sessions,
        only_dev_partition=args.dev_partition,
    )


if __name__ == "__main__":
    main()
