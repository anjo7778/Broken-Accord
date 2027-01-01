"""Hosted fixtures for the 64x64 and HD1 paired hold reader."""

import os
import unittest

from performance.ci.hd_timing import HOLDS, compare_holds


if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    raise SystemExit("Hosted Actions only")


def windows(hd):
    rows = []
    for index, name in enumerate(HOLDS):
        serial = 100 * (index + 1)
        frames = [50] * 18 + [40, 61] if hd else [25] * 40
        counts = [2, 0, 0] if not hd else ([0, 2, 0] if index in (2, 3) else [0, 0, 2])
        rows.append(dict(name=name, anchorSerial=serial, endSerial=serial + len(frames),
                         frameNanos=[ms * 1_000_000 for ms in frames], tickNanos=[7_000_000] * 19,
                         draws=[[*counts, 1] for _ in frames], paused=False, captures=0,
                         processCpuNanos=1_500_000_000, gcCount=0, gcMillis=0,
                         sampledHeapBytes=150_000_000, serverAllocatedBytes=1200,
                         renderAllocatedBytes=4800))
    return rows


class Timing(unittest.TestCase):
    def setUp(self):
        self.control, self.hd = windows(False), windows(True)

    def compare(self):
        return compare_holds(self.control, self.hd, duration_ns=1_000_000_000, actors=2)

    def test_distances_and_slow_boundary(self):
        pair = self.compare()
        self.assertEqual([row["detail"] for row in pair["hd1"].values()],
                         ["far", "far", "near", "near", "far"])
        row = pair["hd1"]["GAP_RETREAT"]
        self.assertEqual(row["frames"]["over40Ms"], 19)
        self.assertEqual(row["frames"]["over50Ms"], 1)
        self.assertEqual(row["frames"]["p95Ms"], 50)
        self.assertEqual(row["frames"]["p99Ms"], 61)
        self.assertAlmostEqual(row["frames"]["onePercentLowFps"], 1000 / 61)
        self.assertEqual(row["ticks"]["p95Ms"], 7)
        self.assertEqual(row["repeatedPasses"], 20)
        self.assertEqual(row["distinctActorsPerFrame"], 2)
        self.assertEqual(row["elapsedNanos"], 1_001_000_000)
        self.assertEqual(pair["control"]["FAR"]["processCores"], 1.5)
        self.assertEqual(pair["hd1MinusControl"]["NEAR"]["renderBytesPerFrame"], 120)

    def test_missing_counters_keep_null(self):
        self.hd[0].update(gcCount=None, gcMillis=None, sampledHeapBytes=None, processCpuNanos=None,
                          serverAllocatedBytes=None, renderAllocatedBytes=None)
        result = self.compare()
        self.assertIsNone(result["hd1"]["FAR"]["gcCount"])
        self.assertEqual(result["control"]["FAR"]["gcCount"], 0)
        for key in ("processCores", "sampledHeapBytes", "renderBytesPerFrame", "serverBytesPerSecond"):
            self.assertIsNone(result["hd1MinusControl"]["FAR"][key])

    def test_bad_serials_and_missing_holds(self):
        for change in (dict(anchorSerial=120, endSerial=140), dict(endSerial=219),
                       dict(name="GAP_RETREAT"), dict(paused=True), dict(captures=1)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.hd = windows(True)
                self.hd[1].update(change)
                self.compare()
        self.hd = windows(True)[:-1]
        with self.assertRaises(ValueError):
            self.compare()

    def test_matching_counts_and_detail(self):
        for draw in ([0, 2, 0, 0], [0, 0, 1, 1], [0, 0, 2, -1], [False, 0, 2, 0]):
            with self.subTest(draw=draw), self.assertRaises(ValueError):
                self.hd[1]["draws"][0] = draw
                self.compare()
        self.hd = windows(True)
        self.control[0]["draws"].pop()
        with self.assertRaises(ValueError):
            self.compare()

    def test_truncated_or_overlong_window(self):
        for last in (1, 59_999_999, False):
            with self.subTest(last=last), self.assertRaises(ValueError):
                self.hd[0]["frameNanos"][-1] = last
                self.compare()
        self.hd = windows(True)
        self.hd[0]["frameNanos"][0] = 110_000_000
        with self.assertRaises(ValueError):
            self.compare()

    def test_unavailable_is_explicit(self):
        for field, value in (("tickNanos", []), ("tickNanos", [1_001_000_001]),
                             ("gcMillis", True), ("sampledHeapBytes", 0), ("renderAllocatedBytes", -1)):
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.hd = windows(True)
                self.hd[4][field] = value
                self.compare()
        self.hd = windows(True)
        del self.hd[4]["processCpuNanos"]
        with self.assertRaises(ValueError):
            self.compare()


if __name__ == "__main__":
    unittest.main()

