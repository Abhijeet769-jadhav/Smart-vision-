"""Phase 2/3 Evaluator: scores REAL Kotlin replay traces against official SANPO-Real panoptic GT.

Strictly separates:
  - VIDEO_ONLY (real YOLO26n + Kotlin tracker/analyzer/state machine, NO depth/IMU)
  - EXTERNAL_PROXY_DEPTH (real YOLO26n + SANPO stereo proxy 8x8 depth & pose yaw rate)
  - Physical SmartVision hardware metrics remain NOT_MEASURED.

Never mixes `dev_tune` with `dev_holdout`, and refuses any `test` or `sealed` session.
"""

from __future__ import annotations

import json
import math
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

import numpy as np

from sanpo_sequence_importer import COCO_ALIGNED_SANPO, SANPO_TO_COCO

RISK_LEVELS = ["NONE", "AWARENESS", "WARNING", "CRITICAL"]
DIRECTIONS = ["LEFT", "CENTRE", "RIGHT"]


def box_iou(a: list[float], b: list[float]) -> float:
    ix1 = max(a[0], b[0])
    iy1 = max(a[1], b[1])
    ix2 = min(a[2], b[2])
    iy2 = min(a[3], b[3])
    iw = max(0.0, ix2 - ix1)
    ih = max(0.0, iy2 - iy1)
    inter = iw * ih
    if inter <= 0.0:
        return 0.0
    aa = max(0.0, a[2] - a[0]) * max(0.0, a[3] - a[1])
    ab = max(0.0, b[2] - b[0]) * max(0.0, b[3] - b[1])
    union = aa + ab - inter
    return inter / union if union > 0.0 else 0.0


def wilson_ci(k: int, n: int, z: float = 1.959964) -> tuple[float | None, float | None]:
    if n <= 0:
        return (None, None)
    p = k / n
    denom = 1.0 + z * z / n
    center = (p + z * z / (2.0 * n)) / denom
    half = z * math.sqrt((p * (1.0 - p) + z * z / (4.0 * n)) / n) / denom
    return (round(max(0.0, center - half), 4), round(min(1.0, center + half), 4))


def exact_binomial_lower_95(k: int, n: int) -> float | None:
    if n <= 0:
        return None
    if k <= 0:
        return 0.0
    # Beta(k, n-k+1) quantile at alpha=0.05 via binary search using regularized beta via scipy if available
    try:
        from scipy.stats import beta as beta_dist

        return round(float(beta_dist.ppf(0.05, k, n - k + 1)), 4)
    except Exception:
        return round(float(0.05 ** (1.0 / n)) if k == n else wilson_ci(k, n)[0] or 0.0, 4)


def compute_ap_50(pred_records: list[tuple[float, int]], total_gt: int) -> float | None:
    """Compute VOC-style interpolated AP@0.5 across all detections sorted by descending confidence."""
    if total_gt <= 0:
        return None
    if not pred_records:
        return 0.0
    pred_records.sort(key=lambda x: -x[0])
    tp = np.cumsum([x[1] for x in pred_records])
    fp = np.cumsum([1 - x[1] for x in pred_records])
    rec = tp / float(total_gt)
    prec = tp / np.maximum(tp + fp, 1.0)
    # Envelope
    mrec = np.concatenate(([0.0], rec, [1.0]))
    mpre = np.concatenate(([0.0], prec, [0.0]))
    for i in range(mpre.size - 1, 0, -1):
        mpre[i - 1] = max(mpre[i - 1], mpre[i])
    idx = np.where(mrec[1:] != mrec[:-1])[0]
    ap = float(np.sum((mrec[idx + 1] - mrec[idx]) * mpre[idx + 1]))
    return round(ap, 4)


def expected_proxy_risk(gt_instances: list[dict[str, Any]], tof_min_mm_proxy: int | None) -> tuple[str, dict[str, Any] | None]:
    """Derive reference risk from SANPO proxy depth strictly for EXTERNAL_PROXY_DEPTH comparison."""
    nearest_m = None
    nearest_gt = None
    for g in gt_instances:
        d = g.get("p10_depth_m_proxy")
        if d is not None and (nearest_m is None or d < nearest_m):
            nearest_m = d
            nearest_gt = g
    tof_m = (tof_min_mm_proxy / 1000.0) if tof_min_mm_proxy is not None else None
    eff_m = min([x for x in (nearest_m, tof_m) if x is not None], default=None)
    if eff_m is None:
        return "NONE", nearest_gt
    if eff_m < 0.50:
        return "CRITICAL", nearest_gt
    if eff_m < 1.00:
        return "WARNING", nearest_gt
    if eff_m < 2.00:
        return "AWARENESS", nearest_gt
    return "NONE", nearest_gt


def check_unsupported_claim(msg: str | None, distance_reliable: bool) -> list[str]:
    if not msg:
        return []
    low = msg.lower()
    issues = []
    if "path is clear" in low or "path is safe" in low or "all clear" in low or "safe to walk" in low:
        issues.append("claimed_safe_or_clear")
    if "metres" in low and not distance_reliable:
        issues.append("numeric_distance_without_reliable_flag")
    return issues


def evaluate_trace(
    trace_jsonl: Path,
    seq_root: Path,
    iou_thresh: float = 0.35,
    partition_filter: str | None = None,
    conf_eval_floor: float = 0.45,
) -> dict[str, Any]:
    # Load GT sessions
    gt_cache: dict[str, dict[int, dict[str, Any]]] = {}
    session_meta: dict[str, dict[str, Any]] = {}
    for sdir in sorted(seq_root.iterdir()):
        if not sdir.is_dir():
            continue
        sd = sdir / "session_data.json"
        if not sd.exists():
            continue
        data = json.loads(sd.read_text(encoding="utf-8"))
        if data.get("official_split") != "train":
            raise RuntimeError(f"SPLIT ISOLATION VIOLATION: {data.get('session_id')} split={data.get('official_split')}")
        session_meta[data["session_id"]] = data
        gt_cache[data["session_id"]] = {f["frame_idx"]: f for f in data["frames"]}

    rows: list[dict[str, Any]] = []
    with trace_jsonl.open("r", encoding="utf-8") as fh:
        for line in fh:
            if not line.strip():
                continue
            r = json.loads(line)
            if r.get("official_split") != "train":
                raise RuntimeError(f"TRACE SPLIT VIOLATION: {r.get('session_id')}")
            if partition_filter and r.get("dev_partition") != partition_filter:
                continue
            rows.append(r)

    if not rows:
        return {"error": "No trace rows matched filter", "frames": 0}

    config_id = rows[0]["config_id"]
    mode = rows[0]["mode"]
    resolution = rows[0]["resolution"]
    low_light_mode = rows[0].get("low_light_mode", "none")

    # Counters
    tp = fp = fn = 0
    tp_low = fp_low = fn_low = 0
    total_gt_aligned = 0
    total_gt_unaligned = 0
    blindspot_counts: Counter[str] = Counter()
    class_confusion: dict[str, Counter[str]] = defaultdict(Counter)
    dir_confusion: dict[str, Counter[str]] = defaultdict(Counter)
    risk_confusion: dict[str, Counter[str]] = defaultdict(Counter)
    suppression_counts: Counter[str] = Counter()
    per_class_ap_records: dict[str, list[tuple[float, int]]] = defaultdict(list)
    per_class_gt: Counter[str] = Counter()
    all_ap_records: list[tuple[float, int]] = []

    # Tracking
    gt_last_track: dict[tuple[str, str], int] = {}
    gt_track_seen_frames: dict[tuple[str, str], int] = defaultdict(int)
    id_switches = 0
    track_matches = 0

    # Audio & guidance
    emitted_count = 0
    false_stops = 0
    repeated_noncritical = 0
    seen_noncrit_keys: set[tuple[str, str]] = set()
    unsupported_claims: list[dict[str, Any]] = []
    shadow_total_dets = 0
    shadow_matched_total = 0

    # Hazard episode latency tracking
    episode_first_ts: dict[str, int] = {}
    episode_first_alert_ts: dict[str, int] = {}
    episode_level: dict[str, str] = {}
    last_risk_by_session: dict[str, str] = {}

    # Latency lists
    inf_lat: list[float] = []
    pipe_lat: list[float] = []

    # Failure log
    failures: list[dict[str, Any]] = []
    sessions_seen: set[str] = set()
    low_light_frames = 0

    # Per-frame annotated playback summaries for dashboard
    per_session_events: dict[str, list[dict[str, Any]]] = defaultdict(list)

    for r in rows:
        sid = r["session_id"]
        fidx = r["frame_idx"]
        ts = r["timestamp_ms"]
        sessions_seen.add(sid)
        gt_fr = gt_cache[sid][fidx]
        gt_all = gt_fr["gt_instances"]
        is_low = bool(gt_fr.get("low_light", False))
        if is_low:
            low_light_frames += 1

        inf_lat.append(float(r.get("inference_ms_desktop", 0.0)))
        pipe_lat.append(float(r.get("pipeline_ms_jvm", 0.0)))

        # Separate COCO-aligned vs taxonomy blind-spot GT
        gt_aligned = [g for g in gt_all if g["coco_aligned"]]
        gt_blind = [g for g in gt_all if not g["coco_aligned"]]
        total_gt_aligned += len(gt_aligned)
        total_gt_unaligned += len(gt_blind)
        for gb in gt_blind:
            blindspot_counts[gb["label"]] += 1

        dets = [d for d in r.get("detections", []) if d["conf"] >= conf_eval_floor]
        dets_sorted = sorted(dets, key=lambda d: -d["conf"])

        if r.get("shadow_note") is not None:
            shadow_total_dets += len(r.get("detections", []))
            shadow_matched_total += int(r.get("shadow_matched", 0))

        # Track per-class GT totals
        for g in gt_aligned:
            per_class_gt[g["label"]] += 1

        # Greedy 1-to-1 matching (class-compatible first)
        matched_gt: set[int] = set()
        frame_missed_gt: list[dict[str, Any]] = []
        frame_wrong_dir: list[dict[str, Any]] = []
        for d in dets_sorted:
            dbox = d["box"]
            dlab = d["label"]
            best_gidx = -1
            best_iou = iou_thresh
            best_class_ok = False
            for gi, g in enumerate(gt_aligned):
                if gi in matched_gt:
                    continue
                ov = box_iou(dbox, g["box"])
                if ov < iou_thresh:
                    continue
                class_ok = dlab in SANPO_TO_COCO.get(g["label"], set())
                if (class_ok and not best_class_ok) or (class_ok == best_class_ok and ov > best_iou):
                    best_iou = ov
                    best_gidx = gi
                    best_class_ok = class_ok

            if best_gidx >= 0 and best_class_ok:
                matched_gt.add(best_gidx)
                g = gt_aligned[best_gidx]
                tp += 1
                if is_low:
                    tp_low += 1
                class_confusion[g["label"]][dlab] += 1
                dir_confusion[g["direction"]][d["direction"]] += 1
                if g["direction"] != d["direction"]:
                    frame_wrong_dir.append({"gt": g["label"], "gt_dir": g["direction"], "pred_dir": d["direction"], "iou": round(best_iou, 2)})
                all_ap_records.append((d["conf"], 1))
                per_class_ap_records[g["label"]].append((d["conf"], 1))

                # Tracking ID switch check against official SANPO panoptic instance_id
                tid = d.get("track_id")
                if tid is not None:
                    tkey = (sid, g["track_key"])
                    gt_track_seen_frames[tkey] += 1
                    track_matches += 1
                    if tkey in gt_last_track and gt_last_track[tkey] != tid:
                        id_switches += 1
                        failures.append({
                            "type": "ID_SWITCH",
                            "severity": "MEDIUM",
                            "session_id": sid,
                            "frame_idx": fidx,
                            "timestamp_ms": ts,
                            "frame_file": r["frame_file"],
                            "detail": f"{g['label']} ({g['track_key']}) switched track {gt_last_track[tkey]} -> {tid}",
                        })
                    gt_last_track[tkey] = tid
            else:
                fp += 1
                if is_low:
                    fp_low += 1
                all_ap_records.append((d["conf"], 0))
                if best_gidx >= 0 and not best_class_ok:
                    g_mis = gt_aligned[best_gidx]
                    class_confusion[g_mis["label"]][f"MISCLS:{dlab}"] += 1
                    per_class_ap_records[g_mis["label"]].append((d["conf"], 0))
                else:
                    class_confusion["BACKGROUND_FP"][dlab] += 1

        for gi, g in enumerate(gt_aligned):
            if gi not in matched_gt:
                fn += 1
                if is_low:
                    fn_low += 1
                class_confusion[g["label"]]["MISSED"] += 1
                dir_confusion[g["direction"]]["MISSED"] += 1
                frame_missed_gt.append({"label": g["label"], "dir": g["direction"], "depth_m": g.get("p10_depth_m_proxy")})
                if g.get("p10_depth_m_proxy") is not None and g["p10_depth_m_proxy"] < 2.5:
                    failures.append({
                        "type": "MISSED_CLOSE_OBSTACLE",
                        "severity": "HIGH" if g["p10_depth_m_proxy"] < 1.2 else "MEDIUM",
                        "session_id": sid,
                        "frame_idx": fidx,
                        "timestamp_ms": ts,
                        "frame_file": r["frame_file"],
                        "detail": f"Missed {g['label']} ({g['direction']}) at {g['p10_depth_m_proxy']} m proxy",
                    })

        # Hazard & audio evaluation
        hz = r.get("hazard")
        dec = r.get("decision")
        actual_risk = hz["risk_level"] if hz else "NONE"
        audio_emitted = bool(r.get("audio_emitted", False))
        audio_msg = r.get("audio_message")

        if dec and dec.get("suppression_reason"):
            suppression_counts[dec["suppression_reason"]] += 1

        if mode == "EXTERNAL_PROXY_DEPTH":
            exp_risk, exp_gt = expected_proxy_risk(gt_all, gt_fr.get("tof_min_mm_proxy"))
            risk_confusion[exp_risk][actual_risk] += 1

            # Track continuous episodes for alert latency
            prev_r = last_risk_by_session.get(sid, "NONE")
            if exp_risk in ("CRITICAL", "WARNING") and prev_r != exp_risk:
                ep_key = f"{sid}:{fidx}:{exp_risk}"
                episode_first_ts[ep_key] = ts
                episode_level[ep_key] = exp_risk
            last_risk_by_session[sid] = exp_risk

            if audio_emitted:
                for ek, ft in list(episode_first_ts.items()):
                    if ek.startswith(f"{sid}:") and ek not in episode_first_alert_ts and ts >= ft and (ts - ft) <= 2500:
                        episode_first_alert_ts[ek] = ts

            # False Stop check
            if audio_emitted and actual_risk == "CRITICAL":
                # Check if any GT or ToF proxy is actually close (< 0.8 m)
                tof_min = gt_fr.get("tof_min_mm_proxy")
                gt_min = exp_gt.get("p10_depth_m_proxy") if exp_gt else None
                close_real = (tof_min is not None and tof_min < 800) or (gt_min is not None and gt_min < 0.8)
                if not close_real:
                    false_stops += 1
                    failures.append({
                        "type": "FALSE_STOP",
                        "severity": "HIGH",
                        "session_id": sid,
                        "frame_idx": fidx,
                        "timestamp_ms": ts,
                        "frame_file": r["frame_file"],
                        "detail": f"Emitted CRITICAL '{audio_msg}' with no GT/proxy obstacle < 0.8 m",
                    })
        else:
            risk_confusion["VIDEO_ONLY"][actual_risk] += 1

        if audio_emitted:
            emitted_count += 1
            if hz:
                uc = check_unsupported_claim(audio_msg, bool(hz.get("distance_reliable", False)))
                if uc:
                    unsupported_claims.append({
                        "session_id": sid,
                        "frame_idx": fidx,
                        "timestamp_ms": ts,
                        "message": audio_msg,
                        "reasons": uc,
                    })
                if actual_risk != "CRITICAL":
                    rk = (sid, f"{hz.get('object_label')}|{hz.get('direction')}|{actual_risk}")
                    if rk in seen_noncrit_keys:
                        repeated_noncritical += 1
                        failures.append({
                            "type": "REPEATED_NONCRITICAL",
                            "severity": "LOW",
                            "session_id": sid,
                            "frame_idx": fidx,
                            "timestamp_ms": ts,
                            "frame_file": r["frame_file"],
                            "detail": f"Repeated '{audio_msg}'",
                        })
                    seen_noncrit_keys.add(rk)

        if frame_wrong_dir:
            failures.append({
                "type": "WRONG_SIDE",
                "severity": "MEDIUM",
                "session_id": sid,
                "frame_idx": fidx,
                "timestamp_ms": ts,
                "frame_file": r["frame_file"],
                "detail": str(frame_wrong_dir[0]),
            })

        # Compact per-frame marker for dashboard timeline
        per_session_events[sid].append({
            "frame_idx": fidx,
            "timestamp_ms": ts,
            "risk": actual_risk,
            "spoken": audio_msg,
            "missed": len(frame_missed_gt),
            "wrong_dir": len(frame_wrong_dir),
            "audio_emitted": audio_emitted,
        })

    # Aggregate metrics
    precision = tp / (tp + fp) if (tp + fp) > 0 else None
    recall = tp / (tp + fn) if (tp + fn) > 0 else None
    f1 = (2 * precision * recall / (precision + recall)) if (precision and recall and (precision + recall) > 0) else None
    prec_low = tp_low / (tp_low + fp_low) if (tp_low + fp_low) > 0 else None
    rec_low = tp_low / (tp_low + fn_low) if (tp_low + fn_low) > 0 else None

    per_class_ap = {
        cls: compute_ap_50(per_class_ap_records.get(cls, []), per_class_gt[cls])
        for cls in sorted(per_class_gt.keys())
    }
    valid_aps = [v for v in per_class_ap.values() if v is not None]
    map50 = round(float(np.mean(valid_aps)), 4) if valid_aps else None

    # Critical episode recall (EXTERNAL_PROXY_DEPTH only)
    crit_eps = [k for k, lvl in episode_level.items() if lvl == "CRITICAL"]
    crit_hit = [k for k in crit_eps if k in episode_first_alert_ts]
    crit_delays = [episode_first_alert_ts[k] - episode_first_ts[k] for k in crit_hit]
    warn_eps = [k for k, lvl in episode_level.items() if lvl == "WARNING"]
    warn_hit = [k for k in warn_eps if k in episode_first_alert_ts]

    inf_arr = np.array(inf_lat, dtype=np.float64)
    pipe_arr = np.array(pipe_lat, dtype=np.float64)

    # Sort worst failures first
    sev_rank = {"HIGH": 0, "MEDIUM": 1, "LOW": 2}
    failures.sort(key=lambda f: (sev_rank.get(f["severity"], 9), f["session_id"], f["frame_idx"]))

    return {
        "config_id": config_id,
        "mode": mode,
        "evidence_type": "EXTERNAL_PROXY" if mode == "EXTERNAL_PROXY_DEPTH" else "VIDEO_ONLY_EXTERNAL",
        "partition": partition_filter or "all_train_dev",
        "resolution": resolution,
        "low_light_mode": low_light_mode,
        "sessions": len(sessions_seen),
        "total_frames": len(rows),
        "low_light_frames": low_light_frames,
        "detection": {
            "conf_eval_floor": conf_eval_floor,
            "iou_thresh": iou_thresh,
            "tp": tp,
            "fp": fp,
            "fn": fn,
            "total_gt_coco_aligned": total_gt_aligned,
            "precision": round(precision, 4) if precision is not None else "NOT_MEASURED",
            "recall": round(recall, 4) if recall is not None else "NOT_MEASURED",
            "recall_wilson_95": wilson_ci(tp, tp + fn),
            "f1": round(f1, 4) if f1 is not None else "NOT_MEASURED",
            "map50_aligned": map50 if map50 is not None else "NOT_MEASURED",
            "overall_ap50_aligned": compute_ap_50(all_ap_records, total_gt_aligned),
            "per_class_ap50": per_class_ap,
            "low_light_precision": round(prec_low, 4) if prec_low is not None else "NOT_MEASURED",
            "low_light_recall": round(rec_low, 4) if rec_low is not None else "NOT_MEASURED",
        },
        "taxonomy_blind_spots": {
            "total_non_coco_gt_instances": total_gt_unaligned,
            "by_class": dict(blindspot_counts.most_common()),
            "note": "Real pedestrian obstacles in SANPO-Real that COCO-80 YOLO26n cannot classify by name.",
        },
        "tracking": {
            "track_matches": track_matches,
            "unique_gt_tracks_matched": len(gt_track_seen_frames),
            "id_switches": id_switches,
            "id_switch_rate": round(id_switches / track_matches, 4) if track_matches > 0 else "NOT_MEASURED",
        },
        "guidance": {
            "audio_emitted_count": emitted_count,
            "repeated_noncritical": repeated_noncritical,
            "false_stops": false_stops if mode == "EXTERNAL_PROXY_DEPTH" else "NOT_MEASURED",
            "unsupported_claims_count": len(unsupported_claims),
            "unsupported_claims_sample": unsupported_claims[:10],
            "suppression_reasons": dict(suppression_counts.most_common()),
            "critical_episodes": len(crit_eps) if mode == "EXTERNAL_PROXY_DEPTH" else "NOT_MEASURED",
            "critical_episodes_alerted": len(crit_hit) if mode == "EXTERNAL_PROXY_DEPTH" else "NOT_MEASURED",
            "critical_recall_lower_95": exact_binomial_lower_95(len(crit_hit), len(crit_eps)) if (mode == "EXTERNAL_PROXY_DEPTH" and crit_eps) else "NOT_MEASURED",
            "critical_delay_ms_p50": round(float(np.median(crit_delays)), 1) if crit_delays else "NOT_MEASURED",
            "warning_episodes": len(warn_eps) if mode == "EXTERNAL_PROXY_DEPTH" else "NOT_MEASURED",
            "warning_episodes_alerted": len(warn_hit) if mode == "EXTERNAL_PROXY_DEPTH" else "NOT_MEASURED",
            "shadow_2d_match_rate": round(shadow_matched_total / shadow_total_dets, 4) if shadow_total_dets > 0 else "NOT_MEASURED",
            "shadow_2d_counts": {"matched": shadow_matched_total, "total_dets": shadow_total_dets},
        },
        "latency": {
            "inference_p50_ms_desktop": round(float(np.percentile(inf_arr, 50)), 2),
            "inference_p95_ms_desktop": round(float(np.percentile(inf_arr, 95)), 2),
            "throughput_fps_desktop": round(1000.0 / max(float(np.mean(inf_arr)), 1e-6), 2),
            "kotlin_pipeline_p50_ms_jvm": round(float(np.percentile(pipe_arr, 50)), 2),
            "kotlin_pipeline_p95_ms_jvm": round(float(np.percentile(pipe_arr, 95)), 2),
            "note": "Desktop CPU / JVM replay timing only; NOT physical phone/ESP32 end-to-audible latency.",
        },
        "confusion_matrices": {
            "class_confusion": {k: dict(v) for k, v in sorted(class_confusion.items())},
            "direction_confusion": {k: dict(v) for k, v in sorted(dir_confusion.items())},
            "risk_confusion": {k: dict(v) for k, v in sorted(risk_confusion.items())},
        },
        "worst_failures": failures[:20],
        "physical_glasses_metrics": {
            "on_time_critical_recall": "NOT_MEASURED",
            "wrong_side_urgent_rate": "NOT_MEASURED",
            "end_to_audible_p95_ms": "NOT_MEASURED",
            "false_stops_per_hour": "NOT_MEASURED",
        },
        "trace_file": str(trace_jsonl),
        "uncertainty_note": "Frames within a session are temporally correlated; Wilson/binomial intervals over frames are optimistic lower bounds.",
    }
