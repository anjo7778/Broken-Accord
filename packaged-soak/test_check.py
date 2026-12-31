"""GitHub-only reader fixtures. None of these records count as play."""
import contextlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest

from check import check, gate

gate.hosted(os.environ)
JOB = dict(GITHUB_SHA="a" * 40, GITHUB_RUN_ID="17", GITHUB_RUN_ATTEMPT="1")
JARS = {gate.MAIN: "b" * 64, gate.PROVIDER: "c" * 64, **gate.PINS}


class AuditTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.out = Path(temp.name)
        self.env = dict(os.environ, **JOB, START_SCALE="full", BA_SCALE="full")
        for suite, jar in (("main", gate.MAIN), ("performance", gate.PROVIDER)):
            path = self.out / f"evidence-{suite}-1"
            path.mkdir()
            (path / "integration.json").write_text(json.dumps(dict(
                **JOB, suite=suite, start_scale="full", passed=True, suite_exit=0, packaged={jar: JARS[jar]})))

    def fixture(self, short=True):
        files = ", ".join(f"{k}={v}" for k, v in sorted(JARS.items()))
        lines = ["BA_SOAK_LOADED variant=combined scale=full files={" + files + "}"]
        trace = dict(**JOB, packaged=JARS, launch="packaged-singleplayer", minecraft="1.21.1",
                     neoforge="21.1.262", java=21, variant="combined", scale="full", botsPerSide=8,
                     tickets=100, secondsPerSector=90, rounds=[], errors=0, soldierFallbacks=0,
                     targetingFailures=0, end="partial" if short else "complete")
        per_sector = 5 if short else 75
        duration = per_sector * 6
        clock = 0
        for match, role in enumerate(["NATO", "EDC", "SPECTATE", "SPECTATE"][:2 if short else 4], 1):
            def audit(data):
                lines.append(f"BA_SOAK_LIVE audit={data} match={match}")

            audit(f"start role={role} sectors=6 tickets=100 seconds=90 live=0")
            lines.append(f"BA_SOAK_START match={match} role={role}")
            for sec in range(1, duration):
                index, offset = divmod(sec, per_sector)
                points = max(0, offset - per_sector + 4) * 3
                audit(f"play tick={sec*20} sector={index+1} tickets={99+index*5} seconds={90-offset} "
                      f"points={points} live={15 if offset else 0} orders={sec*10} deaths=1 provider={sec}")
            audit(f"result ticks={duration*20} winner=NATO shots=20 arrows=0 combat={int(match == 2)} roster=0")
            lines.append(f"BA_SOAK_RESULT match={match} winner=NATO activeMs={match*duration*1000} "
                         f"combatDeaths={int(match >= 2)}")
            if match == 1:
                audit("walk start=12 release=20 serverHeld=8 tail=6 clientSouth=1000 serverSouth=1000 "
                      "forward=15 blocked=0 callbacks=16 clientCm=154 serverCm=155 steps=9 settled=1 samples=22 batches=0")
            motion = "held=16 moving=9 cm=155" if match == 1 else "held=0 moving=0 cm=0"
            audit(f"clean {motion} pending=0 keys=0")
            reopen = match == (1 if short else 3)
            if reopen or match == (2 if short else 4):
                lines.extend("BA_SOAK_PHASE " + event for event in
                             ("PAUSE", "RETURN_CLICK", "SERVER_STOPPING", "SERVER_STOPPED", "QUIT", "SAVE_CLOSED"))
            if reopen:
                lines.extend(["BA_SOAK_PHASE REOPEN", "BA_SOAK_PHASE OPEN_SAVE"])
                lines.append(f"BA_SOAK_REOPEN match={match}")
            samples = []
            for _ in range(duration // 5):
                samples.append(dict(fromMs=clock, toMs=clock + 5000, ticks=100, frames=120,
                                    sampledHeapBytes=1000000000, tickP95Ms=45, frameIntervalP95Ms=51))
                clock += 5000
            clock += 3000
            trace["rounds"].append(dict(matchId=match, role="spectator" if match > 2 else role.lower(),
                                        winner="nato", freshStart=True, natoDeployed=8, edcDeployed=8,
                                        remainingSoldiers=0, remainingArrows=0, playerDeaths=int(match == 2),
                                        reopenedAfter=reopen, samples=samples))
        count = len(trace["rounds"])
        end = "PREFLIGHT" if short else "COMPLETE"
        lines.append(f"BA_SOAK_{end} rounds={count} activeMs={duration*count*1000} combatDeaths=1")
        if not short:
            verdict = gate.validate(trace, self.out, "combined", "full", 0, self.env)
            (self.out / "validation.log").write_text(json.dumps(verdict))
        self.trace = self.out / ("partial.json" if short else "trace.json")
        self.trace.write_text(json.dumps(trace))
        return "\n".join(lines)

    def read(self, text, mode="preflight"):
        (self.out / "steps.log").write_text(text)
        with contextlib.redirect_stdout(io.StringIO()):
            return check(mode, self.out, self.out, self.env)

    def test_short_is_never_endurance(self):
        text = self.fixture()
        result = self.read(text)
        self.assertFalse(result["endurance"])
        self.assertEqual(result["restarts"], 1)
        with self.assertRaises(ValueError):
            self.read(text, "full")

    def test_full_requires_matching_validation(self):
        text = self.fixture(False)
        result = self.read(text, "full")
        self.assertTrue(result["endurance"])
        self.assertEqual((result["activeMs"], result["restarts"]), (1800000, 3))
        self.assertEqual((result["verifiedSaveClosures"], result["maxRestartGapMs"]), (2, 3000))
        path = self.out / "validation.log"
        path.write_text(json.dumps({**gate.read_json(path), "activeMs": 1799999}))
        with self.assertRaises(ValueError):
            self.read(text, "full")

    def test_rejects_corrupt_steps(self):
        text = self.fixture()
        for old, new in (("held=16", "held=0"), ("cm=155", "cm=0"), ("keys=0", "keys=1"),
                         ("pending=0", "pending=1"), ("roster=0", "roster=2"),
                         ("tick=20 ", "tick=40 "), ("live=15", "live=17"), ("shots=20", "shots=0"),
                         ("tickets=99", "tickets=101"), ("seconds=89", "seconds=90"),
                         ("points=3", "points=5"), ("sector=2", "sector=3"), ("arrows=0", "arrows=1"),
                         ("REOPEN match=1", "REOPEN match=2"), ("PREFLIGHT", "COMPLETE"),
                         ("ticks=600", "ticks=601"), ("combat=0", "combat=1"), ("cm=155", "cm=155 cm=155")):
            with self.subTest(old=old):
                self.assertIn(old, text)
                with self.assertRaises(ValueError):
                    self.read(text.replace(old, new, 1))

    def test_walk_is_bound_to_both_clocks_and_release(self):
        text = self.fixture()
        delayed = text.replace("release=20 serverHeld=8 tail=6", "release=12 serverHeld=0 tail=12")
        self.assertEqual(self.read(delayed)["walkCm"], 155)
        extended = (text.replace("callbacks=16", "callbacks=24").replace("held=16", "held=24")
                    .replace("samples=22", "samples=30"))
        self.assertEqual(self.read(extended)["walkCm"], 155)
        for old, new in (("release=20", "release=21"), ("tail=6", "tail=21"),
                         ("serverSouth=1000", "serverSouth=0"), ("forward=15", "forward=0"),
                         ("clientCm=154", "clientCm=0"), ("serverCm=155", "serverCm=39"),
                         ("steps=9", "steps=1"), ("moving=9", "moving=8"),
                         ("callbacks=16", "callbacks=17"), ("settled=1", "settled=0")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.read(text.replace(old, new, 1))

    def test_server_batch_needs_ordered_client_steps(self):
        batch = ("BA_SOAK_LIVE audit=batch tick=15 observed=9 from=3 to=9 impulses=6 "
                 "maxMm=220 deltaMm=1300 matched=1 match=1\n")
        text = self.fixture().replace("batches=0", "batches=1").replace(
            "BA_SOAK_LIVE audit=clean", batch + "BA_SOAK_LIVE audit=clean", 1)
        self.assertEqual(self.read(text)["walkCm"], 155)
        self.assertEqual(self.read(text.replace("observed=9", "observed=8"))["walkCm"], 155)
        for old, new in (("matched=1", "matched=0"), ("maxMm=220", "maxMm=1000"),
                         ("deltaMm=1300", "deltaMm=1900"), ("observed=9", "observed=7"),
                         ("impulses=6", "impulses=1"), ("tick=15 ", "tick=27 "), (batch, "")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.read(text.replace(old, new, 1))
        reused = text.replace("batches=1", "batches=2").replace(batch, batch + batch.replace("tick=15", "tick=16"))
        with self.assertRaises(ValueError):
            self.read(reused)

    def test_both_save_closures_and_callback_order(self):
        text = self.fixture()
        stop = "BA_SOAK_PHASE SERVER_STOPPING\n"
        stopped = "BA_SOAK_PHASE SERVER_STOPPED\n"
        quit_event = "BA_SOAK_PHASE QUIT\n"
        closed = "BA_SOAK_PHASE SAVE_CLOSED\n"
        sequence = stop + stopped + quit_event
        for order in (quit_event + stop + stopped, stop + quit_event + stopped):
            self.assertEqual(self.read(text.replace(sequence, order))["verifiedSaveClosures"], 2)
        for changed in (text.replace(stop, "", 1), text.replace(stopped, stop, 1),
                        text.replace(sequence, stopped + stop + quit_event, 1),
                        text.replace(quit_event, "", 1), text.replace(closed, "", 1),
                        text.replace(closed + "BA_SOAK_PREFLIGHT", "BA_SOAK_PREFLIGHT"),
                        text.replace("BA_SOAK_PHASE RETURN_CLICK\n", "", 1),
                        text.replace("BA_SOAK_PHASE OPEN_SAVE\n", "", 1),
                        text.replace(closed, closed * 2, 1)):
            with self.assertRaises(ValueError):
                self.read(changed)

    def test_missing_observation_and_late_error(self):
        text = self.fixture()
        for changed in (text + "\nBA_SOAK_FAILED", "\n".join(text.splitlines()[:3] + text.splitlines()[4:])):
            with self.assertRaises(ValueError):
                self.read(changed)

    def test_stale_bad_or_discontinuous_trace(self):
        text = self.fixture()
        for key, value in (("GITHUB_SHA", "d"*40), ("errors", 1), ("end", "complete"), ("packaged", {})):
            trace = gate.read_json(self.trace)
            self.trace.write_text(json.dumps({**trace, key: value}))
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.read(text)
            self.trace.write_text(json.dumps(trace))
        trace["rounds"][1]["samples"][0]["fromMs"] += 60000
        self.trace.write_text(json.dumps(trace))
        with self.assertRaises(ValueError):
            self.read(text)


if __name__ == "__main__":
    unittest.main()
