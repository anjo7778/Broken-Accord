"""Hosted-only fixtures for the observer evidence tools. Generates no client evidence."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from activity_cases import ActivityCases
from local_cases import LocalCases

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    sys.exit("Hosted Actions only")

HERE = Path(__file__).resolve().parent
VARIANTS = ("baseline", "lithium", "targeting", "both")


def warmup(**changes):
    marker = dict(matchId=1, previousSector=1, sector=1, advance=0, due=0, restored=0, start=200,
                  warmupTicks=200, waitTicks=0, waitNanos=0, live=16, world=16)
    return "BA_SPECTATOR_WARMUP " + json.dumps(marker | changes) + "\n"


def example(variant, repeat):
    active = variant in ("targeting", "both")
    n = int(active)
    return dict(
        sampleId=f"fixture-{variant}-{repeat}", variant=variant, gameMode="spectator",
        seed="99", dimension="overworld", width=1920, height=1080, guiScale=2, displayChanged=False,
        frameLimit=60, vsync=False, renderDistance=5, simulationDistance=5, entityDistance=1.0,
        graphics="FANCY", ticksOver50Ms=0, longestTickMs=32, framesOver50Ms=2,
        longestFrameIntervalMs=72, firstFrameGapMs=8, lastFrameGapMs=19,
        processors=4, heapLimit=1000000, java="21", requestedSeconds=300, seconds=300.02,
        end="elapsed", paused=False, ticks=6000, frames=12000, sampledHeapBytes=400000,
        tickP50Ms=8, tickP95Ms=12, tickP99Ms=22, frameIntervalP50Ms=25, frameIntervalP95Ms=30,
        frameIntervalP99Ms=36, onePercentLowFps=26, peakSoldiers=16, emptyPolls=0,
        neoforge="fixture", brokenaccord="fixture", tacz="fixture", activeragdoll="fixture",
        lithium="fixture" if variant in ("lithium", "both") else "absent",
        brokenaccord_performance="fixture" if active else "absent",
        sodium="absent", immediatelyfast="absent", entityculling="absent", ferritecore="absent",
        workers=2*n, grid=0, candidates=n, adaptive=0, initialPending=n, finalPending=0,
        peakPending=n, peakQueued=n, queuedTicks=3*n, longestQueuedTicks=2*n,
        accepted=99*n, completed=99*n, expired=n, failed=0, applied=1000*n, rejected=0,
        submittedTasks=99*n, splitBatches=0, invalidated=3*n,
        invalidSeeker=n, invalidTarget=n, outsideRange=0, predicateVeto=n, alternateApplied=0,
        targetingActivity="active" if active else "absent", battleWindow="aligned", botsPerSide=8,
        rosterTrace="verified", matchId=1, rosterMatchId=1, startBattleTick=200, endBattleTick=6200,
        startSector=1, endSector=1, emptyPollTicks=[], redeployments=[], redeploymentPolls=0,
        unexpectedEmptyPolls=0,
        battle=dict(orders=1500, fallbackScans=1500-900*n, providerTargets=900*n,
                    localTargets=500, natoPlayerSeconds=0, edcPlayerSeconds=0,
                    spectatorSeconds=300, watcherSeconds=0))


def stopped(variant):
    row = dict(matchId=1, winner="NONE", inactive=True, natoDeployed=8, edcDeployed=8,
               rifleShots=380, soldierDeaths=51, arrowsFired=0, soldierFallbacks=0,
               targetingFailures=0, remainingSoldiers=0, remainingArrows=0, worldSoldiers=0)
    if variant in ("targeting", "both"):
        row.update(pending=0, queued=0)
    return row


class ProfileEvidence(ActivityCases, LocalCases, unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def invoke(self, script, *args, repeat=1, failure=None, automatic=False, candidates=1, pilot=False,
               role="spectator", optimizer="none", worker_limit=""):
        env = dict(os.environ, BA_PROFILE_MODE="spectator" if role == "spectator" else "survival",
                   BA_PROFILE_FIXTURE="fixture", BA_PROFILE_CAMERA="fixed", BA_PROFILE_RENDERER="fixture",
                   BA_PROFILE_ROLE=role,
                   BA_PROFILE_BOTS="8", BA_PROFILE_REPEAT=str(repeat), BA_PROFILE_SECONDS="60" if automatic else "300",
                   BA_PROFILE_DRIVE="spectator-8" if automatic else "", BA_PROFILE_CANDIDATES=str(candidates),
                   BA_TARGET_OWNER="builtin", BA_OPTIONAL_OPTIMIZER=optimizer, BA_PROFILE_WORKERS=worker_limit)
        if pilot:
            env.update(BA_PROFILE_DRIVE="approach-8", BA_PROFILE_SECONDS="300")
        run = subprocess.run([sys.executable, HERE / script, *args], cwd=self.root, env=env,
                             capture_output=True, text=True, timeout=20)
        if failure:
            self.assertNotEqual(run.returncode, 0)
            self.assertIn(failure, run.stderr)
        else:
            self.assertEqual(run.returncode, 0, run.stderr)
        return run.stdout

    def record(self, row, repeat=1, failure=None, role="spectator"):
        log = self.root / "fixture.log"
        log.write_text("BA_PROFILE_RESULT " + json.dumps(row) + "\n", encoding="utf-8")
        dest = self.root / (row["sampleId"] + ".json")
        self.invoke("check-profile.py", row["variant"], log, dest, repeat=repeat, failure=failure, role=role)
        self.assertEqual(dest.exists(), failure is None)
        return dest

    def test_rejections(self):
        for changes, reason in [
                (dict(displayChanged=True), "stable display"),
                (dict(firstFrameGapMs=300020), "sampling edges"),
                (dict(longestTickMs=50.01), "long intervals"),
                (dict(framesOver50Ms=0), "long intervals"),
                (dict(peakQueued=17), "queue samples"),
                (dict(longestQueuedTicks=4), "queue samples"),
                (dict(peakPending=2), "Unaccounted targeting batches"),
                (dict(finalPending=1), "Unaccounted targeting batches"),
                (dict(expired=-1), "monotonic counters"),
                (dict(battleWindow="round_changed"), "active battle"),
                (dict(botsPerSide=16), "differs from the fixture"),
                (dict(applied=899), "Inconsistent or absent targeting use")]:
            with self.subTest(changes=changes):
                self.record(example("targeting", 1) | changes, failure=reason)
        row = example("baseline", 1)
        row["battle"]["watcherSeconds"] = 1
        self.record(row, failure="Observed role")

    def test_live_outcomes(self):
        active = example("targeting", 1)
        for change in (dict(invalidated=2), dict(invalidSeeker=-1, invalidTarget=3),
                       dict(alternateApplied=1), dict(candidates=3, alternateApplied=4),
                       dict(candidates=4), dict(predicateVeto=True), dict(outsideRange=1)):
            with self.subTest(change=change):
                self.record(active | change, failure="live validation outcomes")
        missing = active.copy()
        del missing["invalidTarget"]
        self.record(missing, failure="live validation outcomes")
        self.record(example("baseline", 1) | dict(invalidated=1, predicateVeto=1),
                    failure="live validation outcomes")
        self.record(active | dict(candidates=3, alternateApplied=2))

    def test_redeployment_evidence(self):
        gap = {"matchId": 9, "from": 1, "to": 2, "advance": 260, "due": 280,
               "restored": 280, "live": 16, "world": 16, "emptyTicks": 20, "polls": 1}
        trace = dict(rosterTrace="verified", matchId=9, rosterMatchId=9, startBattleTick=200,
                     endBattleTick=6200, startSector=1, endSector=2, emptyPolls=1, emptyPollTicks=[260],
                     redeploymentPolls=1, unexpectedEmptyPolls=0, redeployments=[gap])
        row = example("baseline", 1)
        cases = [
            dict(rosterTrace="missing_counters"), dict(rosterTrace="unfinished_gap"),
            dict(emptyPollTicks=[259]), dict(emptyPollTicks=[280]), dict(emptyPollTicks=[]),
            dict(rosterMatchId=2), dict(endBattleTick=6201), dict(unexpectedEmptyPolls=1),
            dict(endSector=3, redeployments=[gap, gap]),
            dict(emptyPolls=2, redeploymentPolls=2, emptyPollTicks=[265, 265],
                 redeployments=[gap | dict(polls=2)])]
        for edit in ({"to": 3}, dict(matchId=7), dict(restored=281), dict(emptyTicks=21),
                     dict(due=281, restored=281), dict(world=0), dict(world=3), dict(live=1, world=1)):
            cases.append(dict(redeployments=[gap | edit]))
        for change in cases:
            with self.subTest(change=change):
                self.record(row | trace | change, failure="active battle")
        self.record(row | dict(emptyPolls=1), failure="active battle")
        self.record(row | trace)
        second = gap | {"from": 2, "to": 3, "advance": 500, "due": 520, "restored": 520}
        self.record(example("both", 2) | trace | dict(endSector=3, emptyPolls=2, redeploymentPolls=2,
                    emptyPollTicks=[279, 519], redeployments=[gap, second]), repeat=2)

    def test_boundary_recovery(self):
        gap = {"matchId": 9, "from": 1, "to": 2, "advance": 6199, "due": 6219,
               "restored": 6219, "live": 16, "world": 16, "emptyTicks": 20, "polls": 1}
        edge = dict(tick=6200, advance=6199, due=6219, live=0, world=0, restored=0)
        row = example("baseline", 1) | dict(
            rosterTrace="verified", matchId=9, rosterMatchId=9, startBattleTick=200, endBattleTick=6200,
            startSector=1, endSector=2, emptyPolls=1, emptyPollTicks=[6200], redeploymentPolls=1,
            unexpectedEmptyPolls=0, redeployments=[gap], rosterObservedThroughTick=6219,
            postWindowTicks=19, rosterBoundary=edge)
        for bad in (dict(postWindowTicks=0), dict(postWindowTicks=18), dict(rosterObservedThroughTick=6220),
                    dict(postWindowTicks=20, rosterObservedThroughTick=6220,
                         rosterBoundary=edge | dict(advance=6200, due=6220)),
                    dict(emptyPollTicks=[6201]), dict(rosterBoundary=None), dict(firstRosterFault={}),
                    dict(rosterBoundary=edge | dict(world=1)), dict(rosterBoundary=edge | dict(tick=6201)),
                    dict(redeployments=[gap | dict(restored=6220)]),
                    dict(redeployments=[gap | dict(live=15)]), dict(rosterTrace="unfinished_gap")):
            with self.subTest(change=bad):
                self.record(row | bad, failure="active battle")
        self.record(row)
        self.record(row | dict(sampleId="no-edge-poll", emptyPolls=0, emptyPollTicks=[],
                               redeploymentPolls=0, redeployments=[gap | dict(polls=0)]))

    def test_casualty_evidence(self):
        # Fictional recovery. An observed initial deadline alone cannot validate a window.
        steps = [dict(tick=t, live=0, world=0, pending=14, unprocessed=2, deaths=38,
                      next=400, last=520, retries=0) for t in range(396, 400)]
        steps.append(dict(tick=400, live=2, world=2, pending=14, unprocessed=0, deaths=40,
                          next=415, last=540, retries=0))
        transfer = {"matchId": 1, "from": 1, "to": 2, "advance": 260, "due": 280,
                    "restored": 280, "live": 16, "world": 16, "emptyTicks": 20, "polls": 1}
        gap = dict(matchId=1, sector=2, start=396, due=400, emptyTicks=4, polls=1, steps=steps)
        row = example("baseline", 1) | dict(
            seed="21010074", dimension="minecraft:overworld", requestedSeconds=60, seconds=60.01,
            ticks=1200, rosterTrace="verified", matchId=1, rosterMatchId=1, startBattleTick=200,
            endBattleTick=1400, startSector=1, endSector=2, emptyPolls=2, emptyPollTicks=[262, 399],
            redeployments=[transfer], redeploymentPolls=1, unexpectedEmptyPolls=0,
            casualtyGaps=[gap], casualtyPolls=1, cleanup=stopped("baseline"))
        row["battle"]["spectatorSeconds"] = 60
        log = self.root / "casualty.log"

        def check(changes, failure="active battle"):
            log.write_text(warmup() + "BA_PROFILE_RESULT " + json.dumps(row | changes) + "\n", encoding="utf-8")
            self.invoke("check-profile.py", "baseline", log, automatic=True, failure=failure)

        from profile_evidence import timed_empty_ticks
        check({}, None)
        self.assertEqual(timed_empty_ticks(row), dict(redeployment=20, casualties=4))
        check(dict(emptyPolls=1, emptyPollTicks=[262], casualtyPolls=0,
                   casualtyGaps=[gap | dict(polls=0)]), None)
        for changes in (dict(steps=steps[:-1]), dict(due=401), dict(matchId=2), dict(sector=1),
                        dict(emptyTicks=3), dict(polls=0)):
            check(dict(casualtyGaps=[gap | changes]))
        for i, change in ((1, dict(tick=396)), (1, dict(world=1)), (1, dict(retries=1)),
                          (1, dict(pending=13)), (1, dict(next=405)), (1, dict(deaths=39)),
                          (2, dict(live=1, world=1, pending=13)), (4, dict(world=1)),
                          (4, dict(live=0, world=0, pending=16)), (4, dict(last=535))):
            altered = steps.copy()
            altered[i] = steps[i] | change
            check(dict(casualtyGaps=[gap | dict(steps=altered)]))
        check(dict(casualtyGaps=[gap, gap]))
        check(dict(emptyPollTicks=[262, 400]))
        check(dict(incompleteCasualtyGap=gap))
        check(dict(casualtyPolls=0))
        self.record(row | dict(requestedSeconds=300, seconds=300.01), failure="active battle")

    def test_automatic_spectator(self):
        log = self.root / "automatic.log"

        def automatic(variant):
            row = example(variant, 1) | dict(seed="21010074", dimension="minecraft:overworld",
                                            requestedSeconds=60, seconds=60.01, ticks=1200, endBattleTick=1400,
                                            cleanup=stopped(variant))
            row["battle"]["spectatorSeconds"] = 60
            return row

        for variant in VARIANTS:
            row = automatic(variant)
            log.write_text(warmup() + "BA_PROFILE_RESULT " + json.dumps(row) + "\n", encoding="utf-8")
            result = self.invoke("check-profile.py", variant, log, automatic=True)
            self.assertIn("BA_PROFILE_DIAGNOSTIC_ONLY", result)
            if variant in ("targeting", "both"):
                self.invoke("check-profile.py", variant, log, automatic=True, candidates=3,
                            failure="Observed candidate count")
                ranked = row | dict(candidates=3, alternateApplied=1)
                log.write_text(warmup() + "BA_PROFILE_RESULT " + json.dumps(ranked) + "\n", encoding="utf-8")
                self.invoke("check-profile.py", variant, log, automatic=True, candidates=3)
            self.invoke("check-profile.py", variant, log, self.root / "forbidden.json",
                        automatic=True, failure="Unexpected automatic spectator window")
            row["seed"] = "99"
            log.write_text(warmup() + "BA_PROFILE_RESULT " + json.dumps(row) + "\n", encoding="utf-8")
            self.invoke("check-profile.py", variant, log, automatic=True,
                        failure="Unexpected automatic spectator window")

        row = automatic("both")
        enabled = row["cleanup"]
        for edit in (dict(matchId=2), dict(winner="NATO"), dict(inactive=False), dict(error="failed"),
                     dict(natoDeployed=7), dict(edcDeployed=7), dict(rifleShots=0), dict(soldierDeaths=0),
                     dict(arrowsFired=1), dict(soldierFallbacks=1), dict(targetingFailures=1),
                     dict(remainingSoldiers=1), dict(remainingArrows=1), dict(worldSoldiers=1),
                     dict(pending=1), dict(queued=1), dict(pending=False)):
            with self.subTest(cleanup=edit):
                log.write_text(warmup() + "BA_PROFILE_RESULT " + json.dumps(row | dict(cleanup=enabled | edit)) + "\n",
                               encoding="utf-8")
                self.invoke("check-profile.py", "both", log, automatic=True, failure="cleanup evidence")
        for missing in (None, stopped("baseline")):
            log.write_text(warmup() + "BA_PROFILE_RESULT " + json.dumps(row | dict(cleanup=missing)) + "\n", encoding="utf-8")
            self.invoke("check-profile.py", "both", log, automatic=True, failure="cleanup evidence")

    def test_approach_pilot(self):
        log = self.root / "approach.log"
        layout = "BA_SPECTATOR_APPROACH layout=offset-v1 blocks=960\n"
        minutes = [dict(elapsedMs=i * 60000 + 1, through=200 + 1200*i, matchId=1, orders=300,
                        localTargets=100, providerTargets=0, soldierDeaths=3, spectatorSeconds=60)
                   for i in range(1, 6)]
        row = example("baseline", 1) | dict(
            seed="21010074", dimension="minecraft:overworld", heapLimit=3840*1024*1024,
            frameLimit=30, width=1280, height=720, rosterTrace="verified", matchId=1, rosterMatchId=1,
            startBattleTick=200, endBattleTick=6200, startSector=1, endSector=1,
            emptyPollTicks=[], redeployments=[], redeploymentPolls=0, unexpectedEmptyPolls=0,
            approachMinutes=minutes)
        row["battle"]["soldierDeaths"] = 15

        def check(sample, reason=None, prefix=layout):
            log.write_text(prefix + warmup() + "BA_PROFILE_RESULT " + json.dumps(sample) + "\n", encoding="utf-8")
            return self.invoke("check-profile.py", "baseline", log, pilot=True, failure=reason)

        self.assertIn("BA_PROFILE_DIAGNOSTIC_ONLY", check(row))
        dest = self.root / "forbidden.json"
        self.invoke("check-profile.py", "baseline", log, dest, pilot=True, failure="Unexpected approach")
        self.invoke("check-profile.py", "baseline", log, dest, failure="cannot be reused")
        self.assertFalse(dest.exists())
        check(row, "Unexpected approach", prefix="")
        check(row, "Unexpected approach", prefix=layout*2)
        check(row | dict(approachMinutes=minutes[:-1]), "Incomplete approach")
        for change in (dict(matchId=2), dict(through=2600), dict(elapsedMs=179999), dict(localTargets=0),
                       dict(soldierDeaths=0), dict(providerTargets=1), dict(spectatorSeconds=61)):
            altered = minutes.copy()
            altered[2] = minutes[2] | change
            check(row | dict(approachMinutes=altered), "approach minute 3")
        check(row | dict(battle=row["battle"] | dict(orders=1501)), "Approach totals")
        check(row | dict(battle=row["battle"] | dict(soldierDeaths=16)), "Approach totals")

    def write_short(self, folder, variant=None, *, optimizer="none", worker_limit="", proof=None, **changes):
        variant = variant or folder.name
        row = example(variant, 1) | dict(
            seed="21010074", dimension="minecraft:overworld", requestedSeconds=60, seconds=60.01,
            width=1280, height=720, frameLimit=30, ticks=1200, frames=1697, rosterTrace="verified",
            heapLimit=3840 * 1024 * 1024,
            matchId=1, rosterMatchId=1, startBattleTick=200, endBattleTick=1400, startSector=1,
            endSector=1, emptyPollTicks=[], redeployments=[], redeploymentPolls=0,
            unexpectedEmptyPolls=0, cleanup=stopped(variant)) | changes
        row["battle"]["spectatorSeconds"] = 60
        trace = folder / "trace.log"
        trace.write_text("BA_SPECTATOR_FRONT sector=1 sectors=12\n"
                         + (warmup() if proof is None else proof)
                         + f"BA_PROFILE_BEGIN variant={variant} mode=spectator seconds=60\n"
                         "BA_PROFILE_RESULT " + json.dumps(row) + "\n"
                         "BA_SPECTATOR_DONE bots=8 sectors=12 warmup=200 lastSector=1 end=elapsed\n",
                         encoding="utf-8")
        validation = self.invoke("check-profile.py", variant, trace, automatic=True,
                                 candidates=row["candidates"] or 1, optimizer=optimizer, worker_limit=worker_limit)
        tag, label = (("BA_SPECTATOR_VERIFIED", variant) if optimizer == "none"
                      else ("BA_OPTIMIZER_VERIFIED", optimizer))
        receipt = (f"{tag} {os.environ['GITHUB_SHA']} {os.environ['GITHUB_RUN_ID']} "
                   f"{os.environ['GITHUB_RUN_ATTEMPT']} {label}\n")
        (folder / "validation.log").write_text(validation + receipt, encoding="utf-8")

    def test_optimizer_pair(self):
        plain, treatment = self.root / "plain", self.root / "trial"
        plain.mkdir()
        treatment.mkdir()
        self.write_short(plain, "baseline", processCpuSeconds=100)

        def write(name, **changes):
            row = {name: "fixture-version", "sampleId": "trial-" + name, "frameIntervalP95Ms": 27,
                   "sampledHeapBytes": 300000}
            row.update(changes)
            self.write_short(treatment, "baseline", optimizer=name, **row)

        def compare(name, failure=None):
            return self.invoke("compare-spectators.py", "--optimizer-pair", name, plain, treatment,
                               failure=failure)

        for name in ("sodium", "immediatelyfast", "entityculling", "ferritecore"):
            write(name)
            report = json.loads(compare(name))
            self.assertEqual(report["optimizer"], name)
            self.assertEqual(report["observedVersion"], "fixture-version")
            self.assertEqual(report["visualReview"], "pending")
            self.assertEqual(report["trialMinusBaseline"]["frameIntervalP95Ms"], -3)
            self.assertEqual(report["trialMinusBaseline"]["sampledHeapBytes"], -100000)
            self.assertIsNone(report["trialMinusBaseline"]["processCpuSeconds"])
        compare("lithium", "isolated optimizer name")
        compare("sodium", "isolated optimizer")
        write("ferritecore", processCpuSeconds=104.25)
        self.assertEqual(json.loads(compare("ferritecore"))["trialMinusBaseline"]["processCpuSeconds"], 4.25)
        receipt = treatment / "validation.log"
        receipt.write_text(receipt.read_text(encoding="utf-8").replace(
            "BA_OPTIMIZER_VERIFIED", "BA_SPECTATOR_VERIFIED"), encoding="utf-8")
        compare("ferritecore", "validation or attempt differs")
        write("ferritecore", sampleId="fixture-baseline-1")
        compare("ferritecore", "Reused optimizer sample")
        write("ferritecore", renderDistance=8)
        compare("ferritecore", "different renderDistance")
        write("ferritecore", sampledHeapBytes=0)
        compare("ferritecore", "sampled heap")
        write("ferritecore", processCpuSeconds=-1)
        compare("ferritecore", "process CPU duration")
        self.write_short(treatment, "targeting")
        compare("ferritecore", "baseline gameplay stack")
        trace = treatment / "trace.log"
        dest = self.root / "forbidden.json"
        for value in ("", None, "absent", False):
            row = example("baseline", 1) | dict(sodium=value)
            trace.write_text("BA_PROFILE_RESULT " + json.dumps(row) + "\n", encoding="utf-8")
            self.invoke("check-profile.py", "baseline", trace, optimizer="sodium", failure="isolated optimizer")
        row = example("baseline", 1) | dict(sodium="fixture", ferritecore="fixture")
        trace.write_text("BA_PROFILE_RESULT " + json.dumps(row) + "\n", encoding="utf-8")
        self.invoke("check-profile.py", "baseline", trace, optimizer="sodium", failure="isolated optimizer")
        self.invoke("check-profile.py", "baseline", trace, dest, optimizer="sodium", failure="Extra optimizer")
        self.assertFalse(dest.exists())

    def test_worker_pair(self):
        baseline, two, four = [self.root / k for k in ("baseline", "two", "four")]
        for folder in (baseline, two, four):
            folder.mkdir()
        self.write_short(baseline)
        timing = dict(batches=99, parts=99, snapshotNanos=99000, submitNanos=198000,
                      dispatchNanos=297000, searchNanos=396000, applyNanos=495000)
        for size, folder in ((2, two), (4, four)):
            self.write_short(folder, "targeting", workers=size, worker_limit=str(size),
                             providerTiming=timing, sampleId=folder.name, tickP95Ms=12 + size)
        script = "compare-spectators.py"
        result = json.loads(self.invoke(script, "--worker-pair", baseline, two, four))
        self.assertEqual(result["meanMicrosPerBatch"]["four"],
                         dict(snapshot=1, submit=2, dispatch=3, search=4, apply=5))
        self.assertEqual(result["fourMinusTwo"]["tickP95Ms"], 2)
        self.assertEqual(result["twoMinusBaseline"]["fallbackPercentagePoints"], -60)
        self.invoke(script, "--worker-pair", baseline, four, two, failure="worker trial settings")
        self.invoke(script, "--worker-pair", two, baseline, four, failure="requires baseline")
        trace = two / "trace.log"
        self.invoke("check-profile.py", "targeting", trace, automatic=True, failure="Unexpected worker timing")
        row = result["two"]
        # Preserve the launch, front and completion markers so validation reaches
        # the malformed timing counters before checking the original receipt.
        lines = trace.read_text(encoding="utf-8").splitlines()
        result_index, = [i for i, line in enumerate(lines) if line.startswith("BA_PROFILE_RESULT ")]
        for counters in (None, {}, timing | dict(batches=98), timing | dict(parts=100),
                         timing | dict(dispatchNanos=False), timing | dict(applyNanos=-1)):
            lines[result_index] = "BA_PROFILE_RESULT " + json.dumps(row | dict(providerTiming=counters))
            trace.write_text("\n".join(lines) + "\n", encoding="utf-8")
            self.invoke(script, "--worker-pair", baseline, two, four, failure="worker trial settings")
        self.write_short(two, "targeting", workers=2, worker_limit="2", providerTiming=timing,
                         sampleId="four")
        self.invoke(script, "--worker-pair", baseline, two, four, failure="Reused worker sample")
        self.write_short(baseline, renderDistance=8)
        self.invoke(script, "--worker-pair", baseline, two, four, failure="different renderDistance")

    def test_ranked_pair(self):
        single, ranked = self.root / "single", self.root / "ranked"
        single.mkdir()
        ranked.mkdir()
        script = "compare-spectators.py"
        self.write_short(single, "targeting")

        def trial(**changes):
            values = dict(candidates=3, alternateApplied=2, sampleId="ranked-fixture",
                          tickP95Ms=14, onePercentLowFps=23)
            values.update(changes)
            self.write_short(ranked, "targeting", **values)

        def compare(**kwargs):
            return self.invoke(script, "--ranked-pair", single, ranked, **kwargs)

        battle = example("targeting", 1)["battle"]
        battle.update(orders=2000, providerTargets=1000, fallbackScans=1000)
        trial(battle=battle, invalidSeeker=2, invalidTarget=5, predicateVeto=1, invalidated=8,
              sampledHeapBytes=410000, processCpuSeconds=105)
        result = json.loads(compare())
        self.assertEqual(result["fallbackPercent"], {"single": 40, "ranked": 50})
        self.assertEqual(result["rankedMinusSingle"]["fallbackPercentagePoints"], 10)
        self.assertEqual(result["rankedMinusSingle"]["tickP95Ms"], 2)
        self.assertEqual(result["rankedMinusSingle"]["onePercentLowFps"], -3)
        self.assertEqual(result["rankedMinusSingle"]["sampledHeapBytes"], 10000)
        self.assertIsNone(result["rankedMinusSingle"]["processCpuSeconds"])
        self.assertEqual(result["rankedMinusSingle"]["orders"], 500)
        self.assertEqual(result["timedEmptyTicks"]["ranked"], dict(redeployment=0, casualties=0))
        self.assertEqual(result["liveChecks"]["ranked"],
                         dict(attemptedPairs=1008, targetLookups=1006, firstApplied=998,
                              alternateApplied=2, attemptsPerOrder=0.504))
        self.assertEqual(result["liveChecks"]["single"]["targetLookups"], 1002)
        self.assertTrue(result["alternateObserved"])
        trial(alternateApplied=0)
        self.assertFalse(json.loads(compare())["alternateObserved"])
        self.invoke(script, "--ranked-pair", ranked, single, failure="candidate count differs")
        trial(candidates=2)
        compare(failure="candidate count differs")
        trial(sampleId="fixture-targeting-1")
        compare(failure="Reused ranked sample")
        trial(workers=3)
        compare(failure="different workers")
        trial(frameLimit=60)
        compare(failure="different frameLimit")
        self.write_short(single, "targeting", grid=1)
        trial(grid=1)
        compare(failure="Unexpected ranked pair")
        self.write_short(single, "targeting")
        trial()
        receipt = ranked / "validation.log"
        receipt.write_text(receipt.read_text(encoding="utf-8").replace(
            "BA_SPECTATOR_VERIFIED ", "BA_SPECTATOR_VERIFIED stale-"), encoding="utf-8")
        compare(failure="validation or attempt differs")
        self.write_short(ranked, "both", candidates=3)
        compare(failure="targeting alone")
        self.invoke(script, single, ranked, failure="Supply four spectator")

    def test_transfer_during_warmup(self):
        folders = [self.root / v for v in VARIANTS]
        proof = dict(advance=200, due=220, restored=220, start=220, waitTicks=20, waitNanos=1_100_000_000, sector=2)
        changed = dict(startSector=2, endSector=2, startBattleTick=220, endBattleTick=1420)
        for folder in folders:
            folder.mkdir()
            self.write_short(folder, proof=warmup(**proof), **changed)
        script = "compare-spectators.py"
        result = json.loads(self.invoke(script, *folders))
        self.assertEqual(220, result["conditions"]["startBattleTick"])
        self.assertEqual(20, result["variants"]["baseline"]["warmup"]["waitTicks"])
        self.assertEqual(1200, result["variants"]["targeting"]["ticks"])
        original = (folders[0] / "trace.log").read_text(encoding="utf-8")
        log = self.root / "invalid-warmup.log"
        for edit in (dict(matchId=2), dict(previousSector=2), dict(waitTicks=True), dict(due=221),
                     dict(restored=0), dict(world=0), dict(live=1, world=1), dict(start=221),
                     dict(waitTicks=0), dict(waitNanos=0), dict(warmupTicks=220),
                     dict(advance=180, due=200, restored=200, previousSector=2)):
            log.write_text(original.replace(warmup(**proof), warmup(**(proof | edit))), encoding="utf-8")
            self.invoke("check-profile.py", "baseline", log, automatic=True, failure="warmup")
        for copy in ("", warmup(**proof)*2):
            log.write_text(original.replace(warmup(**proof), copy), encoding="utf-8")
            self.invoke("check-profile.py", "baseline", log, automatic=True, failure="warmup")
        self.write_short(folders[-1], proof=warmup(previousSector=2, sector=2, advance=180, due=200, restored=200),
                         startSector=2, endSector=2)
        self.invoke(script, *folders, failure="different startBattleTick")

    def test_short_comparison(self):
        folders = [self.root / v for v in VARIANTS]
        for folder in folders:
            folder.mkdir()
        write = self.write_short

        script = "compare-spectators.py"
        for folder in folders:
            write(folder)
        # A front advance on the final measured tick requires the full 20-tick follow-up.
        gap = {"matchId": 1, "from": 1, "to": 2, "advance": 1400, "due": 1420,
               "restored": 1420, "live": 16, "world": 16, "emptyTicks": 20, "polls": 0}
        write(folders[-1], tickP95Ms=10, tickP99Ms=19, onePercentLowFps=24, sampledHeapBytes=380000,
              endSector=2, redeployments=[gap],
              rosterObservedThroughTick=1420, postWindowTicks=20,
              rosterBoundary=dict(tick=1400, advance=1400, due=1420, live=0, world=0, restored=0))
        result = json.loads(self.invoke(script, *reversed(folders)))
        self.assertEqual(result["observedDeltaMs"]["both_minus_lithium"]["tickP95Ms"], -2)
        self.assertEqual(result["observedDeltaMs"]["both_minus_lithium"]["tickP99Ms"], -3)
        pair = result["observedPairs"]["both_minus_lithium"]
        self.assertEqual(pair["leftSample"], "fixture-both-1")
        self.assertEqual(pair["rightSample"], "fixture-lithium-1")
        self.assertEqual(pair["delta"]["fallbackPercentagePoints"], -60)
        self.assertEqual(pair["delta"]["endSector"], 1)
        self.assertEqual(pair["delta"]["onePercentLowFps"], -2)
        self.assertEqual(pair["delta"]["sampledHeapBytes"], -20000)
        self.assertIsNone(pair["delta"]["processCpuSeconds"])
        self.assertEqual(result["timedEmptyTicks"]["both"], dict(redeployment=1, casualties=0))
        self.assertEqual(result["variants"]["targeting"]["battle"]["providerTargets"], 900)
        self.assertEqual(result["variants"]["both"]["postWindowTicks"], 20)
        self.assertEqual(result["variants"]["both"]["ticks"], 1200)
        self.invoke(script, *folders[:-1], folders[0], failure="Duplicate spectator")
        for key, value in (("workers", 3), ("frameLimit", 60), ("lithium", "changed")):
            write(folders[-1], **{key: value})
            self.invoke(script, *folders, failure="different " + key)
        write(folders[-1], heapLimit=4116709376)
        self.invoke(script, *folders, failure="3840 MiB")
        write(folders[-1])
        trace = folders[-1] / "trace.log"
        trace.write_text(trace.read_text(encoding="utf-8").replace('"startBattleTick": 200', '"startBattleTick": 201')
                         .replace('"endBattleTick": 1400', '"endBattleTick": 1401'), encoding="utf-8")
        self.invoke(script, *folders, failure="after warmup")
        write(folders[-1])
        validation = folders[-1] / "validation.log"
        validation.write_text(validation.read_text(encoding="utf-8").replace(
            "BA_SPECTATOR_VERIFIED ", "BA_SPECTATOR_VERIFIED wrong-"), encoding="utf-8")
        self.invoke(script, *folders, failure="validation or attempt differs")
        with (folders[-1] / "trace.log").open("a", encoding="utf-8") as log:
            log.write("BA_SPECTATOR_FAILED\n")
        self.invoke(script, *folders, failure="Incomplete spectator launch")

    def test_full_clock(self):
        row = example("baseline", 1)
        for edit, reason in (
                (dict(rosterTrace="missing_counters"), "verified roster"),
                (dict(peakSoldiers=17), "verified roster"),
                (dict(battle=row["battle"] | dict(spectatorSeconds=299)), "battle clock"),
                (dict(processCpuSeconds=-1), "process CPU duration"),
                (dict(sampledHeapBytes=0), "sampled heap"),
                (dict(tickP99Ms=11), "timings"),
                (dict(tickP99Ms=22.05), "timings"),
                (dict(longestTickMs=21.9), "timings"),
                (dict(ticksOver50Ms=True, longestTickMs=51), "long intervals"),
                (dict(framesOver50Ms=2.5), "long intervals"),
                (dict(longestFrameIntervalMs=float("inf")), "long intervals"),
                (dict(framesOver50Ms=121), "timings"),
                (dict(ticksOver50Ms=301, longestTickMs=51, tickP95Ms=50, tickP99Ms=51), "timings"),
                (dict(ticksOver50Ms=300, longestTickMs=51, tickP95Ms=51, tickP99Ms=51), "timings"),
                (dict(onePercentLowFps=30), "timings"),
                (dict(onePercentLowFps=12), "timings"),
                (dict(onePercentLowFps=float("nan")), "timings"),
                (dict(frameIntervalP50Ms=40), "timings")):
            with self.subTest(reason=reason):
                self.record(row | edit, failure=reason)
        # 300 of 6000 stalls leave p95 at the deadline. One more pushes it
        # into the next bin, even if the slowest tick is just one ns over.
        for stalls, p95 in ((300, 50), (301, 50.1)):
            self.record(row | dict(sampleId=f"threshold-{stalls}", ticksOver50Ms=stalls,
                                   longestTickMs=50.000001, tickP95Ms=p95, tickP99Ms=50.1))
        self.record(row | dict(sampleId="overflow", ticksOver50Ms=1, longestTickMs=10008))
        # An unaligned start still crosses 300 role-count boundaries in 5,999 ticks.
        self.record(row | dict(startBattleTick=207, endBattleTick=6206, ticks=5999))
        for role in ("nato", "edc"):
            field = role + "PlayerSeconds"
            soldier = row | dict(gameMode="survival", sampleId=role)
            battle = row["battle"] | dict(spectatorSeconds=0)
            self.record(soldier | dict(battle=battle | {field: 301}), role=role, failure="battle clock")
            # A dead player can miss role observations while awaiting respawn.
            self.record(soldier | dict(battle=battle | {field: 295}), role=role)

    def test_paired_evidence(self):
        def paired_row(variant, repeat):
            row = example(variant, repeat)
            if variant == "baseline":
                row.update(processCpuSeconds=102.75)
            if variant == "targeting" and repeat == 1:
                row.update(tickP99Ms=17, frameIntervalP99Ms=35, onePercentLowFps=25,
                           sampledHeapBytes=380000, processCpuSeconds=105)
                row["battle"].update(orders=1600, fallbackScans=700)
            return self.record(row, repeat)

        files = [paired_row(v, r) for v in VARIANTS for r in range(1, 4)]
        report = json.loads(self.invoke("compare-profiles.py", *reversed(files)))
        comparison = "targeting_minus_baseline"
        self.assertEqual(report["pairedDeltaMs"][comparison]["tickP99Ms"], [-5, 0, 0])
        self.assertEqual(report["pairedDeltaMs"][comparison]["frameIntervalP99Ms"], [-1, 0, 0])
        self.assertEqual(report["variants"]["both"]["timedEmptyTicks"],
                         [dict(redeployment=0, casualties=0)] * 3)
        pairs = report["pairedTrials"][comparison]
        self.assertEqual([row["repeat"] for row in pairs], ["1", "2", "3"])
        self.assertEqual(pairs[0]["leftSample"], "fixture-targeting-1")
        self.assertEqual(pairs[0]["rightSample"], "fixture-baseline-1")
        self.assertEqual(pairs[0]["delta"], dict(onePercentLowFps=-1, processCpuSeconds=2.25,
                         sampledHeapBytes=-20000, startBattleTick=0, ticks=0, endSector=0, orders=100,
                         fallbackPercentagePoints=-56.25))
        self.assertIsNone(pairs[1]["delta"]["processCpuSeconds"])
        self.assertEqual(report["variants"]["both"]["runs"][0]["longestQueuedTicks"], 2)
        self.assertEqual(report["variants"]["both"]["runs"][0]["predicateVeto"], 1)
        self.invoke("compare-profiles.py", *files[:-1], files[0], failure="sample was reused")
        changed = json.loads(files[-1].read_text(encoding="utf-8"))
        for key, value in (("seed", "100"), ("frameLimit", 30), ("vsync", True),
                           ("entityDistance", 0.5), ("graphics", "FAST"), ("renderDistance", 8),
                           ("simulationDistance", 7)):
            with self.subTest(setting=key):
                files[-1].write_text(json.dumps(changed | {key: value}), encoding="utf-8")
                self.invoke("compare-profiles.py", *files, failure="different " + key)

        # The comparator reads artifacts independently of the original launch.
        for edit, reason in (
                (dict(peakQueued=17), "queue samples"),
                (dict(completed=98), "Unaccounted targeting batches"),
                (dict(submittedTasks=100), "task counts"),
                (dict(battle=changed["battle"] | dict(fallbackScans=599)), "Inconsistent"),
                (dict(battle=changed["battle"] | dict(spectatorSeconds=1)), "battle clock"),
                (dict(battle=changed["battle"] | dict(watcherSeconds=1)), "Observed role"),
                (dict(startSector=2, endSector=2), "different startSector"),
                (dict(approachMinutes=[]), "Ineligible sample"),
                (dict(peakSoldiers=17), "verified roster"),
                (dict(sampledHeapBytes=1000001), "sampled heap"),
                (dict(processCpuSeconds=float("inf")), "process CPU duration"),
                (dict(tickP95Ms=float("nan")), "timings"),
                (dict(ticksOver50Ms=301, longestTickMs=90), "timings"),
                (dict(onePercentLowFps=100), "timings"),
                (dict(fixture=changed["fixture"] | dict(ROLE="nato")), "Declared role"),
                (dict(tacz="absent"), "gameplay")):
            with self.subTest(reason=reason):
                files[-1].write_text(json.dumps(changed | edit), encoding="utf-8")
                self.invoke("compare-profiles.py", *files, failure=reason)


if __name__ == "__main__":
    unittest.main()
