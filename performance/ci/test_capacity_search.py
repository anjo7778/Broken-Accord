"""Hosted parser fixtures only. These rows cannot establish in-game behavior."""
import json
import os
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4

from capacity_evidence import LOCAL, PHASES, RESULT, RUN, compare, phase_breakdown, read, summarize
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


def phases(arm):
    return dict(schema=1, arm=arm, match=1,
                ticks=[[t, 20_000_000+t, 1_000_000+t] for t in range(41, 221)],
                shots=[[t, 1] for t in range(45, 221, 5)])


def stage(folder, data, origin=0):
    arm = data["arm"]
    def census(tick):
        s = data["steps"][(tick-45)//5]
        return f"assigned=256/256 orders={s[10]} shots={tick//5-1} deaths={s[2]} replacements={s[3]}"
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
{PHASES}{json.dumps(phases(arm))}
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

    def test_phase_edges_and_window_cuts(self):
        with tempfile.TemporaryDirectory() as tmp:
            data = fixture("nearest")
            path = stage(Path(tmp), data)
            phase = read(path / "steps.log", "nearest")[1]["orderPhases"]
        self.assertEqual(35, phase["complete"]["count"])
        self.assertEqual(list(range(45, 220, 5)), [g["tick"] for g in phase["groups"]])
        self.assertEqual([41, 42, 43, 44], [r[0] for r in phase["leading"]])
        self.assertEqual(220, phase["trailing"]["tick"])
        self.assertEqual(1, len(phase["trailing"]["timings"]))
        raw = phase["leading"] + [r for g in phase["groups"] for r in g["timings"]]
        raw += phase["trailing"]["timings"]
        self.assertEqual(list(range(41, 221)), [r[0] for r in raw])
        self.assertEqual(data["ticks"], [r[1] for r in raw])
        for group in phase["groups"]:
            t = group["tick"]
            self.assertEqual(list(range(t, t+5)), [r[0] for r in group["timings"]])
            self.assertEqual([t+1, 45_000_000, 20_000_001+t, 1_000_001+t], group["timings"][1])
        self.assertEqual(dict(count=0, totals=None, offsets=None), phase["byActivity"]["silentReturn"])
        self.assertEqual(23, phase["byActivity"]["firingReturn"]["count"])
        self.assertEqual(12, phase["byActivity"]["firingNoReturn"]["count"])

    def test_phase_zero_shots_are_observations(self):
        data = fixture("control")
        trace = phases("control")
        orders = summarize(data, "control")["orderSamples"]
        for index in (0, 12):
            trace["shots"][index][1] = 0
            trace["shots"][index+1][1] = 2
        trace["ticks"][5][1:] = [31_000_000, 19_000_000]
        stats = phase_breakdown(data, trace, orders, {60: 11, 120: 23, 180: 35})["byActivity"]
        self.assertEqual([1, 1, 11, 22], [stats[k]["count"] for k in
                         ("silentNoReturn", "silentReturn", "firingNoReturn", "firingReturn")])
        self.assertEqual(0, stats["silentNoReturn"]["totals"]["shots"])
        self.assertEqual(1, stats["silentReturn"]["totals"]["returns"])
        offset = stats["silentNoReturn"]["offsets"][1]
        self.assertEqual(31, offset["overworld"]["p95Ms"])
        self.assertEqual(19, offset["serverPost"]["p95Ms"])
        self.assertEqual(45, offset["server"]["p95Ms"])

    def test_post_tail_after_server_sample_stays_unpaired(self):
        data = fixture("control")
        orders = summarize(data, "control")["orderSamples"]
        trace = phases("control")
        # At 220 the LOW observer serializes RESULT after stopping its own clock.
        trace["ticks"][-1][2] = 90_000_000
        report = phase_breakdown(data, trace, orders, {60: 11, 120: 23, 180: 35})
        self.assertEqual(90_000_000, report["trailing"]["timings"][0][3])
        self.assertEqual(0, report["complete"]["offsets"][0]["serverPost"]["over50"])

    def test_phase_missing_and_contradictory_samples(self):
        data = fixture("nearest")
        orders = summarize(data, "nearest")["orderSamples"]
        for mutate in (lambda p: p.update(schema=True), lambda p: p.update(match=2),
                       lambda p: p.update(arm="control"), lambda p: p["ticks"].pop(),
                       lambda p: p["ticks"][5].__setitem__(0, 45),
                       lambda p: p["ticks"][0].__setitem__(1, 45_000_001),
                       lambda p: p["ticks"][1].__setitem__(2, 0),
                       lambda p: p["ticks"][4].__setitem__(2, 1),
                       lambda p: p["ticks"][4].__setitem__(1, 45_000_000),
                       lambda p: p["shots"].pop(), lambda p: p["shots"][0].pop(),
                       lambda p: p["shots"][1].__setitem__(0, 45),
                       lambda p: p["shots"][2].__setitem__(1, False),
                       lambda p: p["shots"][5].__setitem__(1, -1),
                       lambda p: p["shots"][-1].__setitem__(1, 0)):
            trace = phases("nearest")
            mutate(trace)
            with self.assertRaises(ValueError):
                phase_breakdown(data, trace, orders, {60: 11, 120: 23, 180: 35})
        with self.assertRaisesRegex(ValueError, "census"):
            phase_breakdown(data, phases("nearest"), orders, {60: 12, 120: 23, 180: 35})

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
                                          (PHASES, ""), (PHASES, PHASES + "{}\n" + PHASES),
                                          (RESULT, RESULT + "{}\n" + RESULT)):
                path.write_text(log.replace(original, replacement))
                with self.assertRaises(ValueError):
                    read(path, "nearest")


if __name__ == "__main__":
    unittest.main()
