"""Hosted-only fixtures for the proposed gate. No server, network, or build required."""
import re
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import verify
from bot_reload import reconcile
from client_failure import soak_errors, summarize
from replay import describe, matched

verify.hosted()

class SquadRouteEvidence(unittest.TestCase):
    def test_route_pair(self):
        oracle = "PASS shared route fields, directed oracle, movement, replacement and targeting"
        live = "BA_SQUAD_ROUTE PASS actors=2 steps=2 replay=false"
        end = "BA_VALIDATION passed workers=2"
        rows = [oracle, "[Server thread/INFO] " + live, end]
        self.assertEqual(verify.squad_routes("\n".join(rows))["steps"], 2)
        for bad in (rows[1:], [oracle, end], [oracle, end, live], [oracle, live, live, end],
                    [oracle, live.replace("false", "true"), end], [oracle, live.replace("steps=2", "steps=1"), end],
                    [oracle, "BA_SQUAD_ROUTE fallback=true workers=1", end],
                    [oracle, "BA_SQUAD_ROUTE fallback=true workers=0", live, end]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                verify.squad_routes("\n".join(bad))


COMBINED = (
    "BA_GAME_TEST PASS botsPerSide=8 compat=true parallel=true NATO wins | All sectors taken | "
    "Sector 2/2 | hits=119 deaths=14 TaCZ=true rifleShots=37 arrows=0 soldierFallbacks=0 "
    "activeragdoll=true providerWorkers=2 API submits=128 applied=666 NATO/EDC slots=8/8 orders=700 "
    "fallbackScans=40 localTargets=32 providerTargets=660 natoPlayerSeconds=0 "
    "edcPlayerSeconds=0 spectatorSeconds=0 watcherSeconds=0"
)
LIVE = """PASS targeting geometry, lifecycle
PASS optional timing for delivered batches and worker tasks
PASS targeting tick wrap, recursive drain, callback failure and batch replacement
PASS indexed ranking, pressure
PASS grid pruning against sorted oracle, 12 layouts and 1/2/3 candidates
PASS redeployment timing, identity, continuity and world recovery
PASS frozen timing boundary and first roster fault
PASS casualty-only slot and world recovery
BA_SOUND_BUDGET PASS
BA_LOCAL_ORACLE maxRoster=2048 mismatches=0 fullDistances=24491072 fullPredicates=380361 local={distances=12245536, rosterEntries=24491072, searches=17836, blockedNearest=6077, resizes=8, selected=17835, predicates=75683}
BA_SCALE=full live_roster=160 rounds_per_mode=20 workers=2
[Server thread/INFO] BA_LOCAL_SIGHT open=true blocked=true restored=true {selected=2, searches=3, distances=3, predicates=3, rosterEntries=6, resizes=1, bindings=1, boundPasses=1, boundSearches=3, blockedNearest=1}
BA_VISIBILITY PASS positiveLive=true negativeCached=true directed=true moved=true invalidated=true expired=true
BA_VALIDATION passed {workers=2, candidates=1, grid=0, adaptive=0, completed=4, applied=2, invalidated=6, invalidSeeker=1, invalidTarget=1, outsideRange=2, predicateVeto=2, alternateApplied=0, pending=0, expired=0, failed=0}
BA_SYNC rounds=20
live sync_ticks=20 async_ticks=21 sync_p95_us=12 async_p95_us=14 mismatches=0 stats={workers=2, candidates=1, grid=0, adaptive=0, invalidated=6, completed=24, pending=0, applied=3202, expired=0, failed=0, invalidSeeker=1, invalidTarget=1, outsideRange=2, predicateVeto=2, alternateApplied=0}
"""
ACTIVE = ("BA_TARGETING PASS mode=active roster=160 rounds=20 applied=3202 mismatches=0 "
          "candidates=1 vetoes=0 grid=0 adaptive=0")


NEUTRAL = "".join(
    f"[server] BA_NEUTRAL tick={tick} age={tick-9} lookup=same uuidSame=true removed=null "
    "alive=true health=10.0->10.0 chunkSame=true loaded=true animals=true side=null\n"
    for tick in (9, 169, 279, 322, 362, 402, 429, 445, 660)
)


class EvidenceTests(unittest.TestCase):
    def test_provider_excludes_hosted_observer_and_sound_fixture(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp, "build/libs")
            directory.mkdir(parents=True)
            archive = directory / verify.PROVIDER
            with ZipFile(archive, "w") as jar:
                for cls in ("TargetingApi", "TargetingEngine", "TargetingEngine$Validation",
                            "PerformancePolicy", "TargetSearch", "TacticalPlan", "SquadRoutes", "VisibilityMemo"):
                    jar.writestr(f"dev/brokenaccord/performance/{cls}.class", b"fixture")
                jar.writestr("META-INF/neoforge.mods.toml",
                             '[[mods]]\nmodId="brokenaccord_performance"\n'
                             '[[dependencies.brokenaccord_performance]]\nmodId="minecraft"\ntype="required"\n'
                             '[[dependencies.brokenaccord_performance]]\nmodId="neoforge"\ntype="required"\n')
            self.assertIn(verify.PROVIDER, verify.inspect_jar(tmp))
            clean = archive.read_bytes()
            for cls in ("capacity/CapacitySearch", "performance/BattleSoundChecks"):
                archive.write_bytes(clean)
                with ZipFile(archive, "a") as jar:
                    jar.writestr(f"dev/brokenaccord/{cls}.class", b"fixture")
                with self.subTest(cls=cls), self.assertRaisesRegex(
                        ValueError, f"Unexpected packaged file dev/brokenaccord/{cls}"):
                    verify.inspect_jar(tmp)

    def test_replay_evidence_join(self):
        subject = "12345678-1234-1234-1234-123456789abc"
        hit = "BA_CLIENT VISUAL_RANGE id=16 tick=70 horizontalCm=1350 distanceCm=1760\n"
        trace = (f"BA_CLIENT RAGDOLL subject={subject} id=16 side=EDC match=5 deathTick=70 x=400 readEndUs=67500\n"
                 f"BA_CLIENT RAGDOLL frame=2 subject={subject} dtUs=67500 tick=71\n"
                 f"BA_CLIENT RAGDOLL frame=7 subject={subject} dtUs=1165000 tick=93\n"
                 "BA_CLIENT RAGDOLL CAPTURE frames=8 review=pending\n"
                 "BA_CLIENT VISUAL_DEFAULTS state=read enabled=true physics=unknown radius=15.0 pillagerToken=true\n"
                 + hit.replace("id=16", "id=160") + hit.replace("tick=70", "tick=700"))
        self.assertEqual(describe(trace)["range"], "unknown")
        self.assertEqual(describe(trace + hit * 2)["range"], "unknown")
        self.assertEqual(describe(trace + hit + hit.replace("1350", "invalid"))["range"], "unknown")
        self.assertEqual(describe(trace * 2), {"capture": "ambiguous"})
        row = describe(trace + hit)
        self.assertEqual((row["horizontalCm"], row["distanceCm"]), (1350, 1760))
        self.assertEqual((row["firstPostUs"], row["lastPostUs"]), (67500, 1165000))
        self.assertEqual(row["readEndUs"], row["firstPostUs"])
        self.assertTrue(matched(row))
        self.assertFalse(matched(dict(row, readEndUs=67499)))
        self.assertFalse(matched(dict(row, readEndUs=350000, firstPostUs=350000)))
        self.assertFalse(matched(describe("")))
        self.assertEqual(row["configHints"]["radius"], "15.0")
        self.assertEqual(describe(trace.replace("15.0", "private"))["configHints"], "unknown")

    def test_missed_transition_summary(self):
        trace = ("BA_CLIENT RAGDOLL sampling confirmedPolled=17 eligible=1 rejected={PRE_OVERLAP=16} "
                 "selected=private deathTick=1058 postFrames=0\nBA_CLIENT FAIL RAGDOLL Missed death transition")
        self.assertEqual(describe(trace), {"capture": "missed-transition", "confirmedPolled": 17,
                                         "eligible": 1, "PRE_OVERLAP": 16, "postFrames": 0})
        self.assertEqual(describe(""), {"capture": "incomplete"})
        self.assertEqual(describe("BA_CLIENT OTHER eligible=1"), {"capture": "incomplete"})
        transition = ("\nBA_CLIENT RAGDOLL transition id=31 selectedUs=184000 attempts=2 liveWaits=1 "
                      "spacingWaits=0 firstNonLiveUs=369000 readStartUs=-1 readEndUs=private\n"
                      "BA_CLIENT VISUAL_RANGE id=31 tick=1058 horizontalCm=800 distanceCm=930\n")
        row = describe(trace + transition)
        self.assertEqual((row["distanceCm"], row["liveWaits"], row["firstNonLiveUs"]), (930, 1, 369000))
        self.assertEqual(row["readStartUs"], -1)
        self.assertNotIn("readEndUs", row)
        self.assertNotIn("id", describe(trace + transition * 2))
        late = trace.replace("Missed death transition", "First readback missed death transition")
        self.assertEqual(describe(late)["capture"], "late-readback")

    def test_round_ended_during_replay(self):
        trace = ("BA_CLIENT RAGDOLL failure expectedMatch=5 expectedSector=1 lastVerifiedTick=1032 "
                 "observed=Observation[tick=1033, match=-1, sector=-1, battleTick=-1, lastRound=5, winner=EDC]\n"
                 "BA_CLIENT RAGDOLL sampling confirmedPolled=16 eligible=1 rejected={PRE_OVERLAP=15} "
                 "deathTick=1029 postFrames=1\n"
                 "BA_CLIENT RAGDOLL transition id=2321 liveWaits=1 spacingWaits=0 readEndUs=127444\n"
                 "BA_CLIENT FAIL RAGDOLL Replay ended before capture completed")
        row = describe(trace)
        self.assertEqual((row["capture"], row["ticksToResult"], row["postFrames"]), ("round-ended", 4, 1))
        self.assertFalse(matched(row))
        self.assertNotIn("ticksToResult", describe(trace.replace("lastRound=5", "lastRound=4")))
        self.assertNotIn("ticksToResult", describe(trace.replace("1029", "1034")))

    def test_front_changed_during_replay(self):
        failure = ("BA_CLIENT RAGDOLL failure expectedMatch=5 expectedSector=1 lastVerifiedTick=1475 "
                   "observed=Observation[tick=1476, match=5, sector=2, battleTick=220, lastRound=-1, "
                   "winner=NONE, spectator=true, confirmed=16]\n")
        trace = (failure + "BA_CLIENT RAGDOLL sampling confirmedPolled=16 eligible=1 "
                 "rejected={PRE_OVERLAP=15} deathTick=1462 postFrames=5\n"
                 "BA_CLIENT RAGDOLL transition id=2712 readEndUs=60476\n"
                 "BA_CLIENT FAIL RAGDOLL First front changed or unavailable")
        row = describe(trace)
        self.assertEqual((row["capture"], row["ticksToObservedChange"], row["observedBattleTick"],
                          row["lastVerifiedTick"], row["postFrames"]), ("front-changed", 14, 220, 1475, 5))
        self.assertFalse(matched(row))
        for invalid in (failure + trace, trace.replace("match=5", "match=6"),
                        trace.replace("sector=2", "sector=-1"), trace.replace("1475", "1476"),
                        trace.replace("1462", "1476"), trace.replace("postFrames=5", "postFrames=6"),
                        trace.replace("spectator=true", "spectator=false"),
                        trace.replace("First front changed", "Other failure")):
            summary = describe(invalid)
            self.assertEqual(summary["capture"], "incomplete")
            self.assertNotIn("ticksToObservedChange", summary)
            self.assertFalse(matched(summary))

    def test_replay_front_change_without_selected_subject(self):
        failure = ("BA_CLIENT RAGDOLL failure expectedMatch=5 expectedSector=1 lastVerifiedTick=1202 "
                   "observed=Observation[tick=1203, match=5, sector=2, battleTick=240, lastRound=-1, "
                   "winner=NONE, spectator=true, confirmed=17, expired=0, pending=0]\n")
        trace = (failure + "BA_CLIENT RAGDOLL sampling confirmedPolled=17 eligible=0 "
                 "rejected={STALE_PAIR=3, PRE_OVERLAP=14} selected=none deathTick=-1 postFrames=0\n"
                 "BA_CLIENT FAIL RAGDOLL First front changed or unavailable")
        row = describe(trace)
        self.assertEqual((row["capture"], row["lastVerifiedTick"], row["observedBattleTick"],
                          row["STALE_PAIR"], row["PRE_OVERLAP"]),
                         ("front-changed-before-selection", 1202, 240, 3, 14))
        self.assertFalse(matched(row))
        for key in ("id", "deathTick", "ticksToObservedChange"):
            self.assertNotIn(key, row)
        for invalid in (failure + trace, trace.replace("match=5", "match=4"),
                        trace.replace("1202", "1203"), trace.replace("eligible=0", "eligible=1"),
                        trace.replace("postFrames=0", "postFrames=1"), trace.replace("none", "other"),
                        trace.replace("deathTick=-1", "deathTick=1200"),
                        "BA_CLIENT RAGDOLL transition id=7 \n" + trace):
            self.assertEqual(describe(invalid)["capture"], "incomplete")
            self.assertFalse(matched(describe(invalid)))

    def test_overlap_pairs(self):
        first = ("BA_CLIENT REPLAY_OVERLAP id=8 deathTick=33 pre=0 tick=30 dtUs=-96000 status=PRE_OVERLAP "
                 "neighbor=7 dx=0 dy=0 neighborState=live\n")
        second = ("BA_CLIENT REPLAY_OVERLAP id=8 deathTick=33 pre=1 tick=32 dtUs=-23000 status=PRE_OVERLAP "
                  "neighbor=7 dx=-21 dy=37 neighborState=dead\n")
        hit = "BA_CLIENT VISUAL_RANGE id=8 tick=33 horizontalCm=1200 distanceCm=1650\n"
        self.assertEqual(describe(first + second + hit)["overlaps"], dict(
            pairs=1, bothFrames=1, sameNeighbor=1, liveFrames=1, deadFrames=1, ranged=1))
        self.assertEqual(describe(first)["overlaps"], "incomplete")
        self.assertEqual(describe(first * 2)["overlaps"], "ambiguous")
        self.assertEqual(describe(first + second.replace("-21", "-22"))["overlaps"], "inconsistent")
        clear = second.split("status=")[0] + "status=VISIBLE neighbor=-1 dx=0 dy=0 neighborState=none\n"
        self.assertEqual(describe(first + clear)["overlaps"]["bothFrames"], 0)

    def test_launch_summary(self):
        lines = ["> Task :runClient", "[Render thread/ERROR] unprinted message",
                 "java.nio.file.FileSystemNotFoundException: unprinted message",
                 "    at loader@1/module.example.Reader.open(Reader.java:42) ~[hidden.jar]",
                 "Caused by: example.LoadError: unprinted detail", "BA_CLIENT FAIL unprinted"]
        self.assertEqual(summarize(lines), [
            "BA_LAUNCH_SUMMARY task=runClient markers=1 errors=1",
            "BA_LAUNCH_TRACE java.nio.file.FileSystemNotFoundException module.example.Reader.open:42",
            "BA_LAUNCH_TRACE example.LoadError"])
        self.assertEqual(len(summarize(lines * 10)), 7)

    def test_smoke_compiler_diagnostics(self):
        base = "/private/project/main/src/clientSmoke/java/org/brokenaccord/smoke/"
        error = base + "HostedPacingCamp.java:115: error: cannot find symbol"
        lines = ["> Task :compileJava", "> Task :compileClientSmoke FAILED", error, "  " + error,
                 "  symbol: method privateArgument()", "/private/Other.java:1: error: private",
                 base + "Boot.java:15: warning: private", "> Task :runClientOther"]
        self.assertEqual(summarize(lines), [
            "BA_LAUNCH_SUMMARY task=compileClientSmoke markers=0 errors=1",
            "BA_LAUNCH_COMPILE source=HostedPacingCamp.java:115 kind=missing_symbol"])
        rows = summarize(lines + [base + f"Sample.java:{i}: error: private" for i in range(1, 20)])
        self.assertEqual(len(rows), 7)
        self.assertNotIn("private", " ".join(rows))

    def test_soak_error_scope(self):
        lines = ["[Render thread/WARN] Narrator$InitializeException", "java.lang.UnsatisfiedLinkError",
                 "[Render thread/ERROR] private message", "[Render thread/INFO] BA_SOAK_START match=1",
                 "[Server thread/ERROR] private path", "    at org.brokenaccord.Example.run(Example.java:4)",
                 "[Server thread/INFO] BA_SOAK_COMPLETE rounds=17", "[Render thread/FATAL] OpenAL"]
        self.assertEqual(soak_errors(lines), ["BA_SOAK_ERROR phase=startup hints=other",
                                              "BA_SOAK_ERROR phase=battle hints=main",
                                              "BA_SOAK_ERROR phase=shutdown hints=audio"])
        self.assertEqual(soak_errors(["[Render thread/ERROR] Narrator", "java.lang.UnsatisfiedLinkError"]),
                         ["BA_SOAK_ERROR phase=startup hints=linkage,narrator"])
        self.assertEqual(len(soak_errors(lines * 10)), 12)

    def test_packaged_errors_across_reopen(self):
        lines = [
            "BA_SOAK_START match=1 role=NATO", "BA_SOAK_PHASE ACTIVE",
            "[Server thread/ERROR] failed to send packet private",
            "java.nio.channels.ClosedChannelException: private",
            "    at io.netty.channel.local.LocalChannel.doWrite(LocalChannel.java:1)",
            "BA_SOAK_RESULT match=1", "BA_SOAK_LIVE audit=clean held=16",
            "[Render thread/ERROR] disconnect private", "BA_SOAK_PHASE QUIT",
            "java.nio.channels.ClosedChannelException", "BA_SOAK_PHASE REOPEN",
            "[Worker private/ERROR] failed to save private", "    at java.nio.channels.FileChannel.write",
            "[Server thread/WARN] io.netty.channel", "BA_SOAK_START match=2 role=EDC",
            "BA_SOAK_PHASE RESULT", "[Netty Local Client IO #1/ERROR] private",
            "[Render thread/INFO] java.nio.channels.ClosedChannelException",
            "BA_SOAK_PREFLIGHT rounds=2", "[Server thread/FATAL] stopping server"]
        self.assertEqual(soak_errors(lines), [
            "BA_SOAK_ERROR phase=active hints=closed-channel,packet,transport lastMatch=1 thread=server",
            "BA_SOAK_ERROR phase=clean hints=disconnect lastMatch=1 thread=render",
            "BA_SOAK_ERROR phase=reopen hints=file-channel,storage lastMatch=1 thread=worker",
            "BA_SOAK_ERROR phase=result hints=other lastMatch=2 thread=netty",
            "BA_SOAK_ERROR phase=preflight hints=server-stop lastMatch=2 thread=server"])

    def test_interleaved_packaged_shutdown(self):
        trace = ["BA_SOAK_START match=1 role=NATO", "BA_SOAK_PHASE PAUSE", "BA_SOAK_PHASE RETURN_CLICK",
                 "BA_SOAK_PHASE SERVER_STOPPING", "[Server thread/ERROR] private",
                 "java.nio.channels.ClosedChannelException", "BA_SOAK_PHASE QUIT",
                 "BA_SOAK_PHASE SERVER_STOPPED", "[Render thread/ERROR] private",
                 "BA_SOAK_PHASE SAVE_CLOSED", "[Server thread/ERROR] private",
                 "BA_SOAK_PHASE OPEN_SAVE", "[Worker-1/ERROR] private",
                 "BA_SOAK_PHASE LOADING", "BA_SOAK_PHASE READY", "BA_SOAK_START match=2 role=EDC",
                 "BA_SOAK_PHASE DONE", "BA_SOAK_PHASE PRIVATE_VALUE", "[private/ERROR] private"]
        self.assertEqual(soak_errors(trace), [
            "BA_SOAK_ERROR phase=return_click hints=closed-channel lastMatch=1 thread=server lastServerPhase=server_stopping",
            "BA_SOAK_ERROR phase=quit hints=other lastMatch=1 thread=render lastServerPhase=server_stopped",
            "BA_SOAK_ERROR phase=save_closed hints=other lastMatch=1 thread=server lastServerPhase=server_stopped",
            "BA_SOAK_ERROR phase=open_save hints=other lastMatch=1 thread=worker",
            "BA_SOAK_ERROR phase=done hints=other lastMatch=2 thread=other"])

    def test_gunplay_api(self):
        with tempfile.TemporaryDirectory() as tmp, patch("verify.subprocess.run") as javap:
            path = Path(tmp) / "tacz.jar"
            with ZipFile(path, "w") as jar:
                jar.writestr("assets/tacz/lang/en_us.json", '{"key.tacz.shoot.desc":"Shoot"}')
            javap.return_value.stdout = (
                "  public int getCurrentAmmoCount(net.minecraft.world.item.ItemStack);\n"
                "  public boolean hasBulletInBarrel();\n"
                "  public int getGunId(net.minecraft.world.item.ItemStack, int);\n")
            with patch("builtins.print"):
                result = verify.gunplay_api(path)
            self.assertEqual(result, {"directItemStackMethods": ["getCurrentAmmoCount"],
                                      "shootTranslation": True})

    def test_reload_signatures(self):
        output = """public abstract void reload();
        public default com.tacz.guns.api.entity.ReloadState getSynReloadState();
        public boolean getSynIsBolting();
        public void reload(int);
        public static void getSynShootCoolDown();
        public void unrelated();"""
        self.assertEqual(verify.reload_signatures(output), {
            "reload": "void", "getSynReloadState": "com.tacz.guns.api.entity.ReloadState",
            "getSynIsBolting": "boolean"})
        self.assertEqual(verify.reload_signatures("public void reload(int);"), {})

    def test_shot_api(self):
        with tempfile.TemporaryDirectory() as tmp, patch("verify.subprocess.run") as javap:
            path = Path(tmp) / "tacz.jar"
            with ZipFile(path, "w") as jar:
                jar.writestr("assets/tacz/lang/en_us.json", '{"key.tacz.reload.desc":"Reload"}')
                jar.writestr("com/tacz/guns/api/item/IAmmo.class", b"fixture")
                jar.writestr("com/tacz/guns/entity/EntityKineticBullet.class", b"fixture")
            javap.return_value.stdout = (
                "  public Object getAmmoId(net.minecraft.world.item.ItemStack);\n"
                "  public Object getIAmmoOrNull(net.minecraft.world.item.ItemStack, int);\n"
                "  public Object getGunId(int);\n")
            with patch("builtins.print"):
                result = verify.shot_api(path)
            self.assertEqual(result, {"reloadTranslation": True, "api.item.IAmmo": ["getAmmoId"],
                                      "api.entity.IGunOperator": None, "entity.EntityKineticBullet": []})
            self.assertEqual(javap.call_count, 2)

    def test_bot_reload_summaries(self):
        guns = ("tacz:m4a1", "tacz:ak47")
        cycles = [f"BA_BOT_CYCLE gun={gun} cycle={n} rounds={amount} ticks=12 shots={shots}"
                  for n, amount, shots in ((1, 2, 1), (2, 30, 32), (3, 3, 62)) for gun in guns]
        traces = [f"BA_BOT_TRACE gun={gun} ticks=100 shots=65 native=3 conserved=true" for gun in guns]
        steps = "\n".join([*cycles, "BA_BOT_RELOAD PASS guns=2 shots=130 requests=6 completed=6 resupplies=0 quiet=20",
                            *traces, "BA_BOT_CHECK PASS synthetic=true rifles=2 cycles=6"])
        # The launcher's independent inventory validator owns per-tick values.
        observations = ""
        for tick in range(100):
            completed, offset = divmod(tick, 25)
            pending = completed < 3 and offset >= 13
            phase = "RELOADING" if pending else "READY"
            for gun in guns:
                observations += (f"BA_BOT_ROW {gun} {tick} 0 0 0 false {phase} 0 "
                                 f"{completed + int(pending)} {completed}\n")
        self.assertEqual(reconcile(steps, observations), 100)
        for old, new in ((cycles[0], cycles[1]), (traces[1], traces[0]), ("rounds=30", "rounds=3"),
                         ("ticks=100", "ticks=99"), ("ticks=12", "ticks=11"), ("PASS", "FAIL")):
            with self.subTest(field=old), self.assertRaises(ValueError):
                reconcile(steps.replace(old, new), observations)
        with self.assertRaises(ValueError):
            reconcile(steps, observations.split("\n", 1)[1])

    def test_smoke_outputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            build = Path(tmp)
            package = Path("org/brokenaccord/smoke")
            isolated = build / "clientSmoke/classes" / package
            isolated.mkdir(parents=True)
            expected = ("HostedClientSmoke", "HostedMidRoundQuit", "smoke/HostedDeployment", "HostedAdvance",
                        "HostedLaneMotion", "HostedBootTrace", "FrameReview", "GaitReview",
                        "accessibility/HostedMenuChecks", "editor/HostedEditorChecks",
                        "player/HostedPlayerChecks", "gunplay/HostedGunplayChecks", "gunplay/TaczReader",
                        "gunplay/WeaponInput", "ragdoll/HostedRagdollChecks", "ragdoll/RagdollReview",
                        "gunplay/MovementRifle", "gunplay/PacingTrigger", "HostedPacingCamp",
                        "projectile/HostedProjectileChecks", "reload/HostedReloadChecks", "reload/ReloadInput",
                        "reload/ReloadReader", "isolated/IsolatedReview",
                        "late/HostedLateObservation", "late/LateReview",
                        "control/HostedRagdollControl", "control/ControlReview",
                        "control/HostedRagdollStatus", "control/HostedRagdollStatus$Sink",
                        "control/HostedCombatObservation", "control/CombatReview",
                        "HostedShotScene", "HostedIsolatedScene", "HostedControlScene", "HostedCombatScene",
                        "HostedPlayerCrossing", "HostedDeployment", "HostedCapacity", "HostedGait", "HostedDeadline",
                        "HostedPlayerMovement", "MovementControls", "MovementObserver",
                        "HostedPlayerPacing", "PacingTrace", "HostedMatchPause",
                        "HostedCapacityPhases",
                        "HostedGaitPlayer", "HostedDetail", "DetailDraw", "DetailTiming",
                        "HostedEnemyLabels", "LabelScene", "LabelEvidence",
                        "HostedSquadDeployment")
            for name in expected:
                folder = isolated.parent if name in ("HostedShotScene", "HostedIsolatedScene",
                                                     "HostedControlScene", "HostedCombatScene",
                                                     "HostedPlayerCrossing", "HostedDeployment",
                                                     "HostedPlayerMovement", "MovementControls", "MovementObserver",
                                                     "HostedPlayerPacing", "PacingTrace", "HostedMatchPause",
                                                     "HostedCapacityPhases",
                                                     "HostedGaitPlayer", "HostedDetail", "DetailDraw", "DetailTiming",
                                                     "HostedEnemyLabels", "LabelScene", "LabelEvidence",
                                                     "HostedCapacity", "HostedGait", "HostedDeadline", "HostedSquadDeployment",
                                                     "smoke/HostedDeployment") else isolated
                path = folder / f"{name}.class"
                path.parent.mkdir(exist_ok=True)
                # Nested class names contain a literal dollar sign in the Java binary name.
                missing = re.escape(f"Missing compileClientSmoke output for {name}")
                with self.assertRaisesRegex(ValueError, missing):
                    verify.smoke_outputs(build)
                path.touch()
                with self.assertRaisesRegex(ValueError, missing):
                    verify.smoke_outputs(build)
                path.write_bytes(b"fixture")
            self.assertEqual(set(verify.smoke_outputs(build)), set(expected))
            for source_set in ("main", "test"):
                leaked = build / "classes/java" / source_set / package
                leaked.mkdir(parents=True)
                with self.assertRaisesRegex(ValueError, f"ordinary {source_set}"):
                    verify.smoke_outputs(build)
                leaked.rmdir()
                for scene in ("HostedShotScene", "HostedIsolatedScene", "HostedControlScene",
                              "HostedCombatScene", "HostedPlayerCrossing", "HostedBotReload",
                              "HostedPlayerMovement", "MovementControls", "MovementObserver",
                              "HostedPlayerPacing", "PacingTrace", "HostedMatchPause",
                              "HostedCapacityPhases",
                              "HostedGaitPlayer", "HostedDetail", "DetailDraw", "DetailTiming",
                              "HostedEnemyLabels", "LabelScene", "LabelEvidence",
                              "HostedDeployment", "HostedCapacity", "HostedGait", "HostedDeadline",
                              "SectorDeadlineGameTest", "HostedSquadDeployment",
                              "HostedSquadTrial", "HostedLaneTrial", "HostedLanePair"):
                    nested = leaked.parent / f"{scene}$Placement.class"
                    nested.touch()
                    with self.assertRaisesRegex(ValueError, f"ordinary {source_set}"):
                        verify.smoke_outputs(build)
                    nested.unlink()

    def test_neutral_checkpoints(self):
        self.assertEqual(verify.neutral_checkpoints(NEUTRAL), [9, 169, 279, 322, 362, 402, 429, 445, 660])
        for old, new in (("tick=429", "tick=402"), ("lookup=same", "lookup=different"),
                         ("uuidSame=true", "uuidSame=false"), ("removed=null", "removed=DISCARDED"),
                         ("alive=true", "alive=false"), ("side=null", "side=NATO"),
                         ("10.0->10.0", "10.0->9.0"), ("10.0->10.0", "9.0->9.0"),
                         ("BA_NEUTRAL", "missing"), (NEUTRAL, NEUTRAL * 2)):
            with self.subTest(change=new), self.assertRaises(ValueError):
                verify.neutral_checkpoints(NEUTRAL.replace(old, new, 1))

    def test_controlled_combat(self):
        window = "[server] BA_REPLACEMENT_WINDOW loss=9 first=90 second=150 contiguous=141 retries=0\n"
        replacement = window + "[server] BA_REPLACEMENT PASS deaths=2 pending=2 natoDelay=80 edcDelay=140 cost=1\n"
        rifle = ("[server] BA_VOLLEY PASS compat=true blocked=true damage=163.25 shots=31 "
                 "arrows=0 ammo=30-29-0-30-29 resupplies=1 delay=50\n")
        bow = ("[server] BA_VOLLEY PASS compat=false blocked=true damage=3.0 shots=0 "
               "arrows=1 ammo=bow resupplies=0 delay=0\n")
        defense = ("[server] BA_DEFENSE PASS scripted=true allyBlocked=2 neutralBlocked=2 enemyHurt=2 "
                   "finalTicket=1 contestedTimeout=10\n")
        log = NEUTRAL + defense + replacement + rifle
        for suite in ("mods", "combined"):
            verify.controlled_combat(log, suite)
        verify.controlled_combat(NEUTRAL + defense + replacement + bow, "main")
        for old, new in (("delay=50", "delay=49"), ("blocked=true", "blocked=false"),
                         (defense, ""), (defense, defense * 2), ("neutralBlocked=2", "neutralBlocked=1"),
                         ("finalTicket=1", "finalTicket=0"), ("contestedTimeout=10", "contestedTimeout=9"),
                         ("edcDelay=140", "edcDelay=80"), ("cost=1", "cost=0"),
                         (window, ""), (window, window * 2), ("loss=9", "loss=10"),
                         ("first=90", "first=89"), ("second=150", "second=151"),
                         ("contiguous=141", "contiguous=140"), ("retries=0", "retries=1"),
                         ("30-29-0", "30-29-1"), ("163.25", "0"), ("arrows=0", "arrows=1"),
                         (rifle, bow), (rifle, ""), (replacement, ""), (rifle, rifle * 2)):
            with self.subTest(change=new), self.assertRaises(ValueError):
                verify.controlled_combat(log.replace(old, new), "mods")
        with self.assertRaises(ValueError):
            verify.controlled_combat(NEUTRAL + defense + replacement + bow.replace("arrows=1", "arrows=0"), "main")

    def test_game_failure_summary(self):
        prefix = "[Server thread/ERROR] [minecraft/LogTestReporter]: "
        line = prefix + "controlledfront failed at -1613547, -60, 2881445! Neutral entity changed"
        self.assertEqual(verify.game_failures([line, line, prefix + "controlledVolley failed at 1, 2, 3!",
                                               prefix + "unknown failed at private details"]),
                         ["controlledFront", "controlledVolley"])
        self.assertEqual(verify.game_failures(["controlledfront failed at 1, 2, 3!",
                                               prefix + "targetingapi passed"]), [])

    def test_game_count(self):
        log = "1 tests are now running at position 0, 1, 2!\n========= 1 GAME TESTS COMPLETE IN 2 s"
        self.assertEqual(verify.game_count(log), 1)
        for bad in ("", log.replace("1 ", "0 "), log.replace("1 GAME", "2 GAME"),
                    log + "\n1 required tests failed :(", log + "\n" + log):
            with self.assertRaises(ValueError):
                verify.game_count(bad)

    def test_combined(self):
        self.assertTrue(verify.battle("combined", COMBINED)["autonomousSweep"])
        for replacement in ("providerWorkers=1", ""):
            with self.assertRaisesRegex(ValueError, "providerWorkers"):
                verify.battle("combined", COMBINED.replace("providerWorkers=2", replacement))
        defense = COMBINED.replace("NATO wins | All sectors taken", "EDC wins | Time expired")
        self.assertFalse(verify.battle("combined", defense.replace("2/2", "1/2"))["autonomousSweep"])
        for old, new in (("arrows=0", "arrows=94"), ("TaCZ=true", "TaCZ=false"),
                         ("slots=8/8", "slots=8/7"), ("orders=700", "orders=701"), ("2/2", "1/1"),
                         ("applied=666", "applied=0"), ("soldierFallbacks=0", "soldierFallbacks=1"),
                         ("hits=119", "hits=0"), ("PASS ", ""), ("parallel=true", "parallel=false")):
            with self.subTest(change=new), self.assertRaises(ValueError):
                verify.battle("combined", COMBINED.replace(old, new))

    def test_sync_modes(self):
        sync = (COMBINED.replace("parallel=true", "parallel=false")
                .replace("providerWorkers=2", "providerWorkers=0")
                .replace("API submits=128 applied=666", "local targeting")
                .replace("providerTargets=660", "providerTargets=0").replace("orders=700", "orders=40"))
        verify.battle("mods", sync)
        with self.assertRaisesRegex(ValueError, "providerWorkers"):
            verify.battle("mods", sync.replace("providerWorkers=0", "providerWorkers=2"))
        with self.assertRaises(ValueError):
            verify.battle("main", sync)
        solo = sync.replace("=true", "=false").replace("rifleShots=37 arrows=0", "rifleShots=0 arrows=5")
        verify.battle("main", solo)
        with self.assertRaises(ValueError):
            verify.battle("mods", solo)

    def test_sound_fixture_before_live_validation(self):
        receipt = "BA_SOUND_BUDGET PASS\n"
        without = LIVE.replace(receipt, "")
        for log in (without, without + receipt, receipt + LIVE,
                    LIVE.replace(receipt, "BA_SOUND_BUDGET FAIL\n"),
                    LIVE.replace(receipt, "BA_SOUND_BUDGET PASS extra\n"),
                    "BA_SOUND_BUDGET FAIL\n" + LIVE):
            with self.subTest(log=log), self.assertRaisesRegex(ValueError, "BattleSoundChecks"):
                verify.targeting(log, ACTIVE)

    def test_active_only(self):
        verify.targeting(LIVE, ACTIVE)
        for log, marker in ((LIVE, "BA_TARGETING PASS mode=disabled workers=0"),
                            (LIVE.replace("invalidated=6", "invalidated=0"), ACTIVE),
                            (LIVE.replace("invalidSeeker=1", "invalidSeeker=2", 1), ACTIVE),
                            (LIVE.replace("PASS redeployment", "SKIP redeployment"), ACTIVE),
                            (LIVE.replace("PASS optional timing", "SKIP optional timing"), ACTIVE),
                            (LIVE.replace("PASS targeting tick wrap", "SKIP targeting tick wrap"), ACTIVE),
                            (LIVE.replace("BA_VISIBILITY", "SKIP_VISIBILITY"), ACTIVE),
                            (LIVE.replace("expired=true", "expired=false"), ACTIVE),
                            (LIVE + "BA_VISIBILITY PASS\n", ACTIVE),
                            (LIVE.replace("PASS grid pruning", "SKIP grid pruning"), ACTIVE),
                            (LIVE.replace("PASS frozen", "SKIP frozen"), ACTIVE),
                            (LIVE.replace("PASS casualty-only", "SKIP casualty-only"), ACTIVE),
                            (LIVE.replace("BA_SYNC", "SKIPPED"), ACTIVE)):
            with self.assertRaises(ValueError):
                verify.targeting(log, marker)

    def test_local_search_requires_both_phases(self):
        evidence = verify.targeting(LIVE, ACTIVE)
        self.assertEqual(evidence["localSight"]["selected"], "2")
        self.assertEqual(evidence["localOracle"]["maxRoster"], "2048")
        for name in ("BA_LOCAL_SIGHT", "BA_LOCAL_ORACLE"):
            row = next(line for line in LIVE.splitlines() if name in line)
            for log in (LIVE.replace(row, ""), LIVE + row + "\n"):
                with self.subTest(marker=name), self.assertRaises(ValueError):
                    verify.targeting(log, ACTIVE)
        for old, new in (("maxRoster=2048", "maxRoster=256"), ("mismatches=0 full", "mismatches=1 full"),
                         ("distances=12245536", "distances=0"), ("blockedNearest=6077", "blockedNearest=0"),
                         ("blocked=true", "blocked=false"), ("restored=true", "restored=false"),
                         ("selected=2,", "selected=1,"), ("searches=3,", "searches=2,"),
                         ("bindings=1", "bindings=2"), ("boundPasses=1", "boundPasses=0"),
                         ("boundSearches=3", "boundSearches=2"), ("blockedNearest=1}", "blockedNearest=0}")):
            with self.subTest(field=old), self.assertRaises(ValueError):
                verify.targeting(LIVE.replace(old, new), ACTIVE)

    def test_ranked_diagnostic_is_separate(self):
        intro, live = LIVE.replace("candidates=1", "candidates=3").split("BA_SYNC")
        log = intro + "BA_SYNC" + (live.replace("invalidated=6", "invalidated=26")
                                  .replace("predicateVeto=2", "predicateVeto=22")
                                  .replace("alternateApplied=0", "alternateApplied=20"))
        marker = ACTIVE.replace("candidates=1 vetoes=0", "candidates=3 vetoes=20")
        verify.targeting_trial(log, marker, ranked=True)
        with self.assertRaises(ValueError):
            verify.targeting(log, marker)
        with self.assertRaises(ValueError):
            verify.targeting_trial(LIVE, ACTIVE, ranked=True)
        for old, new in (("alternateApplied=20", "alternateApplied=19"),
                         ("invalidated=26", "invalidated=6"), ("predicateVeto=22", "predicateVeto=2"),
                         ("outsideRange=2", "outsideRange=1"), ("grid=0", "grid=1")):
            with self.subTest(field=old), self.assertRaises(ValueError):
                verify.targeting_trial(log.replace(old, new), marker, ranked=True)

    def test_map_labels(self):
        import json
        labels = json.loads(Path("main/src/main/resources/assets/brokenaccord/lang/en_us.json").read_bytes())
        verify.map_labels(labels)
        for key, value in (("route_one", None), ("edge_short", ""), ("sector", "%s/%s"),
                           ("edge_compact", "Edge %s"), ("unknown", "%s")):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "map label"):
                verify.map_labels({**labels, "brokenaccord.mapview." + key: value})

    def test_spawn_review_methods(self):
        rows = [f"SpawnReviewTest > case{i}() PASSED" for i in range(16)]
        for method in ("villageStaggerLeavesAGroundLevelGapFromTheObjective",
                       "openGroundExposesEverySlotAndLeavesEveryExitOpen"):
            rows.extend(f"SpawnReviewTest > {method}(Facing) > [{i}] sample PASSED" for i in range(1, 5))
        self.assertEqual(verify.spawn_review_methods("\n".join(rows)), 18)
        for index in (1, 17, 21):
            changed = rows.copy()
            changed[index] = changed[index - 1]
            with self.assertRaisesRegex(ValueError, "SpawnReviewTest"):
                verify.spawn_review_methods("\n".join(changed))

    def test_fire_lane_methods(self):
        rows = [f"FireLaneGuardTest > ordinary{i}() PASSED" for i in range(14)]
        for method, count in verify.FIRE_LANE_SERIES.items():
            rows.extend(f"FireLaneGuardTest > {method}(int) > [{i}] sample PASSED" for i in range(count))
        self.assertEqual(len(rows), 45)
        labels = [row.removesuffix(" PASSED").split(" > ")[-1] for row in rows]
        cls = "firelane.FireLaneGuardTest"
        self.assertEqual(len(verify.qualified_cases(cls, labels, "\n".join(rows))), 45)
        for events in (rows[:-1], rows + [rows[-1]], rows[:-1] + [rows[-2]]):
            with self.assertRaisesRegex(ValueError, "FireLaneGuardTest"):
                verify.qualified_cases(cls, labels, "\n".join(events))
        with self.assertRaisesRegex(ValueError, "FireLaneGuardTest"):
            verify.qualified_cases(cls, labels[:-1] + [labels[-2]], "\n".join(rows))
        self.assertEqual(verify.distinct_methods("\n".join(rows), "FireLaneGuardTest", 25, verify.FIRE_LANE_SERIES), 25)
        for index in (1, 15, 31, 44):
            changed = rows.copy()
            changed[index] = changed[index - 1]
            with self.assertRaisesRegex(ValueError, "FireLaneGuardTest"):
                verify.distinct_methods("\n".join(changed), "FireLaneGuardTest", 25, verify.FIRE_LANE_SERIES)

    def test_lane_sampling_methods(self):
        suite = "FriendlyLaneSamplerTest"
        rows = [f"{suite} > ordinary{i}() PASSED" for i in range(23)]
        for method, count in verify.LANE_SAMPLING_SERIES.items():
            rows.extend(f"{suite} > {method}(String, Kind) > [{i}] sample PASSED" for i in range(count))
        self.assertEqual(len(rows), 53)
        labels = [row.removesuffix(" PASSED").split(" > ")[-1] for row in rows]
        log = "\n".join(rows + ["FireLaneGuardTest > ordinary0() PASSED"])
        self.assertEqual(len(verify.qualified_cases(suite, labels, log)), 53)
        self.assertEqual(verify.distinct_methods(log, suite, 32, verify.LANE_SAMPLING_SERIES), 32)
        for method in verify.LANE_SAMPLING_SERIES:
            short = [row for row in rows if not row.startswith(f"{suite} > {method}(String, Kind) > [0]")]
            with self.assertRaisesRegex(ValueError, method):
                verify.distinct_methods("\n".join(short), suite, 32, verify.LANE_SAMPLING_SERIES)

    def test_replacement_ranking_methods(self):
        suite = "ReplacementRankingTest"
        rows = [f"{suite} > {name}() PASSED" for name in verify.REPLACEMENT_RANKING]
        self.assertEqual(verify.distinct_methods("\n".join(rows), suite, 8, verify.REPLACEMENT_RANKING), 8)
        for index, name in enumerate(verify.REPLACEMENT_RANKING):
            fewer = rows.copy()
            fewer[index] = rows[index - 1]
            with self.subTest(missing=name), self.assertRaises(ValueError):
                verify.distinct_methods("\n".join(fewer), suite, 8, verify.REPLACEMENT_RANKING)

    def test_bow_first_step_methods(self):
        suite = "BowFirstStepTest"
        rows = []
        for method, count in verify.BOW_FIRST_STEP_SERIES.items():
            if count == 1:
                rows.append(f"{suite} > {method}() PASSED")
            else:
                rows.extend(f"{suite} > {method}(Kind) > [{i}] sample PASSED" for i in range(1, count + 1))
        self.assertEqual(len(rows), 34)
        labels = [row.removesuffix(" PASSED").split(" > ")[-1] for row in rows]
        log = "\n".join(rows)
        self.assertEqual(len(verify.qualified_cases(suite, labels, log)), 34)
        self.assertEqual(verify.distinct_methods(log, suite, 15, verify.BOW_FIRST_STEP_SERIES), 15)
        for method in verify.BOW_FIRST_STEP_SERIES:
            short = rows.copy()
            index = next(i for i, row in enumerate(rows) if row.startswith(f"{suite} > {method}("))
            short[index] = f"{suite} > unrelated() PASSED"
            with self.subTest(method=method), self.assertRaisesRegex(ValueError, method):
                verify.distinct_methods("\n".join(short), suite, 15, verify.BOW_FIRST_STEP_SERIES)

    def test_junit_classes(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            for cls, count in verify.JUNIT_MINIMUMS.items():
                path = directory / f"TEST-{cls}.xml"
                cases = "".join(f'<testcase name="{i}" classname="org.brokenaccord.{cls}"/>'
                                for i in range(count))
                path.write_text(f'<testsuite tests="{count}" failures="0" errors="0" skipped="0">{cases}</testsuite>')
            self.assertGreaterEqual(sum(verify.junit(directory).values()), 606)
            layout = directory / "TEST-DeploymentLayoutTest.xml"
            original = layout.read_text()
            layout.write_text(original.replace("DeploymentLayoutTest", "UnrelatedTest"))
            with self.assertRaisesRegex(ValueError, "DeploymentLayoutTest"):
                verify.junit(directory)
            layout.write_text(original)
            fire = directory / "TEST-firelane.FireLaneGuardTest.xml"
            original = fire.read_text()
            # Six methods can share the same two labels. Preserve the class
            # in diagnostics even when a synthetic XML suite has no event log.
            labels = [f"[{i % 2 + 1}] sample" for i in range(12)] + [f"ordinary{i}()" for i in range(33)]
            rows = [f"FireLaneGuardTest > method{i // 2}(int) > {label} PASSED"
                    for i, label in enumerate(labels[:12])]
            rows.extend(f"FireLaneGuardTest > {label} PASSED" for label in labels[12:])
            cases = "".join(f'<testcase name="{label}" classname="org.brokenaccord.firelane.FireLaneGuardTest"/>'
                            for label in labels)
            fire.write_text(f'<testsuite tests="45" failures="0" errors="0" skipped="0">{cases}</testsuite>')
            sampler = directory / "TEST-lanesampling.FriendlyLaneSamplerTest.xml"
            initial = sampler.read_text()
            lane = "org.brokenaccord.lanesampling.FriendlyLaneSamplerTest"
            lane_labels = labels + [f"extra{i}()" for i in range(8)]
            cases = "".join(f'<testcase name="{label}" classname="{lane}"/>' for label in lane_labels)
            sampler.write_text(f'<testsuite tests="53" failures="0" errors="0" skipped="0">{cases}</testsuite>')
            lane_rows = [row.replace("FireLaneGuardTest", "FriendlyLaneSamplerTest") for row in rows]
            lane_rows.extend(f"FriendlyLaneSamplerTest > {label} PASSED" for label in lane_labels[45:])
            bow = directory / "TEST-lanesampling.BowFirstStepTest.xml"
            initial_bow = bow.read_text()
            bow_name = "org.brokenaccord.lanesampling.BowFirstStepTest"
            cases = "".join(f'<testcase name="{label}" classname="{bow_name}"/>' for label in labels[:34])
            bow.write_text(f'<testsuite tests="34" failures="0" errors="0" skipped="0">{cases}</testsuite>')
            bow_rows = [row.replace("FireLaneGuardTest", "BowFirstStepTest") for row in rows[:34]]
            result = verify.junit(directory, "\n".join(rows + lane_rows + bow_rows))
            self.assertEqual(result[bow_name], 34)
            for events in (bow_rows[:-1], bow_rows + [bow_rows[0]]):
                with self.assertRaisesRegex(ValueError, r"lanesampling\.BowFirstStepTest"):
                    verify.junit(directory, "\n".join(rows + lane_rows + events))
            self.assertEqual(result["org.brokenaccord.firelane.FireLaneGuardTest"], 45)
            self.assertEqual(result[lane], 53)
            for events in (lane_rows[:-1], lane_rows + [lane_rows[-1]]):
                with self.assertRaisesRegex(ValueError, r"lanesampling\.FriendlyLaneSamplerTest"):
                    verify.junit(directory, "\n".join(rows + events + bow_rows))
            for events in ([], rows[1:], rows + [rows[0]]):
                with self.assertRaisesRegex(ValueError, r"firelane\.FireLaneGuardTest"):
                    verify.junit(directory, "\n".join(events + lane_rows + bow_rows))
            sampler.write_text(initial)
            bow.write_text(initial_bow)
            with self.assertRaisesRegex(ValueError, r"firelane\.FireLaneGuardTest"):
                verify.junit(directory)
            fire.write_text(original)
            for cls in ("pathrecovery.PathRecoveryTest", "editorpreview.EditorPreviewServiceTest",
                        "editorgateway.EditorSessionGatewayTest", "griddeployment.GridDeploymentTest",
                        "battlefield.SpawnPreviewTest", "wavesampling.WaveSamplerTest",
                        "cover.CoverSelectorTest", "spawnreview.SpawnReviewTest",
                        "coversampling.CoverSamplerTest", "firelane.FireLaneGuardTest",
                        "squadcontroller.SquadControllerTest",
                        "squadruntime.SquadSessionTest", "squadruntime.WalkingTerrainTest",
                        "lanesampling.FriendlyLaneSamplerTest", "lanesampling.BowFirstStepTest",
                        "locomotion.KinematicsTest",
                        "locomotion.LocomotionTest", "locomotion.RigidPoseTest",
                        "locomotion.client.SoldierGaitTest",
                        "client.BattleMapTest", "terrainsampling.SamplingPolicyTest", "villageadapter.VillageAdapterTest"):
                suite = directory / f"TEST-{cls}.xml"
                complete = suite.read_text()
                suite.write_text(complete.replace('name="1"', 'name="0"'))
                with self.assertRaisesRegex(ValueError, cls):
                    verify.junit(directory)
                suite.write_text(complete)
            cues = directory / "TEST-tacmap.SectorCuesTest.xml"
            original = cues.read_text()
            cues.write_text(original.replace('name="9"', 'name="8"'))
            with self.assertRaisesRegex(ValueError, "SectorCuesTest"):
                verify.junit(directory)
            cues.write_text(original)
            village = directory / "TEST-village.VillageBlueprintTest.xml"
            complete = village.read_text()
            village.write_text(complete.replace('name="12"', 'name="11"'))
            with self.assertRaisesRegex(ValueError, "VillageBlueprintTest"):
                verify.junit(directory)
            village.write_text(complete)
            path = directory / "TEST-equipment.KitCatalogTest.xml"
            baseline = path.read_text()
            path.write_text(baseline.replace('skipped="0"', 'skipped="1"'))
            with self.assertRaises(ValueError):
                verify.junit(directory)
            path.write_text(baseline.replace('name="10"', 'name="9"'))
            with self.assertRaisesRegex(ValueError, "KitCatalogTest"):
                verify.junit(directory)
            path.rename(directory / "unreported.xml")
            with self.assertRaisesRegex(ValueError, "KitCatalogTest"):
                verify.junit(directory)

    def test_packaged_blockout(self):
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp) / "source.properties"
            source.write_bytes(b"geometry=fixture\n")
            archive = Path(temp) / "fixture.jar"
            for data in (None, b"stale", source.read_bytes()):
                with ZipFile(archive, "w") as jar:
                    if data is not None:
                        jar.writestr(verify.BLOCKOUT, data)
                with ZipFile(archive) as jar:
                    if data == source.read_bytes():
                        verify.check_blockout(jar, source)
                    else:
                        with self.assertRaises(ValueError):
                            verify.check_blockout(jar, source)

    def test_benchmark_matrix(self):
        rows = []
        for workers, adaptive, dispersed in ((2, 0, 0), (1, 0, 0), (4, 0, 0),
                                             (2, 1, 0), (2, 1, 1), (2, 0, 1)):
            a, d = str(bool(adaptive)).lower(), str(bool(dispersed)).lower()
            rows.append(f"BA_SCALE=full soldiers=1024 warmup=30 samples=200 workers={workers} range=32 "
                        f"adaptive={a} grid={a} dispersed={d}\n"
                        f"synthetic_us decisions={150000 if dispersed else 204800} mismatches=0 "
                        f"stats=Stats[workers={workers}, pending=0, accepted=230, rejected=0, "
                        "expired=0, failed=0, completed=230]\n")
        self.assertEqual(len(verify.heavy("".join(rows))), 6)
        for bad in (rows[:-1], rows[:-1] + [rows[0]]):
            with self.assertRaises(ValueError):
                verify.heavy("".join(bad))


if __name__ == "__main__":
    unittest.main()
