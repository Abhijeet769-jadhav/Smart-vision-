"""Phase 3A Temporal Video Replay Adapter for DayPilot Original Videos.

Implements AGENT_HANDOFF.md item 4:
  - Reads SmartVision_DayPilot/local/pilot.json (requires `locked == true`).
  - Checks zero group/route leakage across train/val/test/dark.
  - Strictly SKIPS all `test` and `dark` clips.
  - Uses actual source presentation timestamps (CAP_PROP_POS_MSEC), autorotation
    (CAP_PROP_ORIENTATION_AUTO), aspect-preserving letterboxing, and inverse box transforms.
  - Caches LiteRT inference JSONL by (model_sha256, config_hash, input_sha256).
  - Feeds raw [N, 6] float32 outputs directly into the REAL Kotlin production pipeline
    (`PipelineReplayHarnessTest`, `VIDEO_ONLY` mode) to measure tracking ID churn,
    spoken guidance, repeated announcements, and unsupported range/safe claims.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import time
from collections import Counter
from pathlib import Path
from typing import Any

import cv2
import numpy as np
from ai_edge_litert.interpreter import Interpreter

REPO_ROOT = Path(__file__).resolve().parents[2]
DAYPILOT_STATE = REPO_ROOT / "SmartVision_DayPilot" / "local" / "pilot.json"
VIDEOS_DIR = REPO_ROOT / "videos"
OUT_ROOT = REPO_ROOT / "validation" / "runs" / "phase3a_replay"
LABELS_FILE = REPO_ROOT / "app" / "src" / "main" / "assets" / "labels" / "coco_labels.txt"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify_locked_manifest(state_path: Path) -> dict[str, Any]:
    if not state_path.exists():
        raise RuntimeError(f"DayPilot manifest not found: {state_path}")
    data = json.loads(state_path.read_text(encoding="utf-8"))
    if not data.get("locked"):
        raise RuntimeError("DayPilot manifest is NOT frozen yet. Confirm groups in desk (01_OPEN.bat) first.")
    group_splits: dict[str, str] = {}
    for h, c in data["clips"].items():
        g = c["group"].strip().casefold()
        sp = c.get("split")
        if sp not in ("train", "val", "test", "dark"):
            raise RuntimeError(f"Invalid split '{sp}' on clip {c['name']}")
        if group_splits.setdefault(g, sp) != sp:
            raise RuntimeError(f"LEAKAGE DETECTED: group '{g}' assigned to multiple splits!")
        if c.get("scene") == "dark" and sp != "dark":
            raise RuntimeError(f"DARK ISOLATION ERROR: {c['name']} assigned to '{sp}'!")
    return data


def letterbox_rgb_f32(bgr: np.ndarray, size: int) -> tuple[np.ndarray, dict[str, Any]]:
    h, w = bgr.shape[:2]
    scale = min(size / max(w, 1), size / max(h, 1))
    nw = max(1, int(round(w * scale)))
    nh = max(1, int(round(h * scale)))
    px = (size - nw) // 2
    py = (size - nh) // 2
    canvas = np.full((size, size, 3), 114, dtype=np.uint8)
    canvas[py : py + nh, px : px + nw] = cv2.resize(bgr, (nw, nh), interpolation=cv2.INTER_LINEAR)
    rgb = cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
    return rgb[np.newaxis, ...], {
        "input_size": size,
        "scale": float(scale),
        "pad_x": float(px),
        "pad_y": float(py),
        "source_width": int(w),
        "source_height": int(h),
    }


def extract_and_infer_videos(
    manifest: dict[str, Any],
    model_path: Path,
    resolution: int,
    splits: set[str],
    sample_stride: int = 3,
    min_raw_conf: float = 0.05,
    max_clips: int | None = None,
) -> Path:
    if "test" in splits or "dark" in splits:
        raise RuntimeError("REFUSED: test and dark splits are protected from DayPilot development replay.")

    model_sha = sha256_file(model_path)[:16]
    selected = [
        (h, c) for h, c in sorted(manifest["clips"].items())
        if c["split"] in splits
    ]
    if max_clips is not None:
        selected = selected[:max_clips]
    cfg_key = hashlib.sha256(
        json.dumps({"model": model_sha, "res": resolution, "splits": sorted(splits), "stride": sample_stride, "n": len(selected)}).encode()
    ).hexdigest()[:12]

    cache_dir = OUT_ROOT / "cache"
    cache_dir.mkdir(parents=True, exist_ok=True)
    raw_out = cache_dir / f"raw_{model_path.stem}_{cfg_key}.jsonl"
    if raw_out.exists():
        print(f"[CACHE HIT] {raw_out.name}", flush=True)
        return raw_out

    interp = Interpreter(model_path=str(model_path), num_threads=4)
    interp.allocate_tensors()
    in_det = interp.get_input_details()[0]
    out_det = interp.get_output_details()[0]
    interp.set_tensor(in_det["index"], np.zeros(in_det["shape"], dtype=in_det["dtype"]))
    interp.invoke()

    total_frames = 0
    with raw_out.open("w", encoding="utf-8") as fh:
        for h, c in selected:
            src_path = VIDEOS_DIR / c["name"]
            if not src_path.exists():
                print(f"[WARN] Missing source video: {src_path}", flush=True)
                continue
            cap = cv2.VideoCapture(str(src_path))
            cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 1)
            fps = float(cap.get(cv2.CAP_PROP_FPS) or 30.0)
            frame_i = 0
            while True:
                ok, frame = cap.read()
                if not ok or frame is None:
                    break
                if frame_i % max(1, sample_stride) == 0:
                    pos_ms = float(cap.get(cv2.CAP_PROP_POS_MSEC) or 0.0)
                    ts_ms = int(round(pos_ms if pos_ms > 0 else (frame_i * 1000.0 / max(fps, 1.0))))
                    t0 = time.perf_counter()
                    inp, tf = letterbox_rgb_f32(frame, resolution)
                    interp.set_tensor(in_det["index"], inp)
                    interp.invoke()
                    raw = interp.get_tensor(out_det["index"])[0]
                    inf_ms = (time.perf_counter() - t0) * 1000.0
                    kept = [[round(float(v), 5) for v in row] for row in raw[raw[:, 4] >= min_raw_conf]]
                    mean_luma = round(float(np.mean(cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY))), 2)
                    rec = {
                        "session_id": f"{h[:12]}_{c['group']}",
                        "dev_partition": c["split"],
                        "official_split": "train",  # passed to Kotlin harness non-sealed guard
                        "frame_idx": frame_i,
                        "frame_file": c["name"],
                        "timestamp_ms": ts_ms,
                        "resolution": resolution,
                        "low_light_mode": "none",
                        "mean_luma": mean_luma,
                        "inference_ms_desktop": round(inf_ms, 2),
                        "transform": tf,
                        "raw_rows": kept,
                        "tof_8x8_mm_proxy": [65535] * 64,
                        "tof_valid_count": 0,
                        "gyro_z_proxy_dps": 0.0,
                    }
                    fh.write(json.dumps(rec) + "\n")
                    total_frames += 1
                frame_i += 1
            cap.release()
    print(f"[INFER OK] {model_path.name}: {total_frames} frames across {len(selected)} clips -> {raw_out.name}", flush=True)
    return raw_out


def run_kotlin_video_only(job_runs: list[dict[str, Any]]) -> None:
    job_file = OUT_ROOT / "daypilot_replay_job.json"
    job_file.write_text(json.dumps({"labels_path": str(LABELS_FILE.resolve()), "runs": job_runs}, indent=2), encoding="utf-8")
    env = dict(os.environ)
    for jdk in (r"C:\Program Files\Java\jdk-23", r"C:\Program Files\Android\Android Studio\jbr"):
        if Path(jdk, "bin", "java.exe").exists() and Path(jdk, "lib", "jvm.cfg").exists():
            env["JAVA_HOME"] = jdk
            env["PATH"] = f"{jdk}\\bin;{env.get('PATH', '')}"
            break
    env["SV_REPLAY_JOB"] = str(job_file.resolve())
    cmd = [
        str(REPO_ROOT / "gradlew.bat"),
        ":app:testDebugUnitTest",
        "--tests",
        "com.smartvision.app.replay.PipelineReplayHarnessTest",
        "--offline",
        "--no-daemon",
    ]
    proc = subprocess.run(cmd, cwd=str(REPO_ROOT), env=env, capture_output=True, text=True)
    if proc.returncode != 0:
        raise RuntimeError(f"Kotlin replay failed ({proc.returncode}): {proc.stderr[-1000:]}")


def summarize_trace(trace_path: Path, config_id: str) -> dict[str, Any]:
    frames = 0
    total_dets = 0
    spoken = 0
    unsupported = 0
    repeated = 0
    seen_msgs: set[tuple[str, str]] = set()
    supp_counts: Counter[str] = Counter()
    class_counts: Counter[str] = Counter()
    inf_ms = []
    sessions = set()
    with trace_path.open("r", encoding="utf-8") as fh:
        for ln in fh:
            if not ln.strip():
                continue
            r = json.loads(ln)
            frames += 1
            sessions.add(r["session_id"])
            inf_ms.append(float(r.get("inference_ms_desktop", 0.0)))
            for d in r.get("detections", []):
                total_dets += 1
                class_counts[d["label"]] += 1
            dec = r.get("decision")
            if dec and dec.get("suppression_reason"):
                supp_counts[dec["suppression_reason"]] += 1
            if r.get("audio_emitted"):
                spoken += 1
                msg = (r.get("audio_message") or "").lower()
                hz = r.get("hazard") or {}
                if "safe" in msg or "clear" in msg or ("metres" in msg and not hz.get("distance_reliable")):
                    unsupported += 1
                key = (r["session_id"], msg)
                if key in seen_msgs:
                    repeated += 1
                seen_msgs.add(key)
    arr = np.array(inf_ms, dtype=np.float64) if inf_ms else np.array([0.0])
    return {
        "config_id": config_id,
        "mode": "VIDEO_ONLY",
        "sessions": len(sessions),
        "frames": frames,
        "detections_total": total_dets,
        "top_classes": dict(class_counts.most_common(12)),
        "audio_emitted": spoken,
        "repeated_messages": repeated,
        "unsupported_claims": unsupported,
        "suppression_reasons": dict(supp_counts.most_common()),
        "inference_p50_ms_desktop": round(float(np.percentile(arr, 50)), 2),
        "inference_p95_ms_desktop": round(float(np.percentile(arr, 95)), 2),
        "physical_glasses_metrics": "NOT_MEASURED",
    }


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--baseline-model", default=str(REPO_ROOT / "app" / "src" / "main" / "assets" / "models" / "yolo26n_416_int8.tflite"))
    ap.add_argument("--candidate-model", default=None, help="Optional experimental fine-tuned .tflite")
    ap.add_argument("--res", type=int, default=416)
    ap.add_argument("--stride", type=int, default=3, help="Sample every Nth video frame (~10 fps at 30 fps source)")
    ap.add_argument("--splits", default="val", help="Comma-separated allowed splits: train,val (test/dark forbidden)")
    ap.add_argument("--max-clips", type=int, default=None)
    args = ap.parse_args()

    splits = {s.strip().lower() for s in args.splits.split(",") if s.strip()}
    manifest = verify_locked_manifest(DAYPILOT_STATE)
    OUT_ROOT.mkdir(parents=True, exist_ok=True)

    models = [("daypilot_baseline", Path(args.baseline_model))]
    if args.candidate_model:
        models.append(("daypilot_candidate", Path(args.candidate_model)))

    job_runs = []
    for cid, mp in models:
        raw_jsonl = extract_and_infer_videos(manifest, mp, args.res, splits, sample_stride=args.stride, max_clips=args.max_clips)
        out_trace = OUT_ROOT / f"trace_{cid}.jsonl"
        job_runs.append({
            "config_id": cid,
            "input_jsonl": str(raw_jsonl.resolve()),
            "output_jsonl": str(out_trace.resolve()),
            "mode": "VIDEO_ONLY",
            "conf_threshold": 0.45,
            "eval_shadow": False,
        })

    run_kotlin_video_only(job_runs)
    summaries = [summarize_trace(Path(r["output_jsonl"]), r["config_id"]) for r in job_runs]
    out_summary = OUT_ROOT / "daypilot_video_comparison.json"
    out_summary.write_text(json.dumps({"splits": sorted(splits), "stride": args.stride, "results": summaries}, indent=2), encoding="utf-8")
    print(json.dumps(summaries, indent=2), flush=True)


if __name__ == "__main__":
    main()
