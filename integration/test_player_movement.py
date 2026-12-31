"""Hosted checks of evidence association only. Fixtures cannot establish movement."""

import hashlib
from pathlib import Path
from struct import pack
from tempfile import TemporaryDirectory
import unittest
import zlib

from player_movement import PHASES, THIRD_PERSON, review


def chunk(kind, payload):
    return pack(">I", len(payload)) + kind + payload + pack(">I", zlib.crc32(kind + payload))


class MovementEvidence(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name) / "player-movement-base"
        (self.folder / "frames").mkdir(parents=True)
        self.png = (b"\x89PNG\r\n\x1a\n"
                    + chunk(b"IHDR", pack(">IIBBBBB", 1280, 720, 8, 0, 0, 0, 0))
                    + chunk(b"IDAT", zlib.compress(bytes(1281 * 720)))
                    + chunk(b"IEND", b""))
        self.names = []
        self.rows = []
        for i, phase in enumerate(PHASES, 1):
            name = f"move-{i:02d}-{phase.lower()}.png"
            self.names.append(name)
            view = "THIRD_PERSON_BACK" if phase in THIRD_PERSON else "FIRST_PERSON"
            spent = int(i > PHASES.index("SHOT"))
            self.rows.append(f"BA_CLIENT MOVEMENT FRAME file={name} phase={phase} view={view} "
                             f"tick={i} render={i} bullets={spent} rounds={30-spent}\n")
            (self.folder / "frames" / name).write_bytes(self.png)
        self.observed = (f"BA_CLIENT MOVEMENT OBSERVED profile=base frames={len(PHASES)} "
                         "walk=true sprint=true crouch=true aim=true bullets=1 rounds=29 reserve=30 "
                         "released=true restored=true visual=REVIEW_REQUIRED\n")
        self.end = "BA_CLIENT MOVEMENT END profile=base cleaned=true\n"
        self.actions = ("BA_CLIENT MOVEMENT ACTIONS leftDelta=0.0 rightDelta=0.0 opposingRoll=false "
                        "ctrlLow=false ctrlTravel=false cLow=true cTravel=true visual=REVIEW_REQUIRED\n")
        self.text = "".join(self.rows) + self.actions + self.observed + self.end

    def read(self, text, profile="base"):
        (self.folder / "steps.log").write_text(text, encoding="utf-8")
        return review(self.folder, profile)

    def test_profiles_keep_capture_order(self):
        for profile in ("base", "movement"):
            if profile != "base":
                self.folder = self.folder.rename(self.folder.with_name("player-movement-movement"))
            text = self.text.replace("base", profile)
            if profile == "movement":
                with self.assertRaises(ValueError):
                    self.read(text, profile)
                text = text.replace("leftDelta=0.0 rightDelta=0.0", "leftDelta=3.5 rightDelta=-4.5")
                text = text.replace("false", "true")
                with self.assertRaises(ValueError):
                    self.read(text.replace("-4.5", "4.5"), profile)
            frames, actions, native = self.read(text, profile)
            self.assertEqual(actions["ctrlTravel"], str(profile == "movement").lower())
            self.assertEqual(native, "observed")
            self.assertEqual([f["file"] for f in frames], self.names)
            self.assertEqual([f["phase"] for f in frames], PHASES)
            self.assertEqual(frames[0]["sha256"], hashlib.sha256(self.png).hexdigest())

    def test_native_crawl_is_independent(self):
        diagnostic = "BA_CLIENT MOVEMENT INCONCLUSIVE binding=key.tacz.crawl.desc low=true travel=false\n"
        text = self.text.replace("cTravel=true", "cTravel=false")
        with self.assertRaises(ValueError):
            self.read(text)
        text = text.replace(self.observed, diagnostic + self.observed)
        self.assertEqual(self.read(text)[2], "inconclusive")
        for bad in (text.replace("low=true", "low=false"), text.replace(diagnostic, diagnostic * 2),
                    text.replace("cTravel=false", "cTravel=true")):
            with self.assertRaises(ValueError):
                self.read(bad)

    def test_bad_sequence(self):
        frames = "".join(self.rows) + self.actions
        for invalid in (frames + self.observed, frames + self.end, frames + self.end + self.observed,
                        self.text.replace(self.actions, ""), self.text.replace(self.actions, self.actions * 2),
                        self.text.replace("leftDelta=0.0", "leftDelta=nan"),
                        self.text.replace("ctrlTravel=false", "ctrlTravel=true"),
                        self.text.replace(self.names[0], "swap").replace(self.names[1], self.names[0])
                        .replace("swap", self.names[1]),
                        self.text + self.end, self.text + self.rows[0],
                        self.text.replace(self.names[0], self.names[1]), self.text.replace(self.names[0], "../aim.png"),
                        self.text.replace(self.observed, self.observed.replace(f"frames={len(PHASES)}", "frames=1")),
                        self.text.replace("cleaned=true", "cleaned=false"), self.text.replace("restored=true", "restored=false"),
                        self.text.replace("base", "movement", 1), self.text.replace("frames=", "frames=2 frames="),
                        self.text.replace("phase=ADS ", "phase=SHOT "), self.text.replace("tick=2 ", "tick=1 "),
                        self.text.replace("render=2 ", "render=1 "), self.text.replace("rounds=29", "rounds=30", 1),
                        self.text.replace("THIRD_PERSON_BACK", "FIRST_PERSON", 1),
                        self.text + "BA_CLIENT FAIL step=STOPPED", "BA_CLIENT DEATH tick=40\n" + self.text):
            with self.subTest(text=invalid), self.assertRaises(ValueError):
                self.read(invalid)

    def test_originals_must_match(self):
        aim = self.folder / "frames" / self.names[0]
        aim.write_bytes(b"invalid")
        with self.assertRaises(ValueError):
            self.read(self.text)
        aim.rename(self.folder / "frames/stale.png")
        with self.assertRaises(ValueError):
            self.read(self.text)
        aim.write_bytes(self.png)
        with self.assertRaises(ValueError):
            self.read(self.text)


if __name__ == "__main__":
    unittest.main()
