"""Master Phase 2 Orchestrator:
  1. Runs actual Google LiteRT YOLO26n (320, 416, 640 + low-light experiments).
  2. Executes the ACTUAL SmartVision Kotlin pipeline via Gradle Robolectric
     (`PipelineReplayHarnessTest`: DetectionPostprocessor -> ByteTracker ->
     TofProcessor -> ObstacleAnalyzer (+ shadow 2D) -> HazardStateMachine ->
     AudioPriorityManager).
  3. Evaluates every run against official SANPO-Real panoptic GT with strict
     separation of VIDEO_ONLY vs EXTERNAL_PROXY_DEPTH vs physical NOT_MEASURED.
  4. Runs bounded dev-only tuning (`dev_tune` -> compare vs baseline on `dev_holdout`).
  5. Writes phase2_summary.json, phase2_tuning_ledger.json, and PHASE2_REPORT.html.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

from phase2_evaluator import evaluate_trace
from run_litert_inference import run_model


def repo_paths() -> tuple[Path, Path, Path, Path]:
    repo_root = Path(__file__).resolve().parents[2]
    seq_root = repo_root / "validation" / "data" / "sanpo_sequences"
    models_dir = repo_root / "app" / "src" / "main" / "assets" / "models"
    out_dir = repo_root / "validation" / "runs" / "phase2"
    out_dir.mkdir(parents=True, exist_ok=True)
    return repo_root, seq_root, models_dir, out_dir


def run_kotlin_replay_batch(repo_root: Path, job_file: Path) -> None:
    import os
    env = dict(os.environ)
    for jdk in (
        r"C:\Program Files\Java\jdk-23",
        r"C:\Program Files\Android\Android Studio\jbr",
    ):
        if Path(jdk, "bin", "java.exe").exists() and Path(jdk, "lib", "jvm.cfg").exists():
            env["JAVA_HOME"] = jdk
            env["PATH"] = f"{jdk}\\bin;{env.get('PATH', '')}"
            break
    env["SV_REPLAY_JOB"] = str(job_file.resolve())
    gradlew = repo_root / "gradlew.bat"
    cmd = [
        str(gradlew),
        ":app:testDebugUnitTest",
        "--tests",
        "com.smartvision.app.replay.PipelineReplayHarnessTest",
        "--info",
        "--offline",
        "--no-daemon",
    ]
    print(f"[KOTLIN] Executing: {' '.join(cmd)}", flush=True)
    t0 = time.time()
    proc = subprocess.run(cmd, cwd=str(repo_root), env=env, capture_output=True, text=True)
    dt = time.time() - t0
    if proc.returncode != 0:
        print("[KOTLIN STDOUT TAIL]", proc.stdout[-2000:], flush=True)
        print("[KOTLIN STDERR TAIL]", proc.stderr[-2000:], flush=True)
        raise RuntimeError(f"Kotlin replay harness failed with exit {proc.returncode}")
    # Print replay lines
    for line in proc.stdout.splitlines():
        if "[REPLAY OK]" in line:
            print(line, flush=True)
    print(f"[KOTLIN] Completed batch in {dt:.1f}s", flush=True)


def build_html_report(summary: dict[str, Any], out_html: Path) -> None:
    runs = summary["runs"]
    rows = "\n".join(
        f"<tr><td><b>{r['config_id']}</b></td><td>{r['mode']}</td><td>{r['partition']}</td>"
        f"<td>{r['resolution']}</td><td>{r['low_light_mode']}</td><td>{r['total_frames']}</td>"
        f"<td>{r['detection']['precision']}</td><td>{r['detection']['recall']}</td>"
        f"<td>{r['detection']['f1']}</td><td>{r['detection']['map50_aligned']}</td>"
        f"<td>{r['tracking']['id_switches']}</td><td>{r['guidance']['audio_emitted_count']}</td>"
        f"<td>{r['guidance']['repeated_noncritical']}</td><td>{r['guidance']['false_stops']}</td>"
        f"<td>{r['guidance']['unsupported_claims_count']}</td>"
        f"<td>{r['latency']['inference_p50_ms_desktop']} / {r['latency']['inference_p95_ms_desktop']}</td>"
        f"<td>{r['latency']['kotlin_pipeline_p50_ms_jvm']}</td></tr>"
        for r in runs
    )
    tuning_html = ""
    if summary.get("tuning"):
        t = summary["tuning"]
        trows = "\n".join(
            f"<tr><td>{x['config_id']}</td><td>{x['verdict']}</td><td>{', '.join(x['veto_reasons']) or 'none'}</td>"
            f"<td>{x['dev_tune_f1']}</td><td>{x['dev_tune_map50']}</td><td>{x['dev_tune_id_switches']}</td>"
            f"<td>{x['dev_tune_false_stops']}</td><td>{x['dev_tune_repeats']}</td></tr>"
            for x in t["ledger"]
        )
        tuning_html = f"""
        <h2>Bounded Dev-Only Tuning Ledger (NO Auto-Promotion)</h2>
        <p>Best qualifying experimental candidate: <b>{t.get('best_candidate_id') or 'NONE'}</b></p>
        <table><thead><tr><th>Candidate</th><th>Verdict</th><th>Veto Reasons</th><th>F1</th><th>mAP@0.5</th><th>ID Sw</th><th>False Stop</th><th>Repeats</th></tr></thead>
        <tbody>{trows}</tbody></table>
        """

    html = f"""<!doctype html><html lang="en"><head><meta charset="utf-8"/>
<title>SmartVision Phase 2 Validation Report</title>
<style>
body{{font-family:system-ui,Segoe UI,sans-serif;background:#0f172a;color:#f8fafc;margin:20px;line-height:1.45}}
table{{border-collapse:collapse;width:100%;font-size:13px;margin:12px 0}}
th,td{{border:1px solid #334155;padding:6px 8px;text-align:left}}
th{{background:#020617;color:#38bdf8}}
.note{{background:#1e293b;border-left:4px solid #f59e0b;padding:10px;border-radius:4px}}
</style></head><body>
<h1>SmartVision Validation Phase 2 — Real YOLO26n + Kotlin Pipeline Report</h1>
<div class="note">
<b>Evidence Boundaries:</b> All runs below use Google SANPO-Real official <code>train</code> split ONLY (CC BY 4.0; official <code>test</code> and SmartVision <code>sealed</code> untouched).
<code>EXTERNAL_PROXY_DEPTH</code> uses stereo proxy depth maps, NOT physical VL53L5CX ToF.
Physical SmartVision glasses metrics (ESP32, VL53L5CX, LSM6DS0, Vivo phone, earbuds) remain <b>NOT_MEASURED</b>.
</div>
<p><b>Sessions:</b> {summary['session_count']} | <b>Unique frames:</b> {summary['unique_frames']} | <b>Total YOLO inferences:</b> {summary['total_yolo_inferences']}</p>
<h2>Run Comparison</h2>
<table><thead><tr>
<th>Config</th><th>Mode</th><th>Split</th><th>Res</th><th>Low-Light</th><th>Frames</th>
<th>Prec</th><th>Rec</th><th>F1</th><th>mAP@0.5</th><th>ID Sw</th>
<th>Spoken</th><th>Repeats</th><th>False Stop</th><th>Unsupp.</th>
<th>YOLO p50/p95 ms</th><th>Kotlin p50 ms</th>
</tr></thead><tbody>{rows}</tbody></table>
{tuning_html}
<p>Interactive Video Replay Dashboard: run <code>validation\\start_dashboard.bat</code> and open <code>http://127.0.0.1:8765/</code>.</p>
</body></html>"""
    out_html.write_text(html, encoding="utf-8")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--skip-yolo", action="store_true", help="Reuse existing raw_yolo_*.jsonl files")
    ap.add_argument("--skip-kotlin", action="store_true", help="Reuse existing trace_*.jsonl files")
    args = ap.parse_args()

    repo_root, seq_root, models_dir, out_dir = repo_paths()
    manifest = json.loads((seq_root / "manifest.json").read_text(encoding="utf-8"))
    labels_path = repo_root / "app" / "src" / "main" / "assets" / "labels" / "coco_labels.txt"

    # Step 1: Real LiteRT YOLO26n inference runs
    raw_specs = [
        ("yolo320_none", 320, "none"),
        ("yolo416_none", 416, "none"),
        ("yolo640_none", 640, "none"),
        ("yolo320_adaptive_gain", 320, "adaptive_gain"),
        ("yolo320_clahe", 320, "clahe"),
    ]
    raw_files: dict[str, Path] = {}
    yolo_stats: dict[str, dict[str, Any]] = {}
    total_yolo_inferences = 0

    for key, res, ll in raw_specs:
        p = out_dir / f"raw_{key}.jsonl"
        raw_files[key] = p
        if args.skip_yolo and p.exists():
            cnt = sum(1 for ln in p.open("r", encoding="utf-8") if ln.strip())
            total_yolo_inferences += cnt
            print(f"[SKIP YOLO] {key} ({cnt} frames)", flush=True)
            continue
        st = run_model(
            seq_root=seq_root,
            models_dir=models_dir,
            resolution=res,
            out_path=p,
            low_light_mode=ll,
            min_raw_conf=0.05,
        )
        yolo_stats[key] = st
        total_yolo_inferences += st["total_frames"]

    # Step 2: Real Kotlin pipeline replay configurations
    configs: list[dict[str, Any]] = [
        # Baselines (exact production defaults!)
        {"config_id": "base_320_video", "raw": "yolo320_none", "mode": "VIDEO_ONLY", "conf_threshold": 0.45},
        {"config_id": "base_320_proxy", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45},
        {"config_id": "base_416_video", "raw": "yolo416_none", "mode": "VIDEO_ONLY", "conf_threshold": 0.45},
        {"config_id": "base_416_proxy", "raw": "yolo416_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45},
        {"config_id": "base_640_video", "raw": "yolo640_none", "mode": "VIDEO_ONLY", "conf_threshold": 0.45},
        {"config_id": "base_640_proxy", "raw": "yolo640_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45},
        # Bounded tuning candidates (evaluated strictly on dev_tune; holdout checked after!)
        {"config_id": "cand_320_ll_gain", "raw": "yolo320_adaptive_gain", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45},
        {"config_id": "cand_320_ll_clahe", "raw": "yolo320_clahe", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45},
        {"config_id": "cand_320_conf30", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.30},
        {"config_id": "cand_320_conf35", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.35},
        {"config_id": "cand_320_conf55", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.55},
        {"config_id": "cand_320_trk_sticky", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45, "tracker_iou": 0.18, "tracker_max_lost": 15, "tracker_low": 0.18},
        {"config_id": "cand_320_trk_strict", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45, "tracker_iou": 0.35, "tracker_max_lost": 8},
        {"config_id": "cand_320_mem_calm", "raw": "yolo320_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.45, "match_window_ms": 6000, "distance_jitter_band_mm": 450, "clear_frames_required": 5},
        {"config_id": "cand_416_conf35", "raw": "yolo416_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.35, "tracker_iou": 0.20, "tracker_max_lost": 15},
        {"config_id": "cand_640_conf35_calm", "raw": "yolo640_none", "mode": "EXTERNAL_PROXY_DEPTH", "conf_threshold": 0.35, "tracker_iou": 0.20, "tracker_max_lost": 15, "match_window_ms": 6000, "distance_jitter_band_mm": 450},
    ]

    job_runs = []
    for cfg in configs:
        out_trace = out_dir / f"trace_{cfg['config_id']}.jsonl"
        entry = dict(cfg)
        entry["input_jsonl"] = str(raw_files[cfg["raw"]].resolve())
        entry["output_jsonl"] = str(out_trace.resolve())
        del entry["raw"]
        job_runs.append(entry)

    job_file = out_dir / "replay_job.json"
    job_file.write_text(json.dumps({"labels_path": str(labels_path.resolve()), "runs": job_runs}, indent=2), encoding="utf-8")

    if not args.skip_kotlin:
        run_kotlin_replay_batch(repo_root, job_file)

    # Step 3: Evaluate every config cleanly
    evaluated_runs: list[dict[str, Any]] = []
    tuning_ledger: list[dict[str, Any]] = []
    best_cand = None
    best_key = None

    for cfg in configs:
        out_trace = out_dir / f"trace_{cfg['config_id']}.jsonl"
        conf_floor = float(cfg.get("conf_threshold", 0.45))
        res_all = evaluate_trace(out_trace, seq_root, iou_thresh=0.35, partition_filter=None, conf_eval_floor=conf_floor)
        evaluated_runs.append(res_all)

        # Evaluate dev_tune for tuning ledger (never tune on dev_holdout!)
        if cfg["mode"] == "EXTERNAL_PROXY_DEPTH":
            res_tune = evaluate_trace(out_trace, seq_root, iou_thresh=0.35, partition_filter="dev_tune", conf_eval_floor=conf_floor)
            res_hold = evaluate_trace(out_trace, seq_root, iou_thresh=0.35, partition_filter="dev_holdout", conf_eval_floor=conf_floor)
            veto_reasons = []
            if res_tune["guidance"]["unsupported_claims_count"] > 0:
                veto_reasons.append("unsupported_claim")
            if isinstance(res_tune["guidance"]["false_stops"], int) and res_tune["guidance"]["false_stops"] > 0:
                veto_reasons.append("false_stop")
            f1 = res_tune["detection"]["f1"] if isinstance(res_tune["detection"]["f1"], (int, float)) else 0.0
            map50 = res_tune["detection"]["map50_aligned"] if isinstance(res_tune["detection"]["map50_aligned"], (int, float)) else 0.0
            id_sw = res_tune["tracking"]["id_switches"]
            rep = res_tune["guidance"]["repeated_noncritical"]
            fs = res_tune["guidance"]["false_stops"] if isinstance(res_tune["guidance"]["false_stops"], int) else 0
            qualified = len(veto_reasons) == 0
            rank_key = (-f1, -map50, rep, id_sw, res_tune["latency"]["inference_p95_ms_desktop"])
            verdict = "VETOED" if not qualified else "EVALUATED"
            if qualified and not cfg["config_id"].startswith("base_") and (best_key is None or rank_key < best_key):
                best_key = rank_key
                best_cand = cfg["config_id"]
            tuning_ledger.append({
                "config_id": cfg["config_id"],
                "params": {k: v for k, v in cfg.items() if k not in ("config_id", "mode")},
                "qualified": qualified,
                "veto_reasons": veto_reasons,
                "verdict": verdict,
                "dev_tune_f1": f1,
                "dev_tune_map50": map50,
                "dev_tune_id_switches": id_sw,
                "dev_tune_false_stops": fs,
                "dev_tune_repeats": rep,
                "dev_tune_unsupported": res_tune["guidance"]["unsupported_claims_count"],
                "dev_holdout_f1": res_hold["detection"]["f1"] if "detection" in res_hold else "NOT_MEASURED",
                "dev_holdout_map50": res_hold["detection"]["map50_aligned"] if "detection" in res_hold else "NOT_MEASURED",
                "dev_holdout_id_switches": res_hold["tracking"]["id_switches"] if "tracking" in res_hold else "NOT_MEASURED",
            })

    for row in tuning_ledger:
        if row["config_id"] == best_cand:
            row["verdict"] = "BEST_EXPERIMENTAL_DEV_TUNE"

    summary = {
        "session_count": manifest["session_count"],
        "unique_frames": manifest["total_frames"],
        "total_gt_instances": manifest["total_gt_instances"],
        "disk_bytes": manifest["disk_bytes"],
        "total_yolo_inferences": total_yolo_inferences,
        "official_split": "train_only_zero_test_overlap",
        "yolo_model_stats": yolo_stats,
        "runs": evaluated_runs,
        "tuning": {
            "promotion_status": "EXPERIMENTAL_ONLY_NO_AUTO_PROMOTION",
            "best_candidate_id": best_cand,
            "ledger": tuning_ledger,
        },
        "physical_glasses_metrics": {
            "on_time_critical_recall": "NOT_MEASURED",
            "wrong_side_urgent_rate": "NOT_MEASURED",
            "end_to_audible_p95_ms": "NOT_MEASURED",
            "false_stops_per_hour": "NOT_MEASURED",
        },
    }
    (out_dir / "phase2_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    (out_dir / "phase2_tuning_ledger.json").write_text(json.dumps(summary["tuning"], indent=2), encoding="utf-8")
    build_html_report(summary, out_dir / "PHASE2_REPORT.html")

    print("\n=== PHASE 2 COMPLETE ===", flush=True)
    for r in evaluated_runs:
        print(
            f"  {r['config_id']:22s} | {r['mode']:20s} | F1={str(r['detection']['f1']):6s} "
            f"| mAP50={str(r['detection']['map50_aligned']):6s} | IDsw={r['tracking']['id_switches']:3d} "
            f"| spoke={r['guidance']['audio_emitted_count']:3d} | rep={r['guidance']['repeated_noncritical']:2d} "
            f"| fs={str(r['guidance']['false_stops']):12s} | unsup={r['guidance']['unsupported_claims_count']}",
            flush=True,
        )
    print(f"Best experimental candidate (dev_tune, NO auto-promotion): {best_cand}", flush=True)


if __name__ == "__main__":
    main()
