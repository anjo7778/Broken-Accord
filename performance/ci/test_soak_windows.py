"""Hosted synthetic examples for the optional packaged timing diagnostic."""

import json
import os
from pathlib import Path
import sys
import tempfile
import unittest

from performance.ci import soak_windows as diagnostic

gate = diagnostic.gate
gate.hosted(os.environ)
# The existing soak fixture imports its sibling validator by filename.
sys.path.insert(0, str(Path(gate.__file__).parent))
from test_validate import JOB, JARS, fixture


class WindowChecks(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = dict(os.environ, **JOB, BA_SCALE="full", START_SCALE="full")
        for suite, jar in (("main", gate.MAIN), ("performance", gate.PROVIDER)):
            record = self.root / f"evidence-{suite}-2" / "integration.json"
            record.parent.mkdir()
            record.write_text(json.dumps(dict(**JOB, suite=suite, passed=True, suite_exit=0,
                                              start_scale="full", packaged={jar: JARS[jar]})))
        self.trace = fixture("combined")

    def save(self):
        receipt = gate.validate(self.trace, self.root, "combined", "full", 0, self.env)
        (self.root / "trace.json").write_text(json.dumps(self.trace))
        (self.root / "validation.log").write_text(json.dumps(receipt))

    def read(self):
        return diagnostic.diagnose(self.root, self.root, self.env)

    def test_roles_and_streaks_reset_at_round_boundaries(self):
        self.trace["rounds"][4]["samples"][0]["frameIntervalP95Ms"] = 572.9
        self.save()
        report = self.read()
        ticks = report["ticks"]
        self.assertEqual(ticks["windowsP95Over50Ms"], 360)
        self.assertEqual(ticks["longestSlowWindowStreakWithinRound"], 45)
        self.assertEqual(ticks["slowWindowsByRole"], dict(nato=90, edc=180, spectator=90))
        self.assertEqual(ticks["slowWindowsByPhase"], dict(first=8, interior=344, last=8, only=0))
        frames = report["frameIntervals"]
        self.assertEqual(frames["windowsP95Over50Ms"], 1)
        self.assertEqual(frames["worstWindow"]["matchId"], 8)
        self.assertIs(frames["worstWindow"]["roundAfterReopen"], True)
        self.assertEqual(frames["worstWindow"]["phase"], "first")
        self.assertNotIn("passed", report)

    def test_nearest_rank_bounds_with_partial_windows(self):
        row = self.trace["rounds"][0]
        row["samples"] = row["samples"][:4]
        for sample, count, p95 in zip(row["samples"], (20, 19, 100, 1), (50.1, 51, 50, 50.1)):
            sample.update(ticks=count, tickP95Ms=p95)
        ticks = diagnostic.describe([row], "ticks", "tickP95Ms")
        self.assertEqual(ticks["observations"], 140)
        self.assertEqual(ticks["minObservationsOver50Ms"], 4)
        self.assertEqual(ticks["maxObservationsOver50Ms"], 45)
        self.assertEqual(ticks["longestSlowWindowStreakWithinRound"], 2)
        self.assertEqual(ticks["windowsP95Over50Ms"], 3)

    def test_frame_budget_preserves_legacy_threshold_and_role_denominators(self):
        first = self.trace["rounds"][0]["samples"]
        for sample, count, p95 in zip(first, (20, 19, 100, 1), (40.0, 40.1, 50.0, 50.1)):
            sample.update(frames=count, frameIntervalP95Ms=p95)
        self.save()
        report = self.read()
        roles = report["frameBudgetByRole"]
        self.assertEqual(roles["nato"], dict(
            rounds=2, activeMs=450000, windows=90, observations=21640,
            windowsP95Over40Ms=3, windowsP95Over50Ms=1,
            minObservationsOver40Ms=8, maxObservationsOver40Ms=1153,
            longestOver40MsStreakWithinRound=3, worstWindowP95Ms=50.1))
        self.assertEqual(roles["edc"]["windows"], 180)
        self.assertEqual(roles["spectator"]["windowsP95Over40Ms"], 0)
        self.assertEqual(sum(r["activeMs"] for r in roles.values()), report["activeMs"])
        self.assertEqual(sum(r["observations"] for r in roles.values()),
                         report["frameIntervals"]["observations"])
        self.assertEqual({k: r["windowsP95Over50Ms"] for k, r in roles.items()},
                         report["frameIntervals"]["slowWindowsByRole"])

    def test_frame_budget_resets_between_consecutive_rounds_and_counts_partial_time(self):
        rows = self.trace["rounds"][:2]
        for row in rows:
            row["role"] = "edc"
            row["samples"] = row["samples"][:2]
            for sample in row["samples"]:
                sample.update(frameIntervalP95Ms=41.0, frames=19)
            last = row["samples"][-1]
            last["toMs"] = last["fromMs"] + 900
        stats = diagnostic.frame_budget_by_role(rows)["edc"]
        self.assertEqual(stats["activeMs"], 11800)
        self.assertEqual(stats["windowsP95Over40Ms"], 4)
        self.assertEqual(stats["longestOver40MsStreakWithinRound"], 2)
        self.assertEqual(stats["minObservationsOver40Ms"], 4)
        self.assertEqual(stats["maxObservationsOver40Ms"], 76)

    def test_receipt_and_attempt_must_match(self):
        self.save()
        self.trace["rounds"][0]["samples"][0]["tickP95Ms"] = 76.4
        (self.root / "trace.json").write_text(json.dumps(self.trace))
        with self.assertRaisesRegex(ValueError, "receipt differs"):
            self.read()
        self.env["GITHUB_RUN_ATTEMPT"] = "3"
        with self.assertRaisesRegex(ValueError, "GITHUB_RUN_ATTEMPT"):
            self.read()

    def test_reduced_receipt_rejected(self):
        self.env["START_SCALE"] = "small"
        self.save()
        with self.assertRaisesRegex(ValueError, "full soak receipt"):
            self.read()


if __name__ == "__main__":
    unittest.main()
