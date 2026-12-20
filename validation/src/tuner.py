"""Bounded development-only tuning harness with strict split isolation and safety vetoes.

Never touches sealed evaluation splits. Never auto-promotes or edits Android production defaults.
"""

from __future__ import annotations

import json
import random
from pathlib import Path
from typing import Any


class SplitIsolationError(RuntimeError):
    """Raised whenever tuning attempts to read selection or sealed evaluation data."""


def assert_development_only(manifest_splits: list[str]) -> None:
    for sp in manifest_splits:
        norm = sp.strip().lower()
        if norm in ("sealed", "test", "locked", "selection", "final"):
            raise SplitIsolationError(f"Tuning vetoed: forbidden split '{sp}' requested during auto-tuning.")


def run_bounded_ablation(
    dev_manifest: list[dict[str, Any]],
    candidate_space: list[dict[str, Any]],
    score_fn,
    max_candidates: int = 20,
    patience: int = 5,
    seed: int = 42,
) -> dict[str, Any]:
    assert_development_only([str(item.get("split", "development")) for item in dev_manifest])

    rng = random.Random(seed)
    pool = list(candidate_space)
    rng.shuffle(pool)
    pool = pool[:max_candidates]

    best_candidate = None
    best_key = None
    no_improve = 0
    ledger: list[dict[str, Any]] = []

    for idx, cfg in enumerate(pool):
        metrics = score_fn(dev_manifest, cfg)
        veto_reasons = []
        if metrics.get("critical_misses", 0) > 0:
            veto_reasons.append("critical_miss")
        if metrics.get("wrong_side_critical", 0) > 0:
            veto_reasons.append("wrong_side_critical")
        if metrics.get("unsupported_confident_range", 0) > 0:
            veto_reasons.append("unsupported_confident_range")
        if metrics.get("failed_stop", 0) > 0:
            veto_reasons.append("failed_stop")

        qualified = len(veto_reasons) == 0
        # Lexicographic ranking: preserve critical recall, then lower false speech, then lower p95 latency
        rank_key = (
            -metrics.get("on_time_critical_recall", 0.0),
            metrics.get("duplicate_speech_count", 0),
            metrics.get("false_stops", 0),
            metrics.get("p95_latency_ms", 999999.0),
        )
        improved = qualified and (best_key is None or rank_key < best_key)
        if improved:
            best_key = rank_key
            best_candidate = {"index": idx, "config": cfg, "metrics": metrics}
            no_improve = 0
        else:
            no_improve += 1

        ledger.append({
            "trial": idx,
            "config": cfg,
            "metrics": metrics,
            "qualified": qualified,
            "veto_reasons": veto_reasons,
            "verdict": "NEW_BEST" if improved else ("VETOED" if not qualified else "REJECTED"),
        })
        if no_improve >= patience:
            break

    return {
        "seed": seed,
        "max_candidates": max_candidates,
        "patience": patience,
        "evaluated": len(ledger),
        "qualifying_candidate_found": best_candidate is not None,
        "best_candidate": best_candidate,
        "promotion_status": "EXPERIMENTAL_ONLY_NO_AUTO_PROMOTION",
        "ledger": ledger,
    }
