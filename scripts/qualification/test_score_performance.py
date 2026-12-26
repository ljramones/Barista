"""Synthetic boundary checks for the Q6 scorer. Run with python3 on any host."""
import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCORER = Path(__file__).with_name("score-performance.py")
DEPTHS = (4096, 32768)
# Six exact 49/50 pairs previously failed when the printed rates were rounded first.
DIRECT_NS = 980_000_147
SERVED_NS = 1_000_000_150


class ScorePerformanceTest(unittest.TestCase):
    def score(self, direct_intervals):
        rows = []
        for depth, spans in zip(DEPTHS, direct_intervals, strict=True):
            for pair, span in enumerate(spans):
                for path, duration in (("direct", span), ("served", SERVED_NS)):
                    row = dict(depth=depth, pair=pair, path=path, tokens=128, profiled="false",
                               incremental="true", first_token_ns=1, last_token_ns=1 + duration,
                               end_to_end_ns=duration + 1000)
                    for field in ("model", "engine", "input", "output_token", "text", "settings"):
                        row[field + "_sha256"] = "a" * 64
                    rows.append(row)
        with tempfile.TemporaryDirectory() as tmp:
            observations = Path(tmp) / "observations.csv"
            with observations.open("w", newline="") as out:
                writer = csv.DictWriter(out, fieldnames=rows[0])
                writer.writeheader()
                writer.writerows(rows)
            return subprocess.run([sys.executable, str(SCORER), str(observations)],
                                  capture_output=True, text=True)

    def test_inclusive_median_at_both_depths(self):
        # At 32K the two middle pairs straddle the cutoff. The slow pairs must count.
        run = self.score(([DIRECT_NS] * 6, [DIRECT_NS - 1, DIRECT_NS + 1] * 3))
        self.assertEqual(0, run.returncode, run.stderr)
        results = json.loads(run.stdout)
        for depth in DEPTHS:
            self.assertTrue(results[str(depth)]["meets_target"])
            self.assertEqual(0.98, results[str(depth)]["median_paired_ratio"])
        self.assertEqual(3, results["32768"]["below_target_pairs"])

    def test_either_depth_can_fail_the_campaign(self):
        for failing in DEPTHS:
            with self.subTest(failing=failing):
                intervals = [[DIRECT_NS - (depth == failing)] * 6 for depth in DEPTHS]
                run = self.score(intervals)
                self.assertEqual(1, run.returncode)
                results = json.loads(run.stdout)
                for depth in DEPTHS:
                    self.assertEqual(depth != failing, results[str(depth)]["meets_target"])

    def test_missing_pair_leaves_campaign_unscored(self):
        run = self.score(([DIRECT_NS] * 6, [DIRECT_NS] * 5))
        self.assertNotEqual(0, run.returncode)
        self.assertEqual("", run.stdout)
        self.assertIn("six complete interleaved pairs", run.stderr)


if __name__ == "__main__":
    unittest.main()
