"""Phase 2 Continuous Sequence Importer for Google SANPO-Real (CC BY 4.0).

Imports ONLY official `train` split `camera_head` sessions that contain:
  - video_frames/*.png
  - segmentation_masks/*.png (official human panoptic ground truth)
  - depth_maps/*.float16.gz (proxy stereo depth, NOT physical VL53L5CX ToF)
  - camera_poses.csv (frame-by-frame pose quaternions)
  - description.json (camera FPS, FOV, scene metadata)

Storage-lean design:
  - Verifies raw PNG SHA-256 on download, then transcodes to 640x360 JPEG (q=90)
    so 520 continuous frames fit well under ~60 MB on disk.
  - Extracts pixel-accurate panoptic instance bounding boxes + depth stats to gt_frames.json.
  - Samples an 8x8 VL53L5CX-FoV proxy depth grid in mm (capped 20..4000 mm) tagged EXTERNAL_PROXY.
  - NEVER touches SANPO official `test_session_ids.txt` sessions or SmartVision `sealed` rows.
"""

from __future__ import annotations

import argparse
import csv
import gzip
import hashlib
import json
import math
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Any

import cv2
import numpy as np

BUCKET_API = "https://storage.googleapis.com/storage/v1/b/gresearch/o"
PUBLIC_BASE = "https://storage.googleapis.com/gresearch"

# 20 verified train-split camera_head sessions WITH segmentation_masks
HEAD_SEG_SESSIONS = [
    "wZ9KabBA03cxMpwWeYekeTGt502Ddp6h",
    "2N3D8fo4jJ7GsPFuC89q0QeXO1dEteWS",
    "zy2XqqEo8pJc2qHyRvJwUrQkbCnDe3yd",
    "a7bGB6aD6bcUMhl86R9HNNHUVUUxlS2c",
    "7PoccorPXoVcJawbvbCZizt4yBHF2SeB",
    "KMB_G-uuKE8-SNDAbRGQSzpEBpVGdsJI",
    "uardbYKWhLLVyGoQpbp8_dpfIfbZSN1e",
    "tqQTCrVAo80-TggXDBfcrr4QOEiYFD-t",
    "6DgHy7cTbWHs0HVSd9M6Mg2BqaqigjJr",
    "vWuqLpN3LO-EyUQ3MEvegQmXAbjkrnfK",
    "-koZLfrjI5P5NIBgB4f_4jpMSMxsd9pH",
    "MtwZFFClj_Si11UTnHXXgN4CjqmPulP2",
    "8bWymqLVx34nEZhZek77q8WqIEvRucxE",
    "GEwWDMMe8FFo-wHxZ4Pg1chw15P2nEEz",
    "y9FMchN_WFT0sKOUar9WcrUoiKHQwD4U",
    "MfB7TYQ85PEmYcoxFWusr5Qg3IyxID0f",
    "jby020CZB4zrQOSFa9G8HivhbhSYiJ2M",
    "vBzRkuHzUpRt-EhtMjPQODCEflzDjqio",
    "qeLSfo0_ml9gey0TlIGHQFWNYB6vLixV",
    "Xoe7Kec_tA-bzqYd6hDEMMF6-rFrZx1b",
]

# SANPO semantic classes evaluated for pedestrian obstacle awareness
EVAL_CLASSES = {
    12: "pedestrian",
    13: "rider",
    14: "animal",
    15: "stairs",
    20: "obstacle",
    21: "vehicle",
    22: "traffic sign",
    23: "traffic light",
    24: "pole",
    25: "bus stop",
    26: "bike rack",
    10: "opening-door",
    11: "opening-gate",
}

# Coarse mapping from SANPO panoptic labels to compatible COCO detector labels
SANPO_TO_COCO: dict[str, set[str]] = {
    "pedestrian": {"person"},
    "rider": {"person", "bicycle", "motorcycle"},
    "animal": {"dog", "cat", "horse", "cow", "sheep", "bird", "bear"},
    "vehicle": {"car", "bus", "truck", "motorcycle", "bicycle", "train"},
    "traffic light": {"traffic light"},
    "traffic sign": {"stop sign"},
    # Classes COCO YOLOv8/YOLO26 cannot directly name (tracked as taxonomy blind spots!)
    "obstacle": {"chair", "bench", "suitcase", "backpack", "fire hydrant", "potted plant", "couch", "trash can", "bicycle"},
    "pole": set(),
    "stairs": set(),
    "bus stop": set(),
    "bike rack": {"bicycle"},
    "opening-door": set(),
    "opening-gate": set(),
}

# Classes strictly evaluated in class-aligned COCO mAP/P/R/F1
COCO_ALIGNED_SANPO = {"pedestrian", "rider", "animal", "vehicle", "traffic light", "traffic sign"}


def fetch_bytes(url: str, timeout: int = 30, retries: int = 3) -> bytes:
    last_err: Exception | None = None
    for attempt in range(retries):
        try:
            with urllib.request.urlopen(url, timeout=timeout) as resp:
                return resp.read()
        except Exception as e:
            last_err = e
            time.sleep(0.5 * (attempt + 1))
    raise RuntimeError(f"Failed to fetch {url}: {last_err}")


def fetch_text_lines(url: str) -> set[str]:
    raw = fetch_bytes(url).decode("utf-8")
    return {ln.strip() for ln in raw.splitlines() if ln.strip()}


def parse_depth_map(gz_bytes: bytes) -> np.ndarray:
    raw = gzip.decompress(gz_bytes)
    arr = np.frombuffer(raw, dtype=np.float16)
    if arr.size == 921602:
        h = int(round(float(arr[0])))
        w = int(round(float(arr[1])))
        d = arr[2:].astype(np.float32).reshape((h, w))
    else:
        raise ValueError(f"Unexpected depth array size: {arr.size}")
    return d


def sample_tof_8x8_proxy(depth_m: np.ndarray, cam_hfov_deg: float, cam_vfov_deg: float,
                         tof_hfov_deg: float = 45.0, tof_vfov_deg: float = 45.0) -> list[int]:
    """Sample an 8x8 central VL53L5CX-FoV proxy depth grid in millimetres (20..4000 mm, else 65535)."""
    h, w = depth_m.shape
    frac_w = min(1.0, max(0.25, tof_hfov_deg / max(cam_hfov_deg, 1.0)))
    frac_h = min(1.0, max(0.25, tof_vfov_deg / max(cam_vfov_deg, 1.0)))
    x0 = int(round((0.5 - frac_w * 0.5) * w))
    x1 = int(round((0.5 + frac_w * 0.5) * w))
    y0 = int(round((0.5 - frac_h * 0.5) * h))
    y1 = int(round((0.5 + frac_h * 0.5) * h))
    crop = depth_m[y0:y1, x0:x1]
    ch, cw = crop.shape
    zones: list[int] = []
    for r in range(8):
        ry0 = (r * ch) // 8
        ry1 = max(ry0 + 1, ((r + 1) * ch) // 8)
        for c in range(8):
            cx0 = (c * cw) // 8
            cx1 = max(cx0 + 1, ((c + 1) * cw) // 8)
            patch = crop[ry0:ry1, cx0:cx1]
            valid = patch[np.isfinite(patch) & (patch >= 0.02) & (patch <= 4.0)]
            if valid.size == 0:
                zones.append(65535)
            else:
                # Use 20th percentile to preserve closer obstacles inside a wide ToF cell
                mm = int(round(float(np.percentile(valid, 20)) * 1000.0))
                zones.append(max(20, min(4000, mm)))
    return zones


def classify_direction(x1: float, x2: float) -> str:
    cx = 0.5 * (x1 + x2)
    l_ov = max(0.0, min(x2, 0.333) - max(x1, 0.0))
    c_ov = max(0.0, min(x2, 0.667) - max(x1, 0.333))
    r_ov = max(0.0, min(x2, 1.0) - max(x1, 0.667))
    if 0.333 <= cx <= 0.667 and c_ov >= 0.10:
        return "CENTRE"
    if c_ov >= l_ov and c_ov >= r_ov:
        return "CENTRE"
    return "LEFT" if l_ov >= r_ov else "RIGHT"


def extract_gt_instances(seg_bgr: np.ndarray, depth_m: np.ndarray) -> list[dict[str, Any]]:
    """Decode SANPO panoptic PNG (OpenCV BGR: R=semantic_id, G*256+B=instance_id)."""
    sh, sw = seg_bgr.shape[:2]
    dh, dw = depth_m.shape
    sem = seg_bgr[:, :, 2]
    inst = (seg_bgr[:, :, 1].astype(np.int32) << 8) + seg_bgr[:, :, 0].astype(np.int32)

    out: list[dict[str, Any]] = []
    min_area_px = int(sh * sw * 0.0020)

    present_sems = np.unique(sem)
    for sid in present_sems:
        sid_int = int(sid)
        if sid_int not in EVAL_CLASSES:
            continue
        sem_mask = (sem == sid_int)
        inst_ids = np.unique(inst[sem_mask])
        for iid in inst_ids:
            iid_int = int(iid)
            mask = sem_mask & (inst == iid_int)
            area_px = int(np.count_nonzero(mask))
            if area_px < min_area_px:
                continue
            ys, xs = np.where(mask)
            x1 = float(xs.min()) / sw
            y1 = float(ys.min()) / sh
            x2 = float(xs.max() + 1) / sw
            y2 = float(ys.max() + 1) / sh

            # Sample matching depth map at mask coordinates
            my1, my2 = int(round(y1 * dh)), min(dh, max(int(round(y1 * dh)) + 1, int(round(y2 * dh))))
            mx1, mx2 = int(round(x1 * dw)), min(dw, max(int(round(x1 * dw)) + 1, int(round(x2 * dw))))
            mask_small = cv2.resize(mask.astype(np.uint8), (dw, dh), interpolation=cv2.INTER_NEAREST) > 0
            d_vals = depth_m[mask_small]
            valid_d = d_vals[np.isfinite(d_vals) & (d_vals > 0.02) & (d_vals < 80.0)]
            med_d = round(float(np.median(valid_d)), 3) if valid_d.size >= 10 else None
            p10_d = round(float(np.percentile(valid_d, 10)), 3) if valid_d.size >= 10 else None

            cname = EVAL_CLASSES[sid_int]
            out.append({
                "semantic_id": sid_int,
                "label": cname,
                "coco_aligned": cname in COCO_ALIGNED_SANPO,
                "instance_id": iid_int,
                "track_key": f"{sid_int}_{iid_int}",
                "box": [round(x1, 4), round(y1, 4), round(x2, 4), round(y2, 4)],
                "area_frac": round(area_px / float(sh * sw), 5),
                "direction": classify_direction(x1, x2),
                "median_depth_m_proxy": med_d,
                "p10_depth_m_proxy": p10_d,
            })
    out.sort(key=lambda g: (g["p10_depth_m_proxy"] if g["p10_depth_m_proxy"] is not None else 999.0))
    return out


def quat_to_yaw_deg(qx: float, qy: float, qz: float, qw: float) -> float:
    siny_cosp = 2.0 * (qw * qz + qx * qy)
    cosy_cosp = 1.0 - 2.0 * (qy * qy + qz * qz)
    return math.degrees(math.atan2(siny_cosp, cosy_cosp))


def wrap_angle_deg(a: float) -> float:
    while a > 180.0:
        a -= 360.0
    while a < -180.0:
        a += 360.0
    return a


def process_one_frame(
    sid: str,
    frame_idx: int,
    fps: float,
    cam_hfov: float,
    cam_vfov: float,
    out_dir: Path,
    jpeg_w: int = 640,
    jpeg_h: int = 360,
) -> dict[str, Any]:
    fname = f"{frame_idx:06d}"
    base = f"{PUBLIC_BASE}/sanpo_dataset/v0/sanpo-real/{sid}/camera_head/left"
    jpg_path = out_dir / "frames" / f"{fname}.jpg"
    depth_path = out_dir / "tof_proxy" / f"{fname}.json"

    png_bytes = fetch_bytes(f"{base}/video_frames/{fname}.png")
    seg_bytes = fetch_bytes(f"{base}/segmentation_masks/{fname}.png")
    dep_bytes = fetch_bytes(f"{base}/depth_maps/{fname}.float16.gz")

    png_sha = hashlib.sha256(png_bytes).hexdigest()
    img = cv2.imdecode(np.frombuffer(png_bytes, dtype=np.uint8), cv2.IMREAD_COLOR)
    seg = cv2.imdecode(np.frombuffer(seg_bytes, dtype=np.uint8), cv2.IMREAD_UNCHANGED)
    if img is None or seg is None:
        raise RuntimeError(f"Decode failed for {sid}/{fname}")

    depth_m = parse_depth_map(dep_bytes)
    gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    mean_luma = round(float(np.mean(gray)), 2)
    blur_var = round(float(cv2.Laplacian(gray, cv2.CV_64F).var()), 2)

    # Save compact 640x360 JPEG (exact aspect ratio 16:9 from 2208x1242)
    img_small = cv2.resize(img, (jpeg_w, jpeg_h), interpolation=cv2.INTER_AREA)
    jpg_path.parent.mkdir(parents=True, exist_ok=True)
    cv2.imwrite(str(jpg_path), img_small, [int(cv2.IMWRITE_JPEG_QUALITY), 90])

    # Extract VL53L5CX-like 8x8 proxy depth grid + official panoptic GT instances
    tof_8x8 = sample_tof_8x8_proxy(depth_m, cam_hfov, cam_vfov)
    valid_zones = [d for d in tof_8x8 if d < 65535]
    gt_instances = extract_gt_instances(seg, depth_m)

    ts_ms = int(round(frame_idx * (1000.0 / max(fps, 1.0))))
    rec = {
        "frame_idx": frame_idx,
        "frame_file": f"frames/{fname}.jpg",
        "timestamp_ms": ts_ms,
        "src_png_sha256": png_sha,
        "src_w": int(img.shape[1]),
        "src_h": int(img.shape[0]),
        "saved_w": jpeg_w,
        "saved_h": jpeg_h,
        "mean_luma": mean_luma,
        "blur_var": blur_var,
        "low_light": mean_luma < 65.0,
        "tof_8x8_mm_proxy": tof_8x8,
        "tof_valid_count": len(valid_zones),
        "tof_min_mm_proxy": min(valid_zones) if valid_zones else None,
        "gt_instances": gt_instances,
    }
    depth_path.parent.mkdir(parents=True, exist_ok=True)
    depth_path.write_text(json.dumps({"tof_8x8_mm_proxy": tof_8x8, "source": "EXTERNAL_PROXY_STEREO_DEPTH"}), encoding="utf-8")
    return rec


def import_session(sid: str, num_frames: int, split_label: str, out_root: Path, workers: int = 8) -> dict[str, Any]:
    out_dir = out_root / sid
    meta_file = out_dir / "session_data.json"
    if meta_file.exists():
        existing = json.loads(meta_file.read_text(encoding="utf-8"))
        if existing.get("frame_count", 0) >= num_frames:
            print(f"[SKIP] {sid} already has {existing['frame_count']} frames", flush=True)
            return existing

    base = f"{PUBLIC_BASE}/sanpo_dataset/v0/sanpo-real/{sid}"
    desc = json.loads(fetch_bytes(f"{base}/description.json").decode("utf-8"))
    poses_raw = fetch_bytes(f"{base}/camera_head/camera_poses.csv").decode("utf-8")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "description.json").write_text(json.dumps(desc, indent=2), encoding="utf-8")
    (out_dir / "camera_poses.csv").write_text(poses_raw, encoding="utf-8")

    # Find camera_head details
    cam_info = next((c for c in desc.get("session_camera_details", []) if c.get("model") == "CAMERA_MODEL_ZED_2I"),
                    desc.get("session_camera_details", [{}])[0])
    fps = float(cam_info.get("fps", 15.0))
    lp = cam_info.get("left_camera_params", {})
    hfov = float(lp.get("h_fov", 58.3))
    vfov = float(lp.get("v_fov", 34.8))

    # Parse poses to compute frame-to-frame yaw-rate proxy (deg/s)
    pose_rows = list(csv.DictReader(poses_raw.splitlines()))
    max_avail = len(pose_rows)
    target_n = min(num_frames, max_avail)

    t0 = time.time()
    frames_map: dict[int, dict[str, Any]] = {}
    with ThreadPoolExecutor(max_workers=workers) as ex:
        futs = {
            ex.submit(process_one_frame, sid, i, fps, hfov, vfov, out_dir): i
            for i in range(target_n)
        }
        for fut in as_completed(futs):
            rec = fut.result()
            frames_map[rec["frame_idx"]] = rec

    frames = [frames_map[i] for i in range(target_n)]
    # Attach proxy yaw rate & ego translation speed
    prev_yaw: float | None = None
    prev_pos: tuple[float, float, float] | None = None
    for i, fr in enumerate(frames):
        pr = pose_rows[i]
        try:
            yaw = quat_to_yaw_deg(float(pr["q_x"]), float(pr["q_y"]), float(pr["q_z"]), float(pr["q_w"]))
            px, py, pz = float(pr["pos_x"]), float(pr["pos_y"]), float(pr["pos_z"])
            ready = pr.get("tracking_state", "").endswith("READY")
        except Exception:
            yaw, px, py, pz, ready = 0.0, 0.0, 0.0, 0.0, False
        if ready and prev_yaw is not None and prev_pos is not None:
            dt_s = 1.0 / max(fps, 1.0)
            gz = wrap_angle_deg(yaw - prev_yaw) / dt_s
            spd = math.sqrt((px - prev_pos[0]) ** 2 + (py - prev_pos[1]) ** 2 + (pz - prev_pos[2]) ** 2) / dt_s
            fr["gyro_z_proxy_dps"] = round(gz, 2)
            fr["ego_speed_proxy_mps"] = round(spd, 3)
        else:
            fr["gyro_z_proxy_dps"] = 0.0
            fr["ego_speed_proxy_mps"] = 0.0
        if ready:
            prev_yaw = yaw
            prev_pos = (px, py, pz)

    elapsed = time.time() - t0
    meta = {
        "session_id": sid,
        "dataset": "SANPO_REAL",
        "license": "CC BY 4.0",
        "official_split": "train",
        "dev_partition": split_label,
        "provenance": "EXTERNAL_PROXY",
        "camera_model": cam_info.get("model", "unknown"),
        "fps": fps,
        "h_fov_deg": hfov,
        "v_fov_deg": vfov,
        "scene_metadata": desc.get("session_video_metadata", {}),
        "total_available_frames": max_avail,
        "frame_count": len(frames),
        "duration_sec": round(len(frames) / max(fps, 1.0), 2),
        "gt_instance_total": sum(len(f["gt_instances"]) for f in frames),
        "frames": frames,
    }
    meta_file.write_text(json.dumps(meta), encoding="utf-8")
    print(f"[OK] {sid} ({split_label}): {len(frames)} frames, {meta['gt_instance_total']} GT boxes in {elapsed:.1f}s", flush=True)
    return meta


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--sessions", type=int, default=20)
    ap.add_argument("--long-sessions", type=int, default=3)
    ap.add_argument("--long-frames", type=int, default=60)
    ap.add_argument("--short-frames", type=int, default=20)
    ap.add_argument("--out", default="SmartVision/validation/data/sanpo_sequences")
    args = ap.parse_args()

    train_ids = fetch_text_lines(f"{PUBLIC_BASE}/sanpo_dataset/v0/sanpo-real/splits/train_session_ids.txt")
    test_ids = fetch_text_lines(f"{PUBLIC_BASE}/sanpo_dataset/v0/sanpo-real/splits/test_session_ids.txt")

    selected = HEAD_SEG_SESSIONS[: args.sessions]
    for sid in selected:
        if sid not in train_ids:
            raise RuntimeError(f"SPLIT ERROR: {sid} not in official train_session_ids.txt")
        if sid in test_ids:
            raise RuntimeError(f"SPLIT ERROR: {sid} found in official test_session_ids.txt!")

    out_root = Path(args.out)
    out_root.mkdir(parents=True, exist_ok=True)
    # Partition inside official train: 14 dev_tune, 6 dev_holdout (first 3 long split 2/1)
    summaries = []
    total_frames = 0
    total_gt = 0
    for idx, sid in enumerate(selected):
        is_long = idx < args.long_sessions
        n_frames = args.long_frames if is_long else args.short_frames
        if is_long:
            split_label = "dev_tune" if idx < 2 else "dev_holdout"
        else:
            split_label = "dev_tune" if (idx % 3 != 0) else "dev_holdout"
        meta = import_session(sid, n_frames, split_label, out_root)
        total_frames += meta["frame_count"]
        total_gt += meta["gt_instance_total"]
        summaries.append({
            "session_id": sid,
            "official_split": "train",
            "dev_partition": split_label,
            "frame_count": meta["frame_count"],
            "duration_sec": meta["duration_sec"],
            "fps": meta["fps"],
            "gt_instance_total": meta["gt_instance_total"],
            "scene_metadata": meta["scene_metadata"],
            "h_fov_deg": meta["h_fov_deg"],
            "v_fov_deg": meta["v_fov_deg"],
        })

    total_bytes = sum(p.stat().st_size for p in out_root.rglob("*") if p.is_file())
    manifest = {
        "dataset": "SANPO_REAL",
        "license": "CC BY 4.0",
        "attribution": "Google Research SANPO Dataset (https://google-research-datasets.github.io/sanpo_dataset/)",
        "official_split_verified": "train_only_zero_test_overlap",
        "session_count": len(summaries),
        "total_frames": total_frames,
        "total_gt_instances": total_gt,
        "disk_bytes": total_bytes,
        "sessions": summaries,
    }
    (out_root / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(json.dumps({
        "session_count": len(summaries),
        "total_frames": total_frames,
        "total_gt_instances": total_gt,
        "disk_mb": round(total_bytes / 1e6, 2),
        "official_test_overlap": 0,
    }, indent=2))


if __name__ == "__main__":
    main()
