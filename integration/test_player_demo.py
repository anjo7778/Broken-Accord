"""Synthetic log fixtures for the hosted evidence checker, never gameplay evidence."""

import json
from pathlib import Path
import tempfile
import unittest

from integration.player_demo import review
from soak.validate import MAIN, PINS


class DemoReview(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.env = dict(GITHUB_SHA="b" * 40, GITHUB_RUN_ID="27", GITHUB_RUN_ATTEMPT="2")
        record = self.root / "evidence-main-2"
        record.mkdir()
        self.record = record / "integration.json"
        self.record.write_text(json.dumps(dict(self.env, suite="main", passed=True, suite_exit=0,
                                               start_scale="full", packaged={MAIN: "a" * 64})))
        files = ", ".join(f"{k}={v}" for k, v in sorted({MAIN: "a" * 64, **PINS}.items()))
        self.frames = self.root / "frames"
        self.frames.mkdir()
        for name in ("setup.png", "deploy.png", "hud.png"):
            (self.frames / name).write_bytes(b"fixture")
        actor = "id=15 uuid=fd3c4833-5dc6-47c0-a66f-39362267a982"
        self.rows = ["BA_SOAK_LOADED variant=mods scale=full files={" + files + "}",
                     "BA_PLAYER_EFFECTS stage=before flags={}", "BA_PLAYER_EFFECTS stage=live flags={}",
                     f"BA_PLAYER_DEATH tick=62 {actor} side=NATO shooter=17 from=EDC source=tacz:bullet",
                     "BA_PLAYER_EFFECTS stage=end flags={}"]
        for i, ms in enumerate((-40, 0, 90, 190, 310, 500, 760, 1100, 1550, 2150, 3100)):
            name = f"body1-{i:02d}-321-250.png"
            (self.frames / name).write_bytes(b"fixture")
            self.rows.append(f"BA_PLAYER_FRAME file={name} {actor} depth=15 deathTick=62 tick={62 + ms // 50}"
                             f" ms={ms} present={str(ms < 1100).lower()}")
        self.rows.append("BA_PLAYER_SERIES selected=1 complete=1")

    def inspect(self):
        (self.root / "steps.log").write_text("\n".join(self.rows))
        return review(self.root, self.root, self.env)

    def test_complete_series_requires_review(self):
        report = self.inspect()
        self.assertTrue(report["series"][1]["complete"])
        self.assertEqual(len(report["sha256"]), 14)
        self.assertEqual(report["visualReview"], "pending")
        self.assertEqual(report["effectsReview"], "pending")

    def test_wrong_attempt(self):
        self.env["GITHUB_RUN_ID"] = "28"
        with self.assertRaisesRegex(ValueError, "GITHUB_RUN_ID"):
            self.inspect()

    def test_wrong_jar(self):
        self.rows[0] = self.rows[0].replace("a" * 64, "c" * 64)
        with self.assertRaisesRegex(ValueError, "loaded jar mismatch"):
            self.inspect()

    def test_different_actor(self):
        self.rows[6] = self.rows[6].replace("id=15 ", "id=10 ")
        with self.assertRaisesRegex(ValueError, "unmatched casualty"):
            self.inspect()

    def test_missing_original(self):
        (self.frames / "body1-03-321-250.png").unlink()
        with self.assertRaisesRegex(ValueError, "missing originals"):
            self.inspect()

    def test_still_present(self):
        self.rows = [s.replace("present=false", "present=true") for s in self.rows]
        with self.assertRaisesRegex(ValueError, "no verified removal"):
            self.inspect()

    def test_short_window(self):
        self.rows[-2] = self.rows[-2].replace("ms=3100", "ms=3099")
        with self.assertRaisesRegex(ValueError, "short post-death window"):
            self.inspect()
