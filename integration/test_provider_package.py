"""Hosted fixtures for packaged provenance. No game or third-party binaries."""
import hashlib
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from integration import provider_package as package
from soak.validate import MAIN, PINS, expected_jars, hosted


class ProviderPackage(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.home = self.root / "ba-soak-1234abcd"
        self.home.mkdir()
        self.env = dict(GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted", RUNNER_OS="Linux",
                        GITHUB_REPOSITORY="anjo7778/Broken-Accord", GITHUB_REF="refs/heads/integration/next",
                        GITHUB_EVENT_NAME="push", GITHUB_SHA="a" * 40, GITHUB_RUN_ID="42", GITHUB_RUN_ATTEMPT="2",
                        RUNNER_TEMP=str(self.root), BA_SOAK_HOME=str(self.home), BA_SCALE="full",
                        BA_PLAYER_DEMO="1", BA_RAGDOLLIFIED="true", BA_SOAK_VARIANT="ragdollified")
        self.stage = self.home / "stage"
        self.stage.mkdir()
        for name in (MAIN, "tacz.jar", package.PROVIDER):
            (self.stage / name).write_bytes(name.encode())
        self.files = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in self.stage.iterdir()}
        self.expected = {name: self.files[name] for name in (MAIN, "tacz.jar")}

    def test_full_fresh_candidate_only(self):
        self.assertEqual(package.home_for(self.env), self.home)
        for key, bad in (("GITHUB_REF", "refs/heads/main"), ("GITHUB_EVENT_NAME", "workflow_dispatch"),
                         ("RUNNER_ENVIRONMENT", "self-hosted"), ("BA_SCALE", "small"), ("BA_SOAK_PREFLIGHT", "1"),
                         ("BA_PLAYER_DEMO", "0"), ("BA_RAGDOLLIFIED", "false"), ("BA_SOAK_VARIANT", "mods"),
                         ("BA_SOAK_HOME", str(self.stage))):
            with self.subTest(key=key), self.assertRaises(ValueError):
                package.home_for({**self.env, key: bad})

    def test_record_bound_to_attempt_and_rifle_pin(self):
        folder = self.root / "evidence-main-2"
        folder.mkdir()
        record = dict(GITHUB_SHA="a" * 40, GITHUB_RUN_ID="42", GITHUB_RUN_ATTEMPT="2",
                      suite="main", passed=True, start_scale="full", suite_exit=0,
                      packaged={MAIN: self.files[MAIN]})
        path = folder / "integration.json"
        path.write_text(json.dumps(record))
        self.assertEqual(expected_jars(self.root, self.env, "rifle"),
                         {MAIN: self.files[MAIN], "tacz.jar": PINS["tacz.jar"]})
        for key, bad in (("GITHUB_SHA", "b" * 40), ("GITHUB_RUN_ID", "1"), ("GITHUB_RUN_ATTEMPT", "1"),
                         ("passed", False), ("start_scale", "tiny"), ("suite_exit", 1)):
            with self.subTest(key=key), self.assertRaises(ValueError):
                path.write_text(json.dumps({**record, key: bad}))
                expected_jars(self.root, self.env, "rifle")

    def test_inventory_and_replaced_bytes(self):
        payload = package.PROVIDER.encode()
        with self.assertRaisesRegex(ValueError, "Ragdollified pin"):
            package.inspect(self.stage, self.expected)
        # Only fixture bytes receive a fixture pin. Production pins stay in provider_package.
        with patch.multiple(package, SIZE=len(payload), SHA512=hashlib.sha512(payload).hexdigest()):
            self.assertEqual(package.inspect(self.stage, self.expected), self.files)
            for name in self.files:
                path = self.stage / name
                data = path.read_bytes()
                with self.subTest(jar=name), self.assertRaises(ValueError):
                    path.write_bytes(b"!" + data[1:])
                    package.inspect(self.stage, self.expected)
                path.write_bytes(data)
        (self.stage / "gore.jar").touch()
        with self.assertRaisesRegex(ValueError, "Unrecognized"):
            package.inventory(self.stage)

    def test_input_metadata_and_symlinks(self):
        inputs = self.root / "ba-ragdollified.12345678"
        inputs.mkdir()
        for name in ("tacz.jar", package.PROVIDER, "version.json", "provider.toml"):
            (inputs / name).touch()
        package.inventory(inputs, inputs=True)
        (inputs / "tacz.jar").rename(self.root / "elsewhere")
        with self.assertRaisesRegex(ValueError, "Unrecognized"):
            package.inventory(inputs, inputs=True)
        (inputs / "tacz.jar").symlink_to(self.root / "elsewhere")
        with self.assertRaisesRegex(ValueError, "Unrecognized"):
            package.inventory(inputs, inputs=True)

    def test_profile_and_originals(self):
        frames = self.home / "frames"
        frames.mkdir()
        files = ", ".join(f"{key}={value}" for key, value in sorted(self.files.items()))
        actor = "id=15 uuid=fd3c4833-5dc6-47c0-a66f-39362267a982"
        flags = "ragdollified=true tacz=true gore=false trauma=false performance=false"
        lines = ["BA_SOAK_LOADED variant=ragdollified scale=full files={" + files + "}",
                 "BA_PLAYER_PROVIDER stage=before " + flags,
                 "BA_PLAYER_START match=1 quickDemo=true survival=true role=NATO gun=tacz:m4a1 "
                 "natoM4=8 edcAK=8 ai=true tickets=30 seconds=120 sectors=2 provider=ragdollified",
                 "BA_PLAYER_PROVIDER stage=live " + flags,
                 "BA_PLAYER_CAMERA firstPerson=true hud=true gun=tacz:m4a1",
                 f"BA_PLAYER_DEATH tick=62 {actor} side=NATO shooter=17 from=EDC source=tacz:bullet",
                 f"BA_PLAYER_TRACK {actor} event=removed frames=11 x=321 depth=15 "
                 "clearance=125 quality=35 complete=true",
                 "BA_PLAYER_RESULT tick=240 orders=10 casualties=1 bulletDeaths=1 "
                 "summary=RoundSummary[matchId=1, winner=NONE, natoDeployed=8, edcDeployed=8, "
                 "playerDeaths=0, playerCombatDeaths=0, remainingSoldiers=0, remainingArrows=0, "
                 "soldierFallbacks=0, arrowsFired=0, rifleShots=18, targetingFailures=0, "
                 "natoPlayerSeconds=12, edcPlayerSeconds=0, spectatorSeconds=0, watcherSeconds=0]",
                 "BA_PLAYER_PROVIDER stage=end " + flags]
        names = ["setup.png", "deploy.png", "hud.png"]
        for i, ms in enumerate((-40, 0, 90, 190, 310, 500, 760, 1100, 1550, 2150, 3100)):
            names.append(f"body1-{i:02d}-321-250.png")
            lines.append(f"BA_PLAYER_FRAME file={names[-1]} {actor} depth=15 deathTick=62 tick={62 + ms // 50}"
                         f" ms={ms} present={str(ms < 1100).lower()}")
        lines.extend(["BA_PLAYER_SERIES selected=1 complete=1",
                      "BA_PLAYER_SHUTDOWN saved=true stopped=true hud=true captured=true",
                      "BA_PLAYER_COMPLETE saved=true stopped=true visualReview=pending"])
        # The reader checks the envelope. PlayerReview separately decodes real screenshots.
        for name in names:
            (frames / name).write_bytes(bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0")
                                        + name.encode() + bytes.fromhex("0000000049454e44ae426082"))
        result = package.review(self.home, lines, self.files, self.env)
        self.assertEqual(set(result["sha256"]), set(names))
        self.assertEqual(result["visualReview"], "pending")
        self.assertEqual(result["effectsReview"], "pending")
        stages = [i for i, line in enumerate(lines) if line.startswith("BA_PLAYER_PROVIDER ")]
        self.assertEqual(result["providerStages"], [lines[i] for i in stages])
        self.assertEqual(result["result"], lines[7])
        self.assertEqual(result["series"][1]["track"]["event"], "removed")
        for old, new, reason in (
            ("matchId=1,", "matchId=2,", "summary"),
            ("orders=10 ", "orders=0 ", "summary"),
            ("remainingSoldiers=0,", "remainingSoldiers=1,", "summary"),
            ("targetingFailures=0,", "targetingFailures=1,", "summary"),
            ("rifleShots=18,", "rifleShots=0,", "summary"),
            ("bulletDeaths=1 ", "bulletDeaths=2 ", "bullet deaths"),
            ("tick=240 ", "tick=61 ", "bullet deaths"),
            ("firstPerson=true", "firstPerson=false", "player view"),
            ("stopped=true", "stopped=false", "shutdown"),
            ("event=removed", "event=life-ended", "packaged track"),
            ("frames=11 ", "frames=10 ", "packaged track"),
            ("x=321 ", "x=320 ", "projection"),
            ("body1-05-321", "body1-05-320", "projection"),
            ("ms=90 ", "ms=89 ", "Premature"),
        ):
            with self.subTest(change=new):
                self.assertTrue(any(old in line for line in lines))
                with self.assertRaisesRegex(ValueError, reason):
                    package.review(self.home, [row.replace(old, new) for row in lines], self.files, self.env)
        with self.assertRaisesRegex(ValueError, "Duplicate packaged track"):
            package.review(self.home, lines[:6] + [lines[6]] + lines[6:], self.files, self.env)
        with self.assertRaisesRegex(ValueError, "Unmatched packaged track"):
            package.review(self.home, lines[:6] + lines[7:], self.files, self.env)
        with self.assertRaisesRegex(ValueError, "Out-of-order"):
            package.review(self.home, lines[:6] + lines[7:10] + [lines[6]] + lines[10:], self.files, self.env)
        for index in stages:
            for replacement in ([], [lines[index], lines[index]], [lines[index].replace("gore=false", "gore=true")],
                                [lines[index].replace("ragdollified=true", "ragdollified=false")],
                                [lines[index].replace("trauma=false", "trauma=true")]):
                with self.subTest(index=index, replacement=replacement), self.assertRaisesRegex(ValueError, "provider"):
                    package.review(self.home, lines[:index] + replacement + lines[index + 1:], self.files, self.env)
        for first, second in ((1, 3), (3, 4), (7, 8)):
            changed = lines.copy()
            changed[first], changed[second] = changed[second], changed[first]
            with self.subTest(first=first), self.assertRaisesRegex(ValueError, "provider"):
                package.review(self.home, changed, self.files, self.env)
        for bad in ("natoM4=8", "provider=ragdollified", "survival=true"):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "8v8"):
                package.review(self.home, [row.replace(bad, "wrong") for row in lines], self.files, self.env)
        (frames / names[-1]).write_bytes((frames / names[-1]).read_bytes()[:-1])
        with self.assertRaisesRegex(ValueError, "Truncated"):
            package.review(self.home, lines, self.files, self.env)
        (frames / names[-1]).rename(self.home / "unexpected")
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            package.review(self.home, lines, self.files, self.env)

    def test_exactly_one_loaded_inventory_without_gore_commands(self):
        line = ("BA_SOAK_LOADED variant=ragdollified scale=full files={"
                + f"{MAIN}={self.files[MAIN]}, ragdollified.jar={self.files[package.PROVIDER]}, "
                + f"tacz.jar={self.files['tacz.jar']}" + "}")
        package.match_loaded([line], self.files)
        for rows in ([], [line, line], [line.replace("scale=full", "scale=small")],
                     [line.replace("variant=ragdollified", "variant=mods")],
                     [line.replace(self.files[MAIN], "0" * 64)],
                     [line, "BA_PLAYER_COMMAND requested=gore-off"], [line, "BA_PLAYER_EFFECTS stage=live flags={}"]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                package.match_loaded(rows, self.files)


if __name__ == "__main__":
    hosted(os.environ)
    unittest.main()
