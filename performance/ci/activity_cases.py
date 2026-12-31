"""Hosted-only synthetic cases shared with test-profile.py. No gameplay evidence."""
import json
import os
from unittest.mock import patch


class ActivityCases:
    def write_activity(self, folder, particles="ALL", local=None):
        variant = "targeting" if local else folder.name
        n = int(variant == "targeting")
        events = dict(soldierDeaths=4, soldierReplacements=3, rifleShots=30,
                      spawnCollisionChecks=9, spawnEntityQueries=8, navigationRequests=100,
                      orders=125, providerTargets=75*n, fallbackScans=125-75*n)
        battle = {k: v * 12 for k, v in events.items()}
        battle.update(spectatorSeconds=60, natoPlayerSeconds=0, edcPlayerSeconds=0,
                      watcherSeconds=0, localTargets=500)
        windows = []
        for i in range(1, 13):
            queued = n * int(i <= 3)
            over = int(i <= 2)
            row = dict(events, matchId=1, throughTick=200 + 100*i, sector=1,
                       throughNanos=i*5_000_000_000 + (10_000_000 if i == 12 else 0),
                       ticks=100, frames=140, queuedTicks=queued, peakQueued=queued,
                       tickP95Nanos=12_000_000, tickP99Nanos=22_000_000, tickMaxNanos=32_000_000,
                       ticksOver40Ms=0, ticksOver50Ms=0, framesOver40Ms=over, framesOver50Ms=over,
                       frameP95Nanos=30_000_000, frameP99Nanos=36_000_000,
                       frameMaxNanos=72_000_000 if over else 38_000_000,
                       particlePolls=18, peakParticles=i)
            detail = dict.fromkeys(events, 0)
            detail.update(throughTick=100*i+101, throughNanos=(i-1)*5_000_000_000+45_000_000,
                          tickNanos=32_000_000, queued=0, soldierDeaths=1, soldierReplacements=1,
                          spawnCollisionChecks=1, spawnEntityQueries=1)
            row.update(busiestCasualtyTick=detail, slowestTick=detail)
            if i % 2 == 0:
                row["busiestCasualtyTick"] = detail | dict(
                    throughTick=detail["throughTick"] + 2, throughNanos=detail["throughNanos"] + 100_000_000,
                    soldierDeaths=2, tickNanos=10_000_000)
            if n:
                row["renderAllocatedBytes"] = 100
            windows.append(row)
        extras = dict(localSearch=local, sampleId=folder.name) if local else {}
        with patch.dict(os.environ, BA_PROFILE_ACTIVITY="true",
                        BA_PROFILE_LOCAL_SEARCH=local["mode"] if local else "off"):
            self.write_short(folder, variant, battle=battle, frames=1680, **extras,
                             activity=dict(particleSetting=particles, windows=windows))

    def test_activity_pair(self):
        script = "compare-spectators.py"
        baseline, targeting = self.root / "baseline", self.root / "targeting"
        baseline.mkdir()
        targeting.mkdir()
        write = self.write_activity

        write(baseline)
        write(targeting)
        result = json.loads(self.invoke(script, "--activity-pair", baseline, targeting))
        metrics = result["observations"]
        self.assertIsNone(metrics["baseline"]["renderAllocatedBytes"])
        self.assertEqual(metrics["targeting"]["slowestIntervalFps"], 13.889)
        self.assertEqual(metrics["targeting"]["framesOver40Ms"], 2)
        self.assertEqual(metrics["targeting"]["renderAllocatedBytes"], 1200)
        self.assertEqual(metrics["targeting"]["peakWindows"]["frameMaxNanos"], [1, 2])
        self.assertEqual(metrics["baseline"]["peakWindows"]["peakParticles"], [12])
        self.assertEqual(metrics["baseline"]["peakWindows"]["queuedTicks"], [])
        self.assertEqual(result["targetingMinusBaseline"]["fallbackPercentagePoints"], -60)
        trace = targeting / "trace.log"
        self.invoke("check-profile.py", "targeting", trace, automatic=True, failure="Unexpected activity")
        self.invoke(script, "--activity-pair", targeting, baseline, failure="Activity pair requires")
        lines = trace.read_text(encoding="utf-8").splitlines()
        result_index, = [i for i, line in enumerate(lines) if line.startswith("BA_PROFILE_RESULT ")]
        valid = result["targeting"]

        def reject(row, error):
            lines[result_index] = "BA_PROFILE_RESULT " + json.dumps(row)
            trace.write_text("\n".join(lines) + "\n", encoding="utf-8")
            self.invoke(script, "--activity-pair", baseline, targeting, failure=error)

        for changes in (dict(workers=4), dict(activity={}),
                        dict(activity=valid["activity"] | dict(windows=valid["activity"]["windows"][:-1]))):
            reject(valid | changes, "Invalid activity settings")
        for changes, error in (
                (dict(slowestTick={}), "interval"), (dict(busiestCasualtyTick=None), "interval"),
                (dict(matchId=2), "interval"), (dict(throughNanos=4_999_999_999), "interval"),
                (dict(throughTick=299), "interval"), (dict(sector=2), "interval"),
                (dict(soldierDeaths=False), "interval"), (dict(spawnEntityQueries=10), "interval"),
                (dict(peakQueued=0), "interval"), (dict(peakParticles=-1), "interval"),
                (dict(particlePolls=0), "interval"), (dict(renderAllocatedBytes=-1), "interval"),
                (dict(framesOver40Ms=0), "interval"), (dict(frameP99Nanos=52_000_000), "interval"),
                (dict(soldierReplacements=2), "totals"), (dict(frameMaxNanos=73_000_000), "totals"),
                (dict(frames=141), "totals")):
            with self.subTest(changes=changes):
                row = json.loads(json.dumps(valid))
                row["activity"]["windows"][0].update(changes)
                reject(row, error)
        write(targeting, particles="MINIMAL")
        self.invoke(script, "--activity-pair", baseline, targeting, failure="different particles")
