"""Hosted frame-index fixtures, independent of Minecraft gameplay acceptance."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from uuid import UUID

from gait import PHASES, review


class GaitEvidence(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / "gait-mods"
        self.folder.mkdir()
        self.log = self.folder / "steps.log"
        self.actor, ally, self.control = (UUID(int=i) for i in range(1, 4))
        rows = [f"START mods=true uuid={self.actor} ally={ally} side=EDC ragdoll=true"]
        seq = 1000
        for phase in PHASES:
            moving = phase in PHASES[:3]
            count = 6 if moving else 1
            if moving:
                rows.append(f"TRAVEL phase={phase} blocks=6 shots=0 arrows=0")
            actor = self.control if phase == "VANILLA" else self.actor
            for age in range(count):
                name = f"gait-{seq}-{phase}-{age}"
                rows.append(f"FRAME file={name} uuid={actor} same=true elapsedMs={age*33}")
                # Only the PNG header is consumed by the indexer. The launcher decodes previews.
                (self.folder / (name + ".png")).write_bytes(
                    bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"))
                seq += 1
            applied = 6 if moving else 0
            rows.append(f"RESULT phase={phase} frames={count} spanMs={(count-1)*33} bad=0 "
                        f"applied={applied} restored={applied} vanilla={int(phase == 'VANILLA')}")
            rows.append(f"TRACE phase={phase} present={count} movingApplied={applied} post={count}")
        rows += [f"STOP kills=1 control={self.control} cleaned=true", "PASS mods=true cleaned=true ragdoll=true"]
        self.text = "".join("BA_CLIENT GAIT " + row + "\n" for row in rows)
        self.log.write_text(self.text)

    def test_index(self):
        frames = review(self.folder)
        self.assertEqual(str(self.control), frames["VANILLA"][0]["uuid"])
        self.assertEqual(len(frames["WALK"][0]["sha256"]), 64)

    def test_isolated_profiles(self):
        folder = self.folder
        for variant, armed in (("rifle", "true"), ("standalone", "false")):
            with self.subTest(variant=variant):
                folder = folder.rename(folder.with_name("gait-" + variant))
                log = folder / "steps.log"
                expected = self.text.replace("ragdoll=true", "ragdoll=false").replace("mods=true", "mods=" + armed)
                log.write_text(expected)
                self.assertEqual(len(review(folder)["WALK"]), 6)
                for invalid in (self.text, expected.replace(" ragdoll=false", "", 1),
                                expected.replace("PASS mods=" + armed, "PASS mods=" + ("false" if armed == "true" else "true")),
                                expected.replace("cleaned=true ragdoll=false", "cleaned=true ragdoll=true")):
                    with self.assertRaisesRegex(ValueError, "loaded mod set"):
                        log.write_text(invalid)
                        review(folder)

    def test_fresh_requires_both_config_observations(self):
        start = ("BA_CLIENT GAIT CONFIG phase=start variant=fresh stored=always "
                 "enabled=true physics=true pillager=true\n")
        stop = start.replace("phase=start", "phase=stop")
        sample = start + self.text.replace("BA_CLIENT GAIT PASS", stop + "BA_CLIENT GAIT PASS")
        self.log.write_text(sample)
        with self.assertRaisesRegex(ValueError, "configuration on control"):
            review(self.folder)
        folder = self.folder.rename(self.folder.with_name("gait-fresh"))
        log = folder / "steps.log"
        self.assertEqual(len(review(folder)["CROUCH"]), 6)
        for invalid in (self.text, start + sample, sample.replace(stop, ""), sample + stop,
                        stop + self.text.replace("BA_CLIENT GAIT PASS", start + "BA_CLIENT GAIT PASS"),
                        start + stop + self.text, sample.replace("stored=always", "stored=auto", 1),
                        sample.replace("variant=fresh", "variant=mods"),
                        sample.replace("phase=stop", "phase=start"),
                        sample.replace("enabled=true", "enabled=false"),
                        sample.replace("physics=true", "physics=false"),
                        sample.replace("pillager=true", "pillager=false"),
                        sample.replace("mods=true", "mods=false", 1),
                        sample.replace("cleaned=true ragdoll=true", "cleaned=true ragdoll=false")):
            with self.subTest(config=invalid[:120]), self.assertRaises(ValueError):
                log.write_text(invalid)
                review(folder)

    def test_stale_or_reordered(self):
        for old, new in (("gait-1001-", "gait-1000-"), ("elapsedMs=33", "elapsedMs=90"),
                         (f"uuid={self.control}", f"uuid={self.actor}"), ("restored=6", "restored=5"),
                         ("TRACE phase=FIRE", "TRACE phase=WALK"), ("movingApplied=6", "movingApplied=0")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.log.write_text(self.text.replace(old, new, 1))
                review(self.folder)

    def test_missing_and_untracked(self):
        original = self.folder / "gait-1000-WALK-0.png"
        extra = self.folder / "gait-999-WALK-0.png"
        extra.write_bytes(original.read_bytes())
        with self.assertRaisesRegex(ValueError, "extra originals"):
            review(self.folder)
        original.unlink()
        with self.assertRaisesRegex(ValueError, "missing original"):
            review(self.folder)


if __name__ == "__main__":
    unittest.main()
