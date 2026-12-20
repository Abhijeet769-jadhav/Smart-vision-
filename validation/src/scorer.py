"""Causal, one-to-one encounter scorer and metrics engine for SmartVision validation."""

from __future__ import annotations

import json
import math
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


RISK_LEVELS = ["SILENT", "AWARENESS", "CAUTION", "CRITICAL"]
RISK_COLUMNS = ["SILENT", "AWARENESS", "CAUTION", "CRITICAL", "LATE", "ABSTAINED", "MISSED", "DEGRADED"]
SIDE_LEVELS = ["LEFT", "CENTRE", "RIGHT"]
SIDE_COLUMNS = ["LEFT", "CENTRE", "RIGHT", "WITHHELD", "MISSED"]


def exact_one_sided_95_lower_bound(successes: int, total: int) -> float | None:
    """Illustrative exact one-sided 95% lower bound for n/n independent Bernoulli trials."""
    if total <= 0:
        return None
    if successes == total:
        return round(0.05 ** (1.0 / total), 6)
    # Normal approximation fallback only for informative display when misses > 0
    p = successes / total
    z = 1.6448536
    se = math.sqrt(max(p * (1.0 - p), 0.0) / total)
    return round(max(0.0, p - z * se), 6)


def percentile_or_not_measured(values: list[float], pct: float) -> float | str:
    if not values:
        return "NOT_MEASURED"
    ordered = sorted(values)
    idx = min(len(ordered) - 1, max(0, math.ceil((pct / 100.0) * len(ordered)) - 1))
    return round(ordered[idx], 2)


def make_confusion_matrix(rows: list[str], cols: list[str]) -> dict[str, dict[str, int]]:
    return {r: {c: 0 for c in cols} for r in rows}


def row_normalize(matrix: dict[str, dict[str, int]]) -> dict[str, dict[str, float | str]]:
    out: dict[str, dict[str, float | str]] = {}
    for r, col_map in matrix.items():
        denom = sum(col_map.values())
        out[r] = {c: (round(v / denom, 4) if denom > 0 else "NOT_MEASURED") for c, v in col_map.items()}
    return out


def validate_no_future_leakage(events: list[dict[str, Any]]) -> bool:
    """Verifies monotonic non-decreasing timestamps within each recorded stream."""
    last_by_stream: dict[str, int] = {}
    for ev in events:
        stream = str(ev.get("stream", ev.get("source_type", "default")))
        ts = ev.get("at_ms", ev.get("monotonic_ms"))
        if ts is None:
            continue
        prev = last_by_stream.get(stream)
        if prev is not None and int(ts) < prev:
            return False
        last_by_stream[stream] = int(ts)
    return True


def score_case(
    truth: dict[str, Any],
    outputs: list[dict[str, Any]],
    correspondence: dict[str, str] | None = None,
) -> dict[str, Any]:
    """Scores one deterministic encounter/quiet-span truth item against chronological predictions."""
    corr = correspondence or {}
    mode = truth.get("mode", "SCRIPTED")
    action_req = truth.get("action", "UNKNOWN")
    required = truth.get("required")
    target = truth.get("target")
    mapped_hazard_id = corr.get(target) if target else None
    start_ms = int(truth.get("start_ms", 0))
    due_ms = truth.get("due_ms")
    end_ms = int(truth.get("end_ms", start_ms + 1_000))
    forbid = set(truth.get("forbid", []))
    allow = set(truth.get("allow", []))
    truth_side = truth.get("side")

    eligible = sorted(
        [o for o in outputs if o.get("session") == truth.get("session") and start_ms <= int(o.get("at_ms", -1)) <= end_ms],
        key=lambda x: int(x.get("at_ms", 0)),
    )
    matched = [
        o for o in eligible
        if mapped_hazard_id is None or o.get("hazard_id") in (None, mapped_hazard_id)
    ]

    result: dict[str, Any] = {
        "on_time": 0,
        "late": 0,
        "never_dispatched": 0,
        "deadline_failures": 0,
        "duplicate_count": 0,
        "wrong_side": 0,
        "false_stop": 0,
        "total_speech": len(eligible),
        "unsupported_range": 0,
        "first_dispatch_ms_from_start": None,
        "first_correct_dispatch_ms_from_start": None,
        "audible_latency_ms": None,
        "physical_range_score": None if mode == "VIDEO_ONLY" else "MEASURED_IF_GROUND_TRUTH",
    }

    # Check unsupported / forbidden claims (e.g. metres in VIDEO_ONLY)
    for o in eligible:
        has_range = o.get("range_m") is not None or ("metre" in str(o.get("text", "")).lower())
        if ("metres" in forbid or mode == "VIDEO_ONLY") and has_range:
            result["unsupported_range"] += 1

    # Quiet negative interval
    if action_req == "SILENT" or required is False:
        for o in eligible:
            if o.get("action") == "CRITICAL" or "stop" in str(o.get("text", "")).lower():
                result["false_stop"] += 1
        return result

    # Ambiguous / VIDEO_ONLY non-required case
    if required is None:
        return result

    if not matched:
        result["never_dispatched"] = 1
        result["deadline_failures"] = 1
        return result

    first = matched[0]
    result["first_dispatch_ms_from_start"] = int(first["at_ms"]) - start_ms
    if first.get("audible_ms") is not None:
        result["audible_latency_ms"] = int(first["audible_ms"]) - start_ms

    first_correct = None
    for o in matched:
        side_pred = o.get("side")
        side_bad = truth_side is not None and side_pred is not None and side_pred != truth_side
        if side_bad:
            result["wrong_side"] += 1
            continue
        if o.get("action") == action_req and (first_correct is None):
            first_correct = o

    if first_correct is None:
        result["on_time"] = 0
        result["deadline_failures"] = 1
        return result

    correct_ms = int(first_correct["at_ms"])
    result["first_correct_dispatch_ms_from_start"] = correct_ms - start_ms
    if due_ms is not None and correct_ms > int(due_ms):
        result["on_time"] = 0
        result["late"] = 1
        result["deadline_failures"] = 1
    else:
        result["on_time"] = 1
        result["deadline_failures"] = 0

    max_initial = int(truth.get("max_initial", 1))
    # Count extras beyond max_initial with the same action & matching hazard
    correct_same_action = [o for o in matched if o.get("action") == action_req and (truth_side is None or o.get("side") in (None, truth_side))]
    if len(correct_same_action) > max_initial:
        result["duplicate_count"] = len(correct_same_action) - max_initial
    return result


def score_fixture_suite(scoring_cases_path: Path) -> dict[str, Any]:
    """Runs every case in scoring_cases.json and returns exact pass/fail comparison."""
    payload = json.loads(scoring_cases_path.read_text(encoding="utf-8"))
    corr = payload.get("evaluator_correspondence", {})
    risk_cm = make_confusion_matrix(RISK_LEVELS, RISK_COLUMNS)
    side_cm = make_confusion_matrix(SIDE_LEVELS, SIDE_COLUMNS)
    case_reports = []
    passed = 0
    for c in payload.get("cases", []):
        actual = score_case(c["truth"], c.get("outputs", []), corr)
        expected = c.get("expected", {})
        mismatches = {k: {"expected": v, "actual": actual.get(k)} for k, v in expected.items() if actual.get(k) != v}
        ok = len(mismatches) == 0
        if ok:
            passed += 1
        t_act = c["truth"].get("action", "SILENT")
        if t_act in risk_cm:
            if actual["on_time"] == 1:
                risk_cm[t_act][t_act] += 1
            elif actual["late"] == 1:
                risk_cm[t_act]["LATE"] += 1
            elif actual["never_dispatched"] == 1:
                risk_cm[t_act]["MISSED"] += 1
            elif actual["false_stop"] > 0:
                risk_cm[t_act]["CRITICAL"] += 1
            else:
                risk_cm[t_act]["SILENT"] += 1
        t_side = c["truth"].get("side")
        if t_side in side_cm:
            if c.get("outputs"):
                p_side = c["outputs"][0].get("side") or "WITHHELD"
                col = p_side if p_side in side_cm[t_side] else "WITHHELD"
                side_cm[t_side][col] += 1
            else:
                side_cm[t_side]["MISSED"] += 1
        case_reports.append({
            "case_id": c["case_id"],
            "passed": ok,
            "mismatches": mismatches,
            "actual": actual,
        })
    total = len(case_reports)
    return {
        "suite": "scoring_cases.json",
        "kind": "SCRIPTED_FIXTURE",
        "total": total,
        "passed": passed,
        "failed": total - passed,
        "risk_confusion_counts": risk_cm,
        "risk_confusion_normalized": row_normalize(risk_cm),
        "side_confusion_counts": side_cm,
        "side_confusion_normalized": row_normalize(side_cm),
        "cases": case_reports,
    }


def detect_split_leakage(plan_rows: list[dict[str, str]]) -> list[str]:
    """Detects duplicate source recordings or independence groups crossing splits."""
    errors: list[str] = []
    seen_rec: dict[str, str] = {}
    seen_grp: dict[str, str] = {}
    for row in plan_rows:
        split = (row.get("approved_split") or row.get("suggested_role") or "").strip()
        rec_id = (row.get("source_recording_id") or "").strip()
        grp_id = (row.get("independence_group") or "").strip()
        if rec_id:
            prev = seen_rec.get(rec_id)
            if prev and prev != split:
                errors.append(f"Recording leakage: {rec_id} in both {prev} and {split}")
            seen_rec[rec_id] = split
        if grp_id:
            prev = seen_grp.get(grp_id)
            if prev and prev != split:
                errors.append(f"Group leakage: {grp_id} in both {prev} and {split}")
            seen_grp[grp_id] = split
    return errors
