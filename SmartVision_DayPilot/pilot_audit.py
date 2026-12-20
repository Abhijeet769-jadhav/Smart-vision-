"""Phase 3A Video Auditor & OpenCV-based Frame Importer (DayPilot-compatible).

Performs a complete local audit of all videos under SmartVision/videos/:
  1. Verifies exact file count, size, SHA-256 digest, exact duplicates.
  2. Decodes stream metadata via OpenCV (width, height, orientation/rotation,
     FPS, frame count, duration, codec FourCC, decode errors).
  3. Automatically applies autorotation (`CAP_PROP_ORIENTATION_AUTO`) and scales
     aspect-preserving JPEG review copies (max 1280px long side) sampled near
     t=0 and every ~3.0 s using actual video timestamps.
  4. Computes per-frame mean luma, Laplacian sharpness/blur variance, and flags
     dark recordings (low mean luma) + indoor-candidate hint (for user review!).
  5. Computes 64-bit difference hashes (dHash) across representative frames to
     flag visually similar / near-duplicate / related-route clips.
  6. Writes DayPilot-compatible `local/pilot.json` AND detailed `local/audit_report.json`.

Never overwrites or modifies original videos. Never approves splits/labels on user's behalf.
"""

from __future__ import annotations

import hashlib
import json
import math
import time
import uuid
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

import cv2
import numpy as np

BASE = Path(__file__).resolve().parent
ROOT = BASE.parent
SOURCE = ROOT / "videos"
WORK = BASE / "local"
STATE = WORK / "pilot.json"
FRAMES = WORK / "frames"
AUDIT = WORK / "audit_report.json"
FORMATS = {"mp4", "mov", "mkv", "avi", "m4v", "webm", "3gp", "mts", "m2ts", "mpg", "mpeg", "ts", "3g2", "flv", "wmv", "hevc"}


def save_json(path: Path, value: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f"{path.name}.{uuid.uuid4().hex}.tmp")
    tmp.write_text(json.dumps(value, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8")
    tmp.replace(path)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fourcc_str(code: float) -> str:
    v = int(code)
    s = "".join(chr((v >> (8 * i)) & 0xFF) for i in range(4))
    return s if all(32 <= ord(c) < 127 for c in s) else f"0x{v:08x}"


def compute_dhash(bgr: np.ndarray, hash_size: int = 8) -> str:
    gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
    small = cv2.resize(gray, (hash_size + 1, hash_size), interpolation=cv2.INTER_AREA)
    diff = small[:, 1:] > small[:, :-1]
    bits = 0
    for b in diff.flatten():
        bits = (bits << 1) | int(bool(b))
    return f"{bits:016x}"


def hamming_hex(a: str, b: str) -> int:
    return (int(a, 16) ^ int(b, 16)).bit_count()


def resize_max_side(bgr: np.ndarray, max_side: int = 1280) -> np.ndarray:
    h, w = bgr.shape[:2]
    longest = max(h, w)
    if longest <= max_side:
        return bgr
    scale = max_side / float(longest)
    nw = max(2, int(round(w * scale)) & ~1)
    nh = max(2, int(round(h * scale)) & ~1)
    return cv2.resize(bgr, (nw, nh), interpolation=cv2.INTER_AREA)


def audit_and_extract(sample_interval_s: float = 3.0) -> dict[str, Any]:
    WORK.mkdir(parents=True, exist_ok=True)
    FRAMES.mkdir(parents=True, exist_ok=True)

    # Exclude DayPilot kit folder itself if nested under videos/
    files = sorted(
        p for p in SOURCE.rglob("*")
        if p.is_file()
        and p.suffix.lower().lstrip(".") in FORMATS
        and not p.name.startswith("._")
        and "SmartVision_DayPilot" not in p.parts
    )
    print(f"Found {len(files)} video files under {SOURCE}", flush=True)

    clips: dict[str, Any] = {}
    audit_rows: list[dict[str, Any]] = []
    exact_dups: list[list[str]] = []
    errors: list[list[str]] = []
    dhash_by_clip: dict[str, list[str]] = {}
    res_counter: Counter[str] = Counter()
    orient_counter: Counter[str] = Counter()
    codec_counter: Counter[str] = Counter()

    t0 = time.time()
    for idx, p in enumerate(files, 1):
        rel = p.relative_to(SOURCE).as_posix()
        fsize = p.stat().st_size
        try:
            h = sha256_file(p)
            if h in clips:
                exact_dups.append([rel, clips[h]["name"]])
                print(f"[{idx:02d}/{len(files)}] EXACT_DUP {rel} == {clips[h]['name']}", flush=True)
                continue

            cap = cv2.VideoCapture(str(p))
            cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 1)
            if not cap.isOpened():
                raise ValueError("OpenCV failed to open video stream")

            fps = float(cap.get(cv2.CAP_PROP_FPS) or 0.0)
            frame_count_hdr = int(round(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0))
            orient_meta = int(round(cap.get(cv2.CAP_PROP_ORIENTATION_META) or 0))
            codec = fourcc_str(cap.get(cv2.CAP_PROP_FOURCC))
            raw_w = int(round(cap.get(cv2.CAP_PROP_FRAME_WIDTH) or 0))
            raw_h = int(round(cap.get(cv2.CAP_PROP_FRAME_HEIGHT) or 0))

            folder = FRAMES / h
            folder.mkdir(parents=True, exist_ok=True)
            for old_f in folder.glob("f*.jpg"):
                old_f.unlink()

            saved_keys: list[str] = []
            saved_secs: list[float] = []
            lumas: list[float] = []
            blurs: list[float] = []
            dhashes: list[str] = []
            actual_w = actual_h = 0
            decoded_frames = 0
            last_sampled_t: float | None = None
            last_frame_t = 0.0
            timestamp_monotonic = True
            prev_t = -1.0

            while True:
                ok, frame = cap.read()
                if not ok or frame is None:
                    break
                decoded_frames += 1
                if actual_w == 0:
                    actual_h, actual_w = frame.shape[:2]

                pos_ms = float(cap.get(cv2.CAP_PROP_POS_MSEC) or 0.0)
                if pos_ms > 0:
                    t_sec = pos_ms / 1000.0
                elif fps > 0:
                    t_sec = (decoded_frames - 1) / fps
                else:
                    t_sec = (decoded_frames - 1) / 30.0
                if t_sec < prev_t - 0.05:
                    timestamp_monotonic = False
                prev_t = max(prev_t, t_sec)
                last_frame_t = max(last_frame_t, t_sec)

                should_sample = (last_sampled_t is None) or ((t_sec - last_sampled_t) >= sample_interval_s)
                if should_sample:
                    last_sampled_t = t_sec
                    scaled = resize_max_side(frame, 1280)
                    fidx = len(saved_keys) + 1
                    fname = f"f{fidx:05d}"
                    out_jpg = folder / f"{fname}.jpg"
                    cv2.imwrite(str(out_jpg), scaled, [int(cv2.IMWRITE_JPEG_QUALITY), 92])
                    saved_keys.append(f"{h}/{fname}")
                    saved_secs.append(round(t_sec, 3))

                    gray = cv2.cvtColor(scaled, cv2.COLOR_BGR2GRAY)
                    lumas.append(float(np.mean(gray)))
                    blurs.append(float(cv2.Laplacian(gray, cv2.CV_64F).var()))
                    dhashes.append(compute_dhash(scaled))

            cap.release()

            if decoded_frames == 0 or not saved_keys:
                raise ValueError("Zero decodable frames")

            duration_s = round(max(last_frame_t, decoded_frames / fps if fps > 0 else 0.0), 3)
            mean_luma = round(float(np.mean(lumas)), 2)
            min_luma = round(float(np.min(lumas)), 2)
            max_luma = round(float(np.max(lumas)), 2)
            mean_blur = round(float(np.mean(blurs)), 2)
            orient_label = "portrait" if actual_h > actual_w else ("landscape" if actual_w > actual_h else "square")
            res_key = f"{actual_w}x{actual_h}"
            res_counter[res_key] += 1
            orient_counter[orient_label] += 1
            codec_counter[codec] += 1
            dhash_by_clip[h] = dhashes

            # Heuristic scene suggestion (ONLY a default starting tag for human verification on desk!)
            suggested_scene = "dark" if mean_luma < 45.0 else "outdoor"
            if mean_luma < 45.0:
                light_bucket = "DARK"
            elif mean_luma < 75.0:
                light_bucket = "DIM_OR_INDOOR"
            else:
                light_bucket = "DAYLIGHT_OR_BRIGHT"

            stream_desc = f"{codec} {raw_w}x{raw_h} -> oriented {actual_w}x{actual_h} ({orient_label}, meta={orient_meta}deg) @ {fps:.2f} fps"
            rec = {
                "frames": saved_keys,
                "seconds": saved_secs,
                "source_stream": stream_desc,
                "duration_s": duration_s,
            }
            save_json(folder / "index.json", rec)

            clips[h] = {
                **rec,
                "name": rel,
                "group": h[:8],
                "scene": suggested_scene,
                "split": None,
            }
            row = {
                "index": idx,
                "sha256_short": h[:12],
                "sha256": h,
                "name": rel,
                "bytes": fsize,
                "size_mb": round(fsize / (1024 * 1024), 2),
                "codec": codec,
                "raw_w": raw_w,
                "raw_h": raw_h,
                "oriented_w": actual_w,
                "oriented_h": actual_h,
                "orientation": orient_label,
                "rotation_meta_deg": orient_meta,
                "fps": round(fps, 3),
                "header_frames": frame_count_hdr,
                "decoded_frames": decoded_frames,
                "duration_s": duration_s,
                "sampled_frames": len(saved_keys),
                "sampled_times_s": saved_secs,
                "timestamp_monotonic": timestamp_monotonic,
                "mean_luma": mean_luma,
                "min_luma": min_luma,
                "max_luma": max_luma,
                "mean_blur_var": mean_blur,
                "light_bucket": light_bucket,
                "suggested_scene_tag": suggested_scene,
                "dhashes": dhashes,
            }
            audit_rows.append(row)
            print(
                f"[{idx:02d}/{len(files)}] {rel} | {actual_w}x{actual_h} ({orient_label}, rot={orient_meta}) "
                f"| {fps:.1f}fps | {duration_s:.1f}s | {len(saved_keys)}f | luma={mean_luma:.1f} ({light_bucket})",
                flush=True,
            )
        except Exception as exc:
            errors.append([rel, str(exc)])
            print(f"[{idx:02d}/{len(files)}] ERROR {rel}: {exc}", flush=True)

    # Detect visual near-duplicates / related clips via pairwise min Hamming distance of dHashes
    clip_ids = list(dhash_by_clip.keys())
    near_dups: list[dict[str, Any]] = []
    # Union-find to propose related groups for human verification
    parent = {cid: cid for cid in clip_ids}

    def find(x: str) -> str:
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    def union(a: str, b: str) -> None:
        ra, rb = find(a), find(b)
        if ra != rb:
            parent[rb] = ra

    for i in range(len(clip_ids)):
        ha = clip_ids[i]
        for j in range(i + 1, len(clip_ids)):
            hb = clip_ids[j]
            min_dist = min(hamming_hex(x, y) for x in dhash_by_clip[ha] for y in dhash_by_clip[hb])
            if min_dist <= 10:
                rel_kind = "NEAR_DUPLICATE" if min_dist <= 5 else "VISUAL_RELATED"
                near_dups.append({
                    "clip_a": clips[ha]["name"],
                    "clip_b": clips[hb]["name"],
                    "id_a": ha[:8],
                    "id_b": hb[:8],
                    "min_dhash_hamming": min_dist,
                    "relation": rel_kind,
                })
                union(ha, hb)

    # Assign proposed group names ONLY for visual clusters (so user sees them pre-grouped & can edit on desk!)
    clusters: dict[str, list[str]] = defaultdict(list)
    for cid in clip_ids:
        clusters[find(cid)].append(cid)
    multi_clusters = []
    cnum = 1
    for root_id, members in sorted(clusters.items(), key=lambda kv: (-len(kv[1]), kv[0])):
        if len(members) > 1:
            gname = f"related_{cnum:02d}"
            cnum += 1
            for m in members:
                clips[m]["group"] = gname
            multi_clusters.append({"group": gname, "members": [clips[m]["name"] for m in members]})

    # Sort audit rows by luma ascending so dark recordings stand out immediately
    dark_candidates = [r for r in audit_rows if r["light_bucket"] == "DARK"]
    dim_candidates = [r for r in audit_rows if r["light_bucket"] == "DIM_OR_INDOOR"]

    # Check total disk size of extracted frames
    frames_bytes = sum(p.stat().st_size for p in FRAMES.rglob("*") if p.is_file())
    total_src_bytes = sum(r["bytes"] for r in audit_rows)

    pilot_state = {
        "clips": clips,
        "errors": errors,
        "duplicates": exact_dups,
        "locked": False,
    }
    save_json(STATE, pilot_state)

    report = {
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "elapsed_sec": round(time.time() - t0, 1),
        "source_dir": str(SOURCE),
        "total_files_found": len(files),
        "usable_clips": len(clips),
        "exact_duplicates_count": len(exact_dups),
        "exact_duplicates": exact_dups,
        "decode_errors_count": len(errors),
        "decode_errors": errors,
        "near_duplicates_and_related": near_dups,
        "proposed_related_groups": multi_clusters,
        "total_source_mb": round(total_src_bytes / (1024 * 1024), 2),
        "extracted_frames_total": sum(len(c["frames"]) for c in clips.values()),
        "extracted_frames_mb": round(frames_bytes / (1024 * 1024), 2),
        "total_duration_sec": round(sum(r["duration_s"] for r in audit_rows), 2),
        "total_decoded_frames": sum(r["decoded_frames"] for r in audit_rows),
        "resolution_distribution": dict(res_counter.most_common()),
        "orientation_distribution": dict(orient_counter.most_common()),
        "codec_distribution": dict(codec_counter.most_common()),
        "dark_candidates_luma_lt_45": [{"name": r["name"], "mean_luma": r["mean_luma"], "min_luma": r["min_luma"]} for r in dark_candidates],
        "dim_candidates_luma_45_75": [{"name": r["name"], "mean_luma": r["mean_luma"], "min_luma": r["min_luma"]} for r in dim_candidates],
        "lowest_10_luma_clips": [{"name": r["name"], "mean_luma": r["mean_luma"], "min_luma": r["min_luma"], "orientation": r["orientation"], "res": f"{r['oriented_w']}x{r['oriented_h']}"} for r in sorted(audit_rows, key=lambda x: x["mean_luma"])[:10]],
        "clips": audit_rows,
    }
    save_json(AUDIT, report)

    print("\n=== AUDIT SUMMARY ===")
    print(json.dumps({
        "total_files_found": report["total_files_found"],
        "usable_clips": report["usable_clips"],
        "exact_duplicates": report["exact_duplicates_count"],
        "decode_errors": report["decode_errors_count"],
        "near_dup_pairs": len(near_dups),
        "proposed_related_groups": len(multi_clusters),
        "extracted_frames_total": report["extracted_frames_total"],
        "extracted_frames_mb": report["extracted_frames_mb"],
        "total_source_mb": report["total_source_mb"],
        "total_duration_min": round(report["total_duration_sec"] / 60.0, 2),
        "resolutions": report["resolution_distribution"],
        "orientations": report["orientation_distribution"],
        "codecs": report["codec_distribution"],
        "dark_candidates": report["dark_candidates_luma_lt_45"],
        "dim_candidates": report["dim_candidates_luma_45_75"],
    }, indent=2), flush=True)
    return report


if __name__ == "__main__":
    audit_and_extract()
