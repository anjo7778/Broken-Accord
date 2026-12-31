"""Hosted frame-index fixtures, independent of Minecraft gameplay acceptance."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from uuid import UUID

from gait import PHASES, POSE_PHASES, review, review_hands, review_routes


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


class HandEvidence(unittest.TestCase):
    def setUp(self):
        self.rotation = "0.1,0.2,0.3/0.4,0.5,0.6"
        self.matrix = "[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]"
        self.actor = str(UUID(int=1))
        self.frames = {}
        self.lines = []
        for phase, age, render, shots in (("WALK", 30, 9, 0), ("CROUCH", 56, 10, 0),
                                          ("FIRE", 5, 11, 1), ("FIRE", 10, 12, 2)):
            saved = render in (9, 12)
            file = f"gait-{render}-{phase}-{age}" if saved else "none"
            info = dict(file=file, render=str(render), phase=phase, age=str(age), uuid=self.actor,
                        held="true", draws="1", bypassed="0")
            if saved:
                self.frames[phase] = [dict(uuid=self.actor, weapon=info.copy())]
            info.update(fired=shots, tickAge=render+100, pose="STANDING", calls=1, step=4,
                        observed="true", sameRot="true", original=self.rotation, draw=self.rotation,
                        hand=self.rotation, matrix=self.matrix)
            self.lines.append("BA_CLIENT RIFLE_HAND " + " ".join(f"{k}={v}" for k, v in info.items()))

    def transition(self):
        rows = []
        for i, (phase, age, count) in enumerate((("CROUCH", 59, 1), ("FIRE", 0, 0), ("FIRE", 6, 2))):
            name = "none" if not i else f"gait-{1000+i}-FIRE-{age}"
            key = (f"file={name} render={20+i} phase={phase} age={age} fired={int(i==2)} "
                   f"uuid={self.actor} calls={count}")
            stats = f"draws={int(bool(count))} bypassed={int(not count)}"
            data = f"step=4 tickAge={300+i} pose=STANDING held=true hand={self.rotation} matrix={self.matrix}"
            rows.append(f"BA_CLIENT RIFLE_HAND {key} {stats} " + (data if count else "step=-1"))
            rows.append(f"BA_CLIENT RIFLE_ROUTE {key} {stats} pre=1 post=1 canceled=0")
            for ordinal in range(1, count + 1):
                sample = data if ordinal == 1 else data.replace("step=4", "step=0")
                rows.append(f"BA_CLIENT RIFLE_CALL {key} ordinal={ordinal} {sample} callers=a.B$C#draw,d.E#run")
        return rows

    def test_routes_keep_separate_draws_and_bypass(self):
        rows = review_routes(self.transition())
        self.assertEqual([len(r["attachments"]) for r in rows], [1, 0, 2])
        self.assertEqual([c["step"] for c in rows[-1]["attachments"]], ["4", "0"])

    def test_broken_routes(self):
        rows = self.transition()
        for i, old, new in ((1, "pre=1", "pre=0"), (1, "age=59", "age=60"),
                            (4, "calls=0", "calls=1"), (6, "canceled=0", "canceled=2"),
                            (6, "draws=1", "draws=0"), (6, "render=22", "render=24"),
                            (7, "step=4", "step=3"), (8, "ordinal=2", "ordinal=1"),
                            (8, self.matrix, "[1]"), (8, "0.1", "NaN"), (8, "fired=1", "fired=0"),
                            (8, "a.B$C#draw,d.E#run", "unknown"), (8, "a.B$C#draw", "bad/path")):
            changed = rows.copy()
            changed[i] = changed[i].replace(old, new)
            with self.subTest(index=i, field=old), self.assertRaises(ValueError):
                review_routes(changed)
        for broken in (rows[:-1], rows + [rows[-1]], rows[3:], rows[:3] + rows[5:]):
            with self.assertRaises(ValueError):
                review_routes(broken)

    def test_match_and_changed_rotation(self):
        self.lines[3] = self.lines[3].replace("hand=0.1", "hand=-0.3").replace("sameRot=true", "sameRot=false")
        extra = review_hands(self.lines, self.frames)
        self.assertEqual([r["fired"] for r in extra], ["0", "1"])
        self.assertEqual(self.frames["FIRE"][0]["hand"]["sameRot"], "false")

    def test_skipped_call_never_proves_rotation(self):
        self.lines[2] = self.lines[2].split("tickAge=")[0] + (
            "tickAge=-1 pose=unobserved calls=0 step=-1 observed=false sameRot=false "
            "original=na draw=na hand=na matrix=na")
        self.assertEqual(review_hands(self.lines, self.frames)[1]["observed"], "false")
        with self.assertRaises(ValueError):
            review_hands([row.replace("observed=false", "observed=true") for row in self.lines], self.frames)

    def test_missing_malformed_and_misattributed_samples(self):
        for old, new in (("step=4", "step=3"), ("calls=1", "calls=2"), ("render=12", "render=11"),
                         ("fired=2", "fired=0"), ("hand=0.1", "hand=NaN"), ("draw=0.1", "draw=-1.0"),
                         (self.matrix, "[1]"), (self.actor, str(UUID(int=2))),
                         ("file=gait", "file=other"), ("age=10", "age=11"), ("held=true", "held=false")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                review_hands(self.lines[:-1] + [self.lines[-1].replace(old, new)], self.frames)
        with self.assertRaises(ValueError):
            review_hands(self.lines[:-1], self.frames)
        with self.assertRaises(ValueError):
            review_hands([row.replace("age=56", "age=53") for row in self.lines], self.frames)


class PoseEvidence(unittest.TestCase):
    def test_provider_sides_and_capture_chain(self):
        for subject, opponent, tickets in (("EDC", "NATO", 30), ("NATO", "EDC", 29)):
            self.make()
            folder = self.folder.rename(self.folder.with_name("gait-ragdollified-" + subject.lower()))
            lines = [f"BA_CLIENT PROVIDER START profile=ragdollified tacz=true gore=false trauma=false "
                     f"performance=false subject={subject} opponent={opponent} match=5 tickets=30"]
            for line in self.text.splitlines():
                if subject == "NATO":
                    for left, right in (("side=NATO", "side=EDC"), ("tacz:m4a1", "tacz:ak47")):
                        line = line.replace(left, "TEMP").replace(right, left).replace("TEMP", right)
                if line.startswith("BA_CLIENT RIFLE_VIEW "):
                    view = dict(f.split("=") for f in line.split()[2:])
                    n = int(view["render"]) // 2
                    line = line.replace("render=" + view["render"], f"render={n}")
                    lines.append(f"BA_CLIENT PROVIDER FRAME file={view['file']} match=5 render={n} ns={n} "
                                 f"tick=80 clientTime=75 side={view['side']} uuid={view['uuid']} id={UUID(view['uuid']).int} "
                                 "x=0 y=1 z=2 camX=1 camY=2 camZ=3 same=true alive=true")
                lines.append(line)
            lines += ["BA_CLIENT GAIT SOURCE count=1 attacker=true direct=EntityKineticBullet projectileOwner=true canceled=false",
                      f"BA_CLIENT PROVIDER END match=5 subject={subject} events=1 owned=true kills=1 otherKills=0 "
                      f"deaths=1 tickets={tickets} replacements=0 tick=81"]
            sample = "\n".join(lines)
            log = folder / "steps.log"
            log.write_text(sample)
            self.assertEqual(review(folder, pose=True)["FIRE"][0]["provider"]["side"], subject)
            for old, new in (("gore=false", "gore=true"), ("END match=5", "END match=6"),
                             ("projectileOwner=true", "projectileOwner=false"), ("camY=2", "camY=nan"),
                             ("owned=true", "owned=false"), ("deaths=1 tickets=", "deaths=1 tickets=9"),
                             ("render=1037", "render=1040"), ("ns=1001", "ns=1000")):
                self.assertIn(old, sample)
                log.write_text(sample.replace(old, new))
                with self.subTest(subject=subject, field=old), self.assertRaises(ValueError):
                    review(folder, pose=True)

    def make(self, rifles=True):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name) / ("gait-rifle" if rifles else "gait-standalone")
        self.folder.mkdir()
        self.log = self.folder / "steps.log"
        mods = str(rifles).lower()
        actor, ally, control = (UUID(int=i) for i in range(1, 4))
        rows = [f"GAIT START mods={mods} uuid={actor} ally={ally} side=EDC ragdoll=false"]
        checks = []
        seq = 1000
        for phase in POSE_PHASES:
            moving = phase in POSE_PHASES[:5]
            live = moving or phase == "FIRE"
            nato = phase in ("NATO", "REDUCED")
            vanilla = phase == "VANILLA"
            side = "NONE" if vanilla else "NATO" if nato else "EDC"
            who = control if vanilla else ally if nato else actor
            count = 7 if moving else 2 if live else 1
            if moving:
                rows.append(f"GAIT TRAVEL phase={phase} blocks=10 shots=0 arrows=0")
            for i in range(count):
                age = i + 12
                name = f"gait-{seq}-{phase}-{age}"
                skip = moving and i == 6
                draw = not skip and not vanilla
                held = draw and rifles
                item = ("tacz:m4a1" if nato else "tacz:ak47") if rifles else "minecraft:bow"
                if not draw:
                    item = "minecraft:crossbow" if vanilla else "unobserved"
                rows.append(f"RIFLE_VIEW file={name} render={seq*2} phase={phase} age={age} side={side} uuid={who} "
                            f"item={item} progress={'0.0' if held else 'na'} reduced={str(phase == 'REDUCED').lower()} "
                            f"livePhase={str(live).lower()} clientAlive=true "
                            f"held={str(held).lower()} paired={str(draw).lower()} draws={int(draw)} "
                            f"bypassed={int(skip)} vanilla={int(vanilla)} bad=0")
                rows.append(f"GAIT FRAME file={name} uuid={who} same=true elapsedMs={i*33}")
                (self.folder / (name + ".png")).write_bytes(
                    bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"))
                seq += 1
            pairs = 6 if moving else 2 if live else 0
            checks.extend([
                f"GAIT RESULT phase={phase} frames={count} spanMs={(count-1)*33} applied={pairs} restored={pairs} "
                f"bad=0 vanilla={int(vanilla)} travel=10 changed=6 sprint=6 crouch=6 sink=3",
                f"GAIT TRACE phase={phase} pre=7 post=7 present={count} movingApplied={pairs}",
                f"RIFLE_CHECK phase={phase} paired={pairs} armed={pairs if rifles else 0} unrelated={int(vanilla)} bad=0"
            ])
        rows.append(f"GAIT STOP kills=1 control={control} cleaned=true")
        rows.extend(checks)
        rows.extend([f"RIFLE_CHECK PASS frames={seq-1000} restored=true",
                     f"GAIT PASS mods={mods} cleaned=true ragdoll=false"])
        self.text = "".join("BA_CLIENT " + row + "\n" for row in rows)
        self.log.write_text(self.text)

    def test_both_sides_skips_and_death_excluded_from_live_totals(self):
        for rifles in (False, True):
            self.make(rifles)
            result = review(self.folder, pose=True)
            self.assertEqual(result["NATO"][-1]["weapon"]["bypassed"], "1")
            self.assertEqual(result["DEATH"][0]["weapon"]["held"], str(rifles).lower())
            self.assertEqual(result["REDUCED"][0]["weapon"]["reduced"], "true")
            with self.assertRaises(ValueError):
                review(self.folder)

    def test_post_roster_death_requires_the_same_dead_actor_and_no_pose(self):
        self.make()
        rows = self.text.splitlines()
        i = next(i for i, s in enumerate(rows) if "RIFLE_VIEW" in s and "phase=DEATH " in s)
        dead = rows[i].split("item=")[0] + (
            "item=tacz:modern_kinetic_gun progress=na reduced=false livePhase=false clientAlive=false "
            "held=false paired=false draws=0 bypassed=0 vanilla=1 bad=0")
        rows[i] = dead
        valid = "\n".join(rows)
        self.log.write_text(valid)
        result = review(self.folder, pose=True)
        self.assertEqual(result["DEATH"][0]["weapon"]["vanilla"], "1")
        for old, new in (("clientAlive=false", "clientAlive=true"), ("progress=na", "progress=0.0"),
                         ("draws=0", "draws=1"), ("bypassed=0", "bypassed=1"), ("held=false", "held=true"),
                         ("paired=false", "paired=true"), ("livePhase=false", "livePhase=true"),
                         (str(UUID(int=1)), str(UUID(int=3))), ("tacz:modern_kinetic_gun", "unobserved")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.log.write_text(valid.replace(dead, dead.replace(old, new)))
                review(self.folder, pose=True)
        for changed in (valid.replace(rows[i+1], rows[i+1].replace("same=true", "same=false")),
                        valid.replace("DEATH paired=0 armed=0 unrelated=0", "DEATH paired=0 armed=0 unrelated=1"),
                        valid.replace("VANILLA paired=0 armed=0 unrelated=1", "VANILLA paired=0 armed=0 unrelated=0"),
                        valid.replace("bypassed=1 vanilla=0", "bypassed=0 vanilla=1", 1)):
            with self.assertRaises(ValueError):
                self.log.write_text(changed)
                review(self.folder, pose=True)

    def test_broken_draw_links_and_insufficient_evidence(self):
        self.make()
        for old, new in (("render=2002", "render=2000"), ("phase=NATO age=12", "phase=NATO age=13"),
                         ("side=NATO", "side=EDC"), ("tacz:m4a1", "tacz:ak47"), ("reduced=true", "reduced=false"),
                         ("livePhase=false", "livePhase=true"), ("clientAlive=true", "clientAlive=false"),
                         ("progress=0.0", "progress=nan"), ("held=true", "held=false"), ("bad=0", "bad=1"),
                         ("bypassed=1", "bypassed=0 draws=1"), ("draws=1", "draws=2"),
                         ("RIFLE_VIEW file=", "OTHER file="), ("RIFLE_CHECK PASS", "OTHER PASS"),
                         ("armed=6", "armed=5"), ("DEATH paired=0", "DEATH paired=1"),
                         ("unrelated=1", "unrelated=0"), ("sink=3", "sink=0"),
                         ("restored=true", "restored=false")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                changed = self.text.replace(old, new, -1 if old == "sink=3" else 1)
                self.assertNotEqual(changed, self.text)
                self.log.write_text(changed)
                review(self.folder, pose=True)


if __name__ == "__main__":
    unittest.main()
