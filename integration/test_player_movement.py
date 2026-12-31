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
            travel = " serverTravel=0.95 clientTravel=1.05" if phase == "TACZ_WALK" else ""
            self.rows.append(f"BA_CLIENT MOVEMENT FRAME file={name} phase={phase} view={view} "
                             f"tick={i*80} render={i} bullets={spent} rounds={30-spent}{travel}\n")
            (self.folder / "frames" / name).write_bytes(self.png)
        self.observed = (f"BA_CLIENT MOVEMENT OBSERVED profile=base frames={len(PHASES)} "
                         "walk=true sprint=true crouch=true aim=true bullets=1 rounds=29 reserve=30 "
                         "released=true restored=true visual=REVIEW_REQUIRED\n")
        self.end = "BA_CLIENT MOVEMENT END profile=base cleaned=true\n"
        self.actions = ("BA_CLIENT MOVEMENT ACTIONS leftDelta=0.0 rightDelta=0.0 opposingRoll=false "
                        "ctrlLow=false ctrlTravel=false cLow=true cTravel=true visual=REVIEW_REQUIRED\n")
        self.defaults = "BA_CLIENT MOVEMENT C_BINDINGS keys=[key.saveToolbarActivator, key.tacz.crawl.desc]\n"
        self.effective = "BA_CLIENT MOVEMENT C_EFFECTIVE keys=[key.tacz.crawl.desc]\n"
        self.binding = self.defaults + self.effective
        self.first = self.trial("first", 480, 500, 520, 540)
        self.second = self.trial("second", 2160, 2240, 2320, 2480)
        self.rows[5] += self.first
        self.rows[30] += self.second
        self.text = self.binding + "".join(self.rows) + self.actions + self.observed + self.end

    @staticmethod
    def trial(order, start, settled, moved, end, upright=False):
        result = "unsupported" if upright else "observed"
        walk = 0 if upright else moved - settled
        standing = end - start if upright else 5
        return (f"BA_CLIENT MOVEMENT NATIVE_C order={order} result={result} binding=key.tacz.crawl.desc "
                f"key=key.keyboard.c glfw=true start={start} settled={settled} moved={moved} end={end} "
                f"renders=18 held=35 mapped=30 presses=1 releases=1 lowTicks={0 if upright else walk+10} "
                f"standingTicks={standing} walkLowTicks={walk} serverTravel=0.95 clientTravel=1.05 released=true\n")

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

    def test_default_and_effective_c_mappings(self):
        for bad in (self.defaults, self.effective, self.effective + self.defaults,
                    self.binding + self.effective, self.defaults + self.binding,
                    self.binding.replace("key.saveToolbarActivator, ", ""),
                    self.binding.replace("key.saveToolbarActivator", "unknown"),
                    self.binding.replace("C_EFFECTIVE keys=[", "C_EFFECTIVE keys=[key.saveToolbarActivator, ")):
            with self.subTest(binding=bad), self.assertRaises(ValueError):
                self.read(self.text.replace(self.binding, bad))

    def test_native_delivery_and_order(self):
        absent = "BA_CLIENT MOVEMENT UNSUPPORTED binding=key.tacz_lean_crawl.prone reason=absent\n"
        self.assertEqual(self.read(absent + self.text)[2], "observed")
        for old, new in ((self.binding, ""), ("keys=[key.tacz.crawl.desc]", "keys=[other]"),
                         (self.first, ""), (self.second, self.second * 2), ("order=first", "order=second"),
                         ("start=480", "start=481"), ("end=540", "end=560"), ("settled=2240", "settled=2241"),
                         ("moved=520", "moved=500"), ("key.keyboard.c", "key.keyboard.d"),
                         ("glfw=true", "glfw=false"), ("released=true", "released=false"),
                         ("presses=1", "presses=2"), ("releases=1", "releases=0"),
                         ("renders=18", "renders=2"), ("held=35", "held=29"), ("mapped=30", "mapped=36"),
                         ("serverTravel=0.95", "serverTravel=nan"), ("clientTravel=1.05", "clientTravel=0.12"),
                         ("walkLowTicks=20", "walkLowTicks=19"), ("lowTicks=30", "lowTicks=61"),
                         ("result=observed", "result=inconclusive"), ("cTravel=true", "cTravel=false"),
                         (self.second, self.second.replace("serverTravel=0.95", "serverTravel=0.96"))):
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.read(self.text.replace(old, new, 1))

    def test_unsupported_requires_two_upright_trials_on_movement(self):
        diagnostic = "BA_CLIENT MOVEMENT UNSUPPORTED binding=key.tacz.crawl.desc low=false travel=false trials=2\n"
        first = self.trial("first", 480, 500, 520, 540, True)
        second = self.trial("second", 2160, 2240, 2320, 2480, True)
        text = self.text.replace(self.first, first).replace(self.second, second)
        text = text.replace("cLow=true cTravel=true", "cLow=false cTravel=false")
        text = text.replace(self.observed, diagnostic + self.observed)
        with self.assertRaises(ValueError):
            self.read(text)
        self.folder = self.folder.rename(self.folder.with_name("player-movement-movement"))
        text = text.replace("base", "movement").replace("leftDelta=0.0 rightDelta=0.0", "leftDelta=4 rightDelta=-4")
        text = text.replace("opposingRoll=false ctrlLow=false ctrlTravel=false",
                            "opposingRoll=true ctrlLow=true ctrlTravel=true")
        self.assertEqual(self.read(text.replace("mapped=30", "mapped=0"), "movement")[2], "unsupported")
        for bad in (text.replace(first, self.first), text.replace("standingTicks=60", "standingTicks=59"),
                    text.replace("lowTicks=0", "lowTicks=1"), text.replace(diagnostic, ""),
                    text.replace("UNSUPPORTED", "INCONCLUSIVE"), text.replace(diagnostic, diagnostic * 2),
                    text.replace("trials=2", "trials=1"), text.replace("cLow=false", "cLow=true")):
            with self.assertRaises(ValueError):
                self.read(bad, "movement")

    def test_bad_sequence(self):
        frames = self.binding + "".join(self.rows) + self.actions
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
                        self.text.replace("phase=ADS ", "phase=SHOT "), self.text.replace("tick=160 ", "tick=80 "),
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
