"""Batch validation runner: executes deterministic fixture scoring + local SANPO-Real smoke inspection.

Separates evidence strictly by mode: SCRIPTED_FIXTURE vs VIDEO_ONLY / EXTERNAL_PROXY.
Never accesses sealed splits unless explicitly invoked through evaluate_locked.bat.
"""

from __future__ import annotations

import csv
import gzip
import hashlib
import json
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import cv2
import numpy as np

from .scorer import (
    detect_split_leakage,
    exact_one_sided_95_lower_bound,
    percentile_or_not_measured,
    score_fixture_suite,
    validate_no_future_leakage,
)


def inspect_sanpo_session(session_dir: Path) -> dict[str, Any]:
    """Reads one local SANPO-Real training session and extracts honest frame + proxy-depth stats."""
    sid = session_dir.name
    desc_path = session_dir / "description.json"
    poses_path = session_dir / "camera_head" / "camera_poses.csv"
    frames_dir = session_dir / "camera_head" / "left" / "video_frames"
    depths_dir = session_dir / "camera_head" / "left" / "depth_maps"

    desc = json.loads(desc_path.read_text(encoding="utf-8")) if desc_path.exists() else {}
    frame_paths = sorted(frames_dir.glob("*.png")) if frames_dir.exists() else []
    depth_paths = sorted(depths_dir.glob("*.float16.gz")) if depths_dir.exists() else []

    frame_stats = []
    decode_ms_list = []
    for fp in frame_paths:
        t0 = cv2.getTickCount()
        img = cv2.imread(str(fp))
        dt_ms = (cv2.getTickCount() - t0) * 1000.0 / cv2.getTickFrequency()
        decode_ms_list.append(dt_ms)
        if img is None:
            frame_stats.append({"frame": fp.name, "error": "decode_failed"})
            continue
        gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
        mean_luma = float(np.mean(gray))
        blur_var = float(cv2.Laplacian(gray, cv2.CV_64F).var())
        frame_stats.append({
            "frame": fp.name,
            "width": int(img.shape[1]),
            "height": int(img.shape[0]),
            "mean_luma": round(mean_luma, 2),
            "laplacian_blur_var": round(blur_var, 2),
            "low_light_flag": mean_luma < 60.0,
            "decode_ms_desktop": round(dt_ms, 2),
        })

    # Inspect matching proxy depth shape & valid range without treating resize as real VL53L5CX
    proxy_depth_stats = []
    for dp in depth_paths:
        raw = gzip.decompress(dp.read_bytes())
        arr = np.frombuffer(raw, dtype=np.float16)
        finite = arr[np.isfinite(arr) & (arr > 0)]
        proxy_depth_stats.append({
            "file": dp.name,
            "element_count": int(arr.size),
            "finite_positive_count": int(finite.size),
            "min_m_proxy": round(float(np.min(finite)), 3) if finite.size else None,
            "median_m_proxy": round(float(np.median(finite)), 3) if finite.size else None,
            "max_m_proxy": round(float(np.max(finite)), 3) if finite.size else None,
            "note": "EXTERNAL_PROXY depth map — NOT physical VL53L5CX ToF",
        })

    pose_rows = 0
    if poses_path.exists():
        pose_rows = max(0, sum(1 for _ in poses_path.open("r", encoding="utf-8")) - 1)

    return {
        "session_id": sid,
        "dataset": "SANPO_REAL",
        "mode": "EXTERNAL_PROXY",
        "official_split": "train_development",
        "metadata": desc.get("session_video_metadata", {}),
        "frame_count": len(frame_paths),
        "depth_map_count": len(depth_paths),
        "pose_rows": pose_rows,
        "decode_ms_p50_desktop": percentile_or_not_measured(decode_ms_list, 50),
        "decode_ms_p95_desktop": percentile_or_not_measured(decode_ms_list, 95),
        "frames": frame_stats,
        "proxy_depths": proxy_depth_stats,
    }


def render_html_report(summary: dict[str, Any], dst: Path) -> None:
    fix = summary["fixture_suite"]
    sanpo_rows = "".join(
        f"<tr><td>{s['session_id']}</td><td>{s['mode']}</td><td>{s['frame_count']}</td>"
        f"<td>{s['depth_map_count']}</td><td>{s['pose_rows']}</td>"
        f"<td>{s['decode_ms_p50_desktop']} / {s['decode_ms_p95_desktop']} ms</td></tr>"
        for s in summary.get("sanpo_sessions", [])
    )
    case_rows = "".join(
        f"<tr><td>{c['case_id']}</td><td>{'PASS' if c['passed'] else 'FAIL'}</td>"
        f"<td>{c['actual']['on_time']}</td><td>{c['actual']['late']}</td>"
        f"<td>{c['actual']['wrong_side']}</td><td>{c['actual']['duplicate_count']}</td>"
        f"<td>{c['actual']['unsupported_range']}</td></tr>"
        for c in fix["cases"]
    )
    html = f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>SmartVision Validation Report — {summary['run_id']}</title>
<style>
  body {{ font-family: system-ui, sans-serif; margin: 24px; color: #111; max-width: 1100px; }}
  table {{ border-collapse: collapse; width: 100%; margin: 12px 0; }}
  th, td {{ border: 1px solid #ccc; padding: 6px 10px; text-align: left; font-size: 14px; }}
  th {{ background: #f2f4f7; }}
  .badge {{ display: inline-block; padding: 2px 8px; border-radius: 4px; background: #e8eef7; font-weight: 600; }}
</style>
</head>
<body>
<h1>SmartVision Validation Report</h1>
<p><strong>Run ID:</strong> {summary['run_id']} | <strong>Generated:</strong> {summary['generated_at_utc']} |
<span class="badge">PHYSICAL GLASSES PERFORMANCE: NOT_MEASURED</span></p>
<h2>1. Scripted Scorer Fixture Suite (scoring_cases.json)</h2>
<p>Passed <strong>{fix['passed']}/{fix['total']}</strong> (mode: SCRIPTED_FIXTURE — not real video or hardware).</p>
<table>
  <tr><th>Case</th><th>Result</th><th>On-Time</th><th>Late</th><th>Wrong Side</th><th>Duplicates</th><th>Unsupported Range</th></tr>
  {case_rows}
</table>
<h2>2. Google SANPO-Real Smoke Test (CC BY 4.0, Official Train Split)</h2>
<p>Sessions inspected: <strong>{len(summary.get('sanpo_sessions', []))}</strong> (no raw images embedded; desktop timings do not establish phone latency).</p>
<table>
  <tr><th>Session ID</th><th>Mode</th><th>Frames</th><th>Depth Maps</th><th>Pose Rows</th><th>Desktop Decode p50 / p95</th></tr>
  {sanpo_rows or '<tr><td colspan="6">No local SANPO sessions imported yet.</td></tr>'}
</table>
<h2>3. Evidence Separation & Next Gate</h2>
<ul>
  <li><strong>SCRIPTED_FIXTURE:</strong> Verified scorer contracts only.</li>
  <li><strong>EXTERNAL_PROXY (SANPO-Real):</strong> Verified file integrity, frame luma/blur, and depth proxy arrays — NOT physical VL53L5CX ToF or wearable performance.</li>
  <li><strong>Physical SmartVision Hardware:</strong> NOT_MEASURED (requires vivo phone + ESP32-S3 + earbuds bench runs).</li>
</ul>
</body></html>
"""
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_text(html, encoding="utf-8")


def run_batch(repo_root: Path) -> Path:
    run_id = datetime.now(timezone.utc).strftime("run_%Y%m%dT%H%M%SZ")
    out_dir = repo_root / "validation" / "runs" / run_id
    out_dir.mkdir(parents=True, exist_ok=True)

    scoring_path = repo_root / "SmartVision_Validation_Start" / "scoring_cases.json"
    fixture_res = score_fixture_suite(scoring_path)

    plan_path = repo_root / "validation" / "plan" / "recording_plan.csv"
    if not plan_path.exists():
        plan_path = repo_root / "SmartVision_Validation_Start" / "recording_plan.csv"
    with plan_path.open("r", encoding="utf-8") as f:
        plan_rows = list(csv.DictReader(f))
    leakage_errors = detect_split_leakage(plan_rows)

    sanpo_root = repo_root / "validation" / "data" / "sanpo_real"
    sanpo_sessions = []
    if sanpo_root.exists():
        for child in sorted(sanpo_root.iterdir()):
            if child.is_dir():
                sanpo_sessions.append(inspect_sanpo_session(child))

    summary = {
        "run_id": run_id,
        "generated_at_utc": datetime.now(timezone.utc).isoformat(),
        "split_leakage_errors": leakage_errors,
        "fixture_suite": fixture_res,
        "sanpo_sessions": sanpo_sessions,
        "physical_glasses_metrics": {
            "on_time_critical_recall": "NOT_MEASURED",
            "wrong_side_urgent_rate": "NOT_MEASURED",
            "end_to_audible_p95_ms": "NOT_MEASURED",
            "false_stops_per_hour": "NOT_MEASURED",
        },
        "decision_stage": "VIDEO_PILOT" if sanpo_sessions else "TOOLING_ONLY",
        "binomial_note": {
            "example_50_of_50_lower_95": exact_one_sided_95_lower_bound(50, 50),
            "note": "Illustrative for independent binary events only; clustered frames are NOT independent.",
        },
    }
    (out_dir / "metrics.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    render_html_report(summary, out_dir / "report.html")

    # Export latest pointer for dashboard
    latest_ptr = repo_root / "validation" / "runs" / "latest_metrics.json"
    latest_ptr.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(f"Batch validation complete: {out_dir}")
    print(f"  Fixtures: {fixture_res['passed']}/{fixture_res['total']} PASS")
    print(f"  SANPO-Real sessions inspected: {len(sanpo_sessions)}")
    print(f"  Split leakage errors: {len(leakage_errors)}")
    return out_dir


if __name__ == "__main__":
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[2]
    run_batch(root)
