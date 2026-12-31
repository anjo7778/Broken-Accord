"""Synthetic parser fixtures only. No game, release evidence, or network access."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import validate as gate

gate.hosted(os.environ)

# Deliberately synthetic and confined to the temporary fixture directory.
JOB = dict(GITHUB_SHA="a" * 40, GITHUB_RUN_ID="123", GITHUB_RUN_ATTEMPT="2")
JARS = {gate.MAIN: "b" * 64, gate.PROVIDER: "c" * 64, **gate.PINS}


def fixture(variant="standalone", scale="full"):
    bots = gate.SIZES[scale]
    rounds = []
    clock = 0
    # Eight 225-second rounds, 360 windows. Restarts must add no credit.
    for n, role in enumerate(["nato", "edc", "spectator", "edc"] * 2):
        samples = []
        for _ in range(45):
            samples.append(dict(fromMs=clock, toMs=clock + 5000, ticks=100, frames=250,
                                tickP95Ms=55.5, frameIntervalP95Ms=24, sampledHeapBytes=2**30))
            clock += 5000
        rounds.append(dict(matchId=n + 4, role=role, winner="edc", playerDeaths=int(n == 0),
                           natoDeployed=bots, edcDeployed=bots, freshStart=True,
                           remainingSoldiers=0, remainingArrows=0, reopenedAfter=n == 3,
                           samples=samples))
        clock += 10_000
    return dict(**JOB, packaged={k: JARS[k] for k in (gate.MAIN, *gate.VARIANTS[variant])},
                launch="packaged-singleplayer", minecraft="1.21.1", neoforge="21.1.262", java=21,
                variant=variant, scale=scale, botsPerSide=bots, tickets=30, secondsPerSector=120,
                rounds=rounds, end="complete", errors=0, soldierFallbacks=0, targetingFailures=0)


class SoakFixtures(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = dict(os.environ, **JOB, START_SCALE="full", BA_SCALE="full")
        for suite, name in (("main", gate.MAIN), ("performance", gate.PROVIDER)):
            path = self.root / f"evidence-{suite}-2" / "integration.json"
            path.parent.mkdir()
            path.write_text(json.dumps(dict(**JOB, suite=suite, start_scale="full",
                                            passed=True, suite_exit=0, packaged={name: JARS[name]})))

    def checked(self, trace, code=0):
        return gate.validate(trace, self.root, trace["variant"], trace["scale"], code, self.env)

    def cli(self, trace, code=0):
        path = self.root / "fixture.json"
        path.write_text(json.dumps(trace))
        return subprocess.run([sys.executable, "-B", gate.__file__, str(path), str(self.root),
                               "--variant", trace["variant"], "--scale", trace["scale"],
                               "--client-exit", str(code)], capture_output=True, text=True, env=self.env)

    def test_full_profiles_and_measured_totals(self):
        for variant in gate.VARIANTS:
            with self.subTest(variant=variant):
                result = self.checked(fixture(variant))
                self.assertIs(result["passed"], True)
                self.assertEqual(result["activeMs"], 1_800_000)
                self.assertEqual(result["cleanRestarts"], 7)
                self.assertEqual(result["samples"], 360)
                self.assertEqual(result["maxWindowTickP95Ms"], 55.5)
                self.assertEqual(result["maxWindowFrameIntervalP95Ms"], 24)
                self.assertEqual(result["peakSampledHeapBytes"], 2**30)

    def test_cli_exit_codes(self):
        success = self.cli(fixture())
        self.assertEqual(success.returncode, 0, success.stderr)
        self.assertEqual(json.loads(success.stdout)["classification"], "full")
        reduced = self.cli(fixture(scale="small"))
        self.assertEqual(reduced.returncode, 2, reduced.stderr)
        self.assertIs(json.loads(reduced.stdout)["passed"], False)
        failure = self.cli(fixture(), 124)
        self.assertEqual(failure.returncode, 1)
        self.assertFalse(failure.stdout)
        self.assertIn("BA_SOAK_INVALID", failure.stderr)

    def test_reduced_cannot_clear_full(self):
        for scale in ("small", "tiny"):
            self.assertEqual(self.checked(fixture(scale=scale))["classification"], "reduced")
        for key in ("BA_SCALE", "START_SCALE"):
            self.env[key] = "small"
            self.assertIs(self.checked(fixture())["passed"], False)
            self.env[key] = "full"
        self.env["RUNNER_ENVIRONMENT"] = "self-hosted"
        with self.assertRaisesRegex(ValueError, "GitHub-hosted"):
            self.checked(fixture())

    def test_build_records(self):
        for suite in ("main", "performance"):
            path = self.root / f"evidence-{suite}-2" / "integration.json"
            source = json.loads(path.read_text())
            for key, value in (("GITHUB_SHA", "d" * 40), ("GITHUB_RUN_ID", "4"),
                               ("GITHUB_RUN_ATTEMPT", "1"), ("passed", 1), ("suite_exit", False),
                               ("start_scale", "tiny"), ("suite", "mods"), ("packaged", {})):
                path.write_text(json.dumps({**source, key: value}))
                with self.subTest(suite=suite, key=key), self.assertRaises(ValueError):
                    self.checked(fixture("combined"))
            path.write_text(json.dumps(source))

    def test_loaded_jar_set(self):
        for name in JARS:
            trace = fixture("combined")
            trace["packaged"][name] = "d" * 64
            with self.subTest(jar=name), self.assertRaisesRegex(ValueError, "jar mismatch"):
                self.checked(trace)
        trace = fixture()
        trace["packaged"]["other.jar"] = "c" * 64
        with self.assertRaises(ValueError):
            self.checked(trace)

    def test_identity_runtime_and_completion(self):
        for key, value in (("GITHUB_SHA", "a" * 7), ("GITHUB_RUN_ID", 123),
                           ("GITHUB_RUN_ATTEMPT", "1"), ("launch", "development"),
                           ("minecraft", "1.21"), ("neoforge", "21.1.1"), ("java", 17),
                           ("end", "timeout"), ("errors", 1), ("targetingFailures", 1),
                           ("soldierFallbacks", 1), ("botsPerSide", 4), ("tickets", 0),
                           ("secondsPerSector", 9), ("passed", True)):
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.checked({**fixture(), key: value})
        for variant, scale in (("mods", "full"), ("standalone", "tiny")):
            with self.assertRaises(ValueError):
                gate.validate(fixture(), self.root, variant, scale, 0, self.env)

    def test_downtime_is_not_play(self):
        trace = fixture()
        trace["rounds"][-1]["samples"][-1]["toMs"] -= 1
        with self.assertRaisesRegex(ValueError, "1799999 ms"):
            self.checked(trace)

    def test_continuity(self):
        for index, offset, key, delta in ((0, 0, "fromMs", 1), (0, 1, "fromMs", 1),
                                          (0, 1, "fromMs", -1), (0, 0, "toMs", -5000),
                                          (7, -1, "toMs", 10_001)):
            trace = fixture()
            trace["rounds"][index]["samples"][offset][key] += delta
            with self.subTest(index=index, offset=offset, delta=delta), self.assertRaises(ValueError):
                self.checked(trace)
        trace = fixture()
        for sample in trace["rounds"][-1]["samples"]:
            sample["fromMs"] += 51_000
            sample["toMs"] += 51_000
        with self.assertRaisesRegex(ValueError, "gap"):
            self.checked(trace)

    def test_metrics_required_in_every_window(self):
        for key in ("ticks", "frames", "sampledHeapBytes", "tickP95Ms", "frameIntervalP95Ms"):
            for value in (0, -1, True, "1", None, float("nan"), float("inf")):
                trace = fixture()
                trace["rounds"][5]["samples"][10][key] = value
                with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                    self.checked(trace)

    def test_restarts_and_deployments(self):
        for key, value in (("natoDeployed", 7), ("edcDeployed", 9), ("freshStart", 1),
                           ("matchId", 4), ("matchId", 6), ("remainingSoldiers", 1),
                           ("remainingArrows", 1), ("samples", []), ("winner", "stopped")):
            trace = fixture()
            trace["rounds"][1][key] = value
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                self.checked(trace)
        trace = fixture()
        trace["rounds"] = trace["rounds"][:3]
        with self.assertRaisesRegex(ValueError, "four rounds"):
            self.checked(trace)

    def test_required_scenarios(self):
        for key, value in (("role", "nato"), ("playerDeaths", 0), ("reopenedAfter", False)):
            trace = fixture()
            for row in trace["rounds"]:
                row[key] = value
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "missing role"):
                self.checked(trace)
        trace = fixture()
        trace["rounds"][2]["playerDeaths"] = 1
        with self.assertRaisesRegex(ValueError, "spectator death"):
            self.checked(trace)

    def test_truncated_or_ambiguous_json(self):
        path = self.root / "malformed.json"
        for content in ('{"end":', '{"end":"failed","end":"complete"}', '{}{}'):
            path.write_text(content)
            with self.assertRaises(ValueError):
                gate.read_json(path)
        trace = fixture()
        del trace["rounds"][-1]["samples"][-1]["frames"]
        with self.assertRaisesRegex(ValueError, "missing frames"):
            self.checked(trace)


if __name__ == "__main__":
    unittest.main()
