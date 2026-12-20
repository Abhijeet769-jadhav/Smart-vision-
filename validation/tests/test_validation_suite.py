"""Deterministic self-tests covering scoring_cases.json and Section 9 required edge cases."""

from __future__ import annotations

import json
import unittest
from pathlib import Path

from validation.src.scorer import (
    detect_split_leakage,
    exact_one_sided_95_lower_bound,
    percentile_or_not_measured,
    row_normalize,
    score_case,
    score_fixture_suite,
    validate_no_future_leakage,
)
from validation.src.tuner import SplitIsolationError, run_bounded_ablation


REPO_ROOT = Path(__file__).resolve().parents[2]
SCORING_CASES = REPO_ROOT / "SmartVision_Validation_Start" / "scoring_cases.json"


class ValidationSuiteTests(unittest.TestCase):

    def test_all_ten_scoring_cases_json_pass(self) -> None:
        report = score_fixture_suite(SCORING_CASES)
        self.assertEqual(report["total"], 10)
        self.assertEqual(report["failed"], 0, msg=json.dumps([c for c in report["cases"] if not c["passed"]], indent=2))
        self.assertEqual(report["passed"], 10)

    def test_zero_denominator_returns_not_measured(self) -> None:
        self.assertEqual(percentile_or_not_measured([], 95), "NOT_MEASURED")
        norm = row_normalize({"CRITICAL": {"CRITICAL": 0, "MISSED": 0}})
        self.assertEqual(norm["CRITICAL"]["CRITICAL"], "NOT_MEASURED")
        self.assertIsNone(exact_one_sided_95_lower_bound(0, 0))

    def test_split_leakage_detected_across_development_and_sealed(self) -> None:
        rows = [
            {"approved_split": "development", "source_recording_id": "rec_1", "independence_group": "grp_A"},
            {"approved_split": "sealed", "source_recording_id": "rec_1", "independence_group": "grp_B"},
        ]
        errs = detect_split_leakage(rows)
        self.assertEqual(len(errs), 1)
        self.assertIn("rec_1", errs[0])

    def test_tuner_blocks_sealed_and_selection_access(self) -> None:
        with self.assertRaises(SplitIsolationError):
            run_bounded_ablation(
                dev_manifest=[{"id": "s1", "split": "sealed"}],
                candidate_space=[{"a": 1}],
                score_fn=lambda m, c: {},
            )
        with self.assertRaises(SplitIsolationError):
            run_bounded_ablation(
                dev_manifest=[{"id": "s1", "split": "selection"}],
                candidate_space=[{"a": 1}],
                score_fn=lambda m, c: {},
            )

    def test_tuner_vetoes_unsafe_candidate_and_returns_none_qualifying(self) -> None:
        res = run_bounded_ablation(
            dev_manifest=[{"id": "d1", "split": "development"}],
            candidate_space=[{"th": 1}, {"th": 2}],
            score_fn=lambda m, c: {"critical_misses": 1, "on_time_critical_recall": 0.5},
            max_candidates=10,
            patience=5,
            seed=42,
        )
        self.assertFalse(res["qualifying_candidate_found"])
        self.assertIsNone(res["best_candidate"])
        self.assertEqual(res["promotion_status"], "EXPERIMENTAL_ONLY_NO_AUTO_PROMOTION")

    def test_future_leakage_reordering_detected(self) -> None:
        self.assertTrue(validate_no_future_leakage([
            {"stream": "tof", "at_ms": 100},
            {"stream": "tof", "at_ms": 200},
            {"stream": "cam", "at_ms": 150},
        ]))
        self.assertFalse(validate_no_future_leakage([
            {"stream": "tof", "at_ms": 200},
            {"stream": "tof", "at_ms": 100},
        ]))

    def test_deterministic_double_replay_equality(self) -> None:
        r1 = score_fixture_suite(SCORING_CASES)
        r2 = score_fixture_suite(SCORING_CASES)
        self.assertEqual(r1, r2)

    def test_exact_binomial_illustrative_bound(self) -> None:
        # 50/50 -> ~0.9418, 149/149 -> >0.98
        self.assertAlmostEqual(exact_one_sided_95_lower_bound(50, 50), 0.941845, places=4)
        self.assertGreater(exact_one_sided_95_lower_bound(149, 149), 0.98)


if __name__ == "__main__":
    unittest.main()
