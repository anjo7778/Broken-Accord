"""Hosted parser fixtures only. These rows cannot establish in-game behavior."""
import json
import os
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4

from capacity_evidence import LOCAL, RESULT, RUN, compare, read, summarize
from target_evidence import OUTCOMES


def fixture(arm, burst=1):
    nearest = arm == "nearest"
    points, steps = [], []
    orders = 0
    for tick in range(5, 221, 5):
        index = tick//5
        deaths = burst*max(0, index-4)
        returns = burst*max(0, index-20)
        pending = deaths-returns
        orders += 512-pending
        applied = (index-1)*300
        scans = orders-applied
        if tick > 40:
            steps.append([512-pending, pending, deaths, returns, 512+returns, 512+returns, 1, 0, 0, 0,
                          orders, scans, index*500 if nearest else 0, scans*(700 if nearest else 900), orders])
        if tick not in (40, 100, 160, 220):
            continue
        b = dict(matchId=1, botsPerSide=256, battleTick=tick, sector=1, lastAdvanceTick=0,
                 liveSoldiers=512-pending, pendingReplacements=pending, unprocessedDeaths=0,
                 spawnRetries=0, soldierDeaths=deaths, soldierReplacements=returns, rifleShots=index-1,
                 orders=orders, providerTargets=applied, fallbackScans=scans, localTargets=scans-5,
                 spawnCollisionChecks=512+returns, spawnEntityQueries=512+returns, navigationRequests=orders,
                 localDistances=0 if nearest else scans*500, localPredicates=0 if nearest else scans*50,
                 localSetupNanos=index*500 if nearest else 0, localSearchNanos=scans*(700 if nearest else 900))
        p = dict.fromkeys(OUTCOMES, 0)
        p.update(workers=2, candidates=1, adaptive=0, grid=0, accepted=index, splitBatches=index,
                 failed=0, expired=0, rejected=0, completed=index-1, submittedTasks=2*index,
                 pending=1, queued=0, applied=applied, invalidated=0)
        local = dict.fromkeys(LOCAL, 0)
        if nearest:
            local.update(bindings=1, boundPasses=index, searches=scans, boundSearches=scans,
                         selected=scans-5, rosterEntries=scans*500, distances=scans*250, predicates=scans)
        points.append(dict(battle=b, provider=p, local=local, nanos=tick*50_000_000,
                           cpu=tick*80_000_000, allocated=tick*5000))
    def frames(n):
        return dict(count=n, total=n*40_000_000, p95=40_000_000, p99=40_000_000, worst=40_000_000,
                    over40=0, over50=0, slowCount=(n+99)//100, slowSum=((n+99)//100)*40_000_000)
    mods = dict(minecraft="1.21.1", neoforge="21.1.262", tacz="1.2.0-hotfix2", activeragdoll="0.6.1",
                brokenaccord="dev", brokenaccord_performance="1.0.0", ba_integrated_profile="absent",
                sodium="absent", ferritecore="absent", immediatelyfast="absent", entityculling="absent",
                lithium="absent")
    return dict({key: os.environ[key] for key in RUN}, GITHUB_JOB="fixture", sample=str(uuid4()), arm=arm,
                seed=21010074, java=21, mods=mods, processors=2, heapLimit=3840*1024**2, peakUsed=12345,
                display=dict(width=1280, height=720, scale=2, limit=30, vsync=False, render=5, simulation=5,
                             entityDistance=1, graphics="FANCY"),
                steps=steps, boundaries=points, ticks=[45_000_000]*180, frames=frames(224),
                frameWindows=[frames(74), frames(75), frames(75)], renderAllocatedBytes=4321,
                firstFrameNanos=2_020_000_000, lastFrameNanos=10_980_000_000,
                first={k: dict(tick=t, nanos=t*50_000_000)
                       for k, t in (("rifleShots", 10), ("soldierDeaths", 25), ("soldierReplacements", 105))})


def stage(folder, data, origin=0):
    arm = data["arm"]
    def census(tick):
        s = data["steps"][(tick-45)//5]
        return f"assigned=256/256 orders={s[10]} deaths={s[2]} replacements={s[3]}"
    log = f"""BA_CLIENT CAPACITY LIMIT default=8 rejected=257 ui=true server=true
BA_CLIENT CAPACITY START match=1 side=NATO bots=256 tickets=1000 seconds=120 sectors=2 commands=true squads=false mods=true
BA_CLIENT CAPACITY ACTIVE role=NATO slots=2 survival=true
BA_CLIENT CAPACITY ROUTE seed=21010074 origin={origin},-60,0 facing=NORTH player=0,-60,13
BA_CLIENT CAPACITY SAMPLE tick=5 assigned=256/256 deployed=256/256 live=256/256 retries=0 failedAttempts=0/0 moved=0/0 orders=512 tickets=1000
BA_CLIENT CAPACITY LOSS tick=25 nextDue=105 pending=1 retry=0
BA_CLIENT CAPACITY SAMPLE tick=60 {census(60)}
BA_CLIENT CAPACITY RETURN tick=105 firstLoss=25 earliestDue=105 retry=0 replacements=1
BA_CLIENT CAPACITY SAMPLE tick=120 {census(120)}
BA_CLIENT CAPACITY SAMPLE tick=180 {census(180)}
{RESULT}{json.dumps(data)}
BA_CLIENT CAPACITY SAMPLE tick=240 assigned=256/256
BA_CLIENT CAPACITY DRAIN arm={arm} pending=0 queued=0
BA_CLIENT CAPACITY RESET tick=240 peak=256/256 together=512 moved=256/256 orders=24000 localTargets=10000 providerTargets=14000 targetingFailures=0 shots=60 arrows=0 hits=44 deaths=44 replacements=28 tickets=980 soldiers=0 arrowsLeft=0
BA_CLIENT CAPACITY PASS bots=512 defaults=8 respawns=0 cleaned=true
BA_CAPACITY_LAUNCH oom=0
"""
    path = folder / arm
    path.mkdir(exist_ok=True)
    (path / "steps.log").write_text(log)
    (path / "validation.log").write_text(read(path / "steps.log", arm)[2] + "\n")
    return path


class Checks(unittest.TestCase):
    def test_pair(self):
        with tempfile.TemporaryDirectory() as tmp:
            a, b = (stage(Path(tmp), fixture(arm)) for arm in ("control", "nearest"))
            pair = compare(a, b)
            self.assertEqual(25, pair["nearest"]["frames"]["onePercentLow"])
            self.assertEqual(20, pair["control"]["effectiveTps"])
            self.assertEqual(-250, pair["nearestMinusControl"]["distances"])
            self.assertEqual(24, pair["nearest"]["battle"]["soldierReplacements"])
            self.assertEqual(105, pair["nearest"]["windows"][1]["busiestReturn"]["tick"])
            searches = pair["nearest"]["perSearch"]["searches"]
            self.assertEqual(round(0.7 + 18/searches, 3), pair["nearest"]["perSearch"]["microsPerSearchIncludingSetup"])
            self.assertLess(pair["nearestMinusControl"]["searchUs"], 0)

    def test_concurrent_losses_and_returns(self):
        report = summarize(fixture("nearest", burst=2), "nearest")
        groups = report["orderGroups"]
        self.assertEqual(12, groups["noReturn"]["count"])
        self.assertNotIn("oneReturn", groups)
        self.assertEqual(24, groups["multiReturn"]["count"])
        self.assertEqual(groups["multiReturn"], groups["multiLossAndReturn"])
        self.assertEqual(32, report["peakWaiting"])
        self.assertEqual(480, report["lowLive"])

    def test_mixed(self):
        for arm in ("control", "nearest"):
            row = fixture(arm)
            row["boundaries"][1]["local"]["bindings"] = 2
            with self.assertRaises(ValueError):
                summarize(row, arm)

    def test_lost_observations(self):
        for mutate in (lambda d: d["ticks"].pop(), lambda d: d["steps"][0].__setitem__(1, 0),
                       lambda d: d["frames"].update(over50=1), lambda d: d["frameWindows"].pop(),
                       lambda d: d["first"]["soldierReplacements"].update(tick=95),
                       lambda d: d["boundaries"][1]["battle"].update(orders=0),
                       lambda d: d["boundaries"][1]["provider"].update(pending=0),
                       lambda d: d["boundaries"][1]["provider"].update(workers=1),
                       lambda d: d.update(GITHUB_RUN_ATTEMPT="0"),
                       lambda d: d["mods"].update(sodium="loaded")):
            row = fixture("nearest")
            mutate(row)
            with self.assertRaises(ValueError):
                summarize(row, "nearest")

    def test_artifacts(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            control, nearest = fixture("control"), fixture("nearest")
            a = stage(root, control)
            b = stage(root, nearest, origin=1)
            with self.assertRaises(ValueError):
                compare(a, b)
            nearest["display"]["width"] += 1
            stage(root, nearest)
            with self.assertRaises(ValueError):
                compare(a, b)
            nearest["display"]["width"] -= 1
            nearest["sample"] = control["sample"]
            stage(root, nearest)
            with self.assertRaises(ValueError):
                compare(a, b)
            stage(root, fixture("nearest"))
            (b / "validation.log").write_text((a / "validation.log").read_text())
            with self.assertRaises(ValueError):
                compare(a, b)

    def test_teardown(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = stage(Path(tmp), fixture("nearest")) / "steps.log"
            log = path.read_text()
            for original, replacement in (("queued=0", "queued=1"), ("oom=0", "oom=1"),
                                          ("cleaned=true", "cleaned=false"), ("earliestDue=105", "earliestDue=106"),
                                          ("tick=60 assigned=256/256", "tick=60 assigned=255/256"),
                                          (RESULT, RESULT + "{}\n" + RESULT)):
                path.write_text(log.replace(original, replacement))
                with self.assertRaises(ValueError):
                    read(path, "nearest")


if __name__ == "__main__":
    unittest.main()
