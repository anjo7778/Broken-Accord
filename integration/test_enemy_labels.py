"""Synthetic marker fixtures for the Actions reader only. No rendering claims."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from uuid import UUID

from enemy_labels import PASSAGE, PREFIX, RENDERER, review, trace
from verify import hosted


def fixture(role, replacement=6):
    owner, enemy, ally, ordinary, projectile = (str(UUID(int=i)) for i in range(1, 6))
    playing = role != "SPECTATE"
    target, friendly = ("NATO", "EDC") if role == "EDC" else ("EDC", "NATO")
    subjects = [(enemy, 2, target), (ally, 3, friendly), (ordinary, 4, "NONE")]
    rows, names = [], []

    def emit(kind, body):
        rows.append(f"{PREFIX}{kind} role={role} {body}".rstrip())

    def capture(tag, life, pose=None):
        n = len(names) + 1
        name = f"{role}-{n}-{tag}.png"
        names.append(name)
        key = f"file={name} serial={n}"
        sample = "null"
        viewer = 1 if life == 1 else replacement
        if pose is not None:
            sample = f"Sample[match=1, tick={n}, dimension=minecraft:overworld, life={life}, pose={pose}, "
            for keyname, (uuid, ident, side) in zip(("viewer", "opponent", "friend", "control"),
                                                    [(owner, viewer, role)] + subjects):
                sample += f"{keyname}=Actor[uuid={uuid}, id={ident}, side={side}, feet=(0, 0, 0)], "
            sample += "wall=[]]"
        emit("FRAME", f"serial={n} file={name} tag={tag} elapsedNs={100 * n} "
                      f"hud={str(pose is not None).lower()} sample={sample}")
        if pose is None:
            return
        ray = "STONE@1, 2, 3/(1, 2, 3)" if pose in ("COVER", "HOLD", "RETURN") else "CLEAR"
        for uuid, ident, side in subjects:
            action = "DEPTH_ONLY" if playing and uuid == enemy else "VANILLA"
            rows.append(f"{PREFIX}CALL {key} Call[viewer={owner}, viewerId={viewer}, viewing={role}, "
                        f"uuid={uuid}, id={ident}, subject={side}, feet=(0, 0, 0), camera=(1, 2, 3), "
                        f"anchor=(0, 2, 0), partial=0.3, renderer={RENDERER}, outcome={action}, "
                        f"text={target if uuid == ordinary else side}, x0={100*ident}, y0=5, "
                        f"x1={100*ident+20}, y1=25, rays=[{', '.join([ray]*7)}]]")
        for uuid, _, _ in subjects:
            rows.append(f"{PREFIX}PIXELS {key} uuid={uuid} contrast4=0 contrast16=0 peak=0 x=-1 y=-1")

    emit("START", f"owner={owner} gait=false skins=false tacz=true activeragdoll=true")
    emit("SETUP", "match=1 wall=25 staged=true bots=1")
    for life in range(1, 3 if playing else 2):
        for tag in PASSAGE:
            pose = tag.split("-")[0]
            if tag not in ("ENTER", "ENTER-EDGE2", "EXIT", "EXIT-EDGE2"):
                emit("STAGE", f"pose={pose} viewer={owner} life={life}")
            capture(f"L{life}-{tag}", life, pose)
        if playing and life == 1:
            emit("STAGE", f"pose=COMBAT viewer={owner} life=1")
            emit("DEATH", f"owner={owner} shooter={enemy} projectile={projectile} tick=13")
            capture("DEATH", 1)
            emit("REJOIN", f"tick=15 uuid={owner} id={replacement} sameOwner=true newBody=true")
            capture("RETURN-1", 2)
            capture("RETURN-2", 2, "RETURN")
            emit("RETURN_VERIFIED", f"serial={len(names)} frames=2 visualReview=pending")
            capture("REACQUIRE-3", 2)
    emit("RESTORE", "cells=25 controlRemoved=true")
    emit("SUMMARY", f"RoundSummary[matchId=1, winner=NONE, natoDeployed=1, edcDeployed=1, "
         f"playerDeaths={int(playing)}, playerCombatDeaths={int(playing)}, remainingSoldiers=0, remainingArrows=0, "
         f"soldierFallbacks=0, arrowsFired=0, rifleShots={int(playing)}, targetingFailures=0]")
    emit("OBSERVED", f"accepted={12 if playing else 6} files={len(names)} visualReview=pending")
    emit("CLOSED", "verified=true complete=true")
    emit("SERVER_STOPPED", "")
    return "\n".join(rows), names


class LabelChecks(unittest.TestCase):
    def test_roles(self):
        for role in ("NATO", "EDC", "SPECTATE"):
            report = trace(fixture(role)[0].splitlines(), role)
            self.assertEqual(report["visualReview"], "pending")
            self.assertEqual(len(report["frames"]), 10 if role == "SPECTATE" else 24)

    def test_rifle_profile(self):
        for role in ("NATO", "EDC", "SPECTATE"):
            both = fixture(role)[0]
            rifle = both.replace("activeragdoll=true", "activeragdoll=false")
            trace(rifle.splitlines(), role, rifle_only=True)
            with self.assertRaises(ValueError):
                trace(rifle.splitlines(), role)
            with self.assertRaises(ValueError):
                trace(both.splitlines(), role, rifle_only=True)
            with self.assertRaises(ValueError):
                trace(rifle.replace("tacz=true", "tacz=false").splitlines(), role, rifle_only=True)

    def test_provider_trace(self):
        for role in ("NATO", "EDC", "SPECTATE"):
            gore = fixture(role)[0]
            rifle = gore.replace("activeragdoll=true", "activeragdoll=false")
            armed = rifle.replace("activeragdoll=false", "activeragdoll=false ragdollified=true")
            trace(armed.splitlines(), role, provider=True)
            for bad in (gore, rifle, armed.replace("activeragdoll=false", "activeragdoll=true"),
                        armed.replace("ragdollified=true", "ragdollified=false"),
                        armed.replace("ragdollified=true", "ragdollified=true ragdollified=true"),
                        armed.replace("tacz=true", "tacz=false"), armed.replace("tacz=true ", ""),
                        armed.replace("gait=false", "gait=true"), armed.replace("skins=false", "skins=true")):
                with self.subTest(role=role), self.assertRaises(ValueError):
                    trace(bad.splitlines(), role, provider=True)
            for args in ({}, {"rifle_only": True}, {"provider": True, "rifle_only": True}):
                with self.assertRaises(ValueError):
                    trace(armed.splitlines(), role, **args)

    def test_reject_mixed_evidence(self):
        original, _ = fixture("NATO")
        for old, new in (("outcome=DEPTH_ONLY", "outcome=VANILLA"),
                         ("outcome=VANILLA", "outcome=DEPTH_ONLY"),
                         ("viewerId=1", "viewerId=2"), ("contrast16=0", "contrast16=1"),
                         ("STONE@", "OTHER@"), ("CLEAR", "OTHER@"), ("x1=220", "x1=320"),
                         ("frames=2 visualReview", "frames=1 visualReview"),
                         ("tag=RETURN-1", "tag=RETURN-2"), ("cells=25", "cells=24"),
                         ("remainingArrows=0", "remainingArrows=1"), ("complete=true", "complete=false"),
                         ("subject=NONE", "subject=EDC"), ("serial=1 uuid=", "serial=3 uuid=")):
            with self.subTest(change=new):
                self.assertIn(old, original)
                with self.assertRaises(ValueError):
                    trace(original.replace(old, new, 1).splitlines(), "NATO")

    def test_pending_return_actor(self):
        for role, replacement in (("NATO", 6), ("EDC", 6), ("NATO", 1), ("EDC", 1)):
            body, names = fixture(role, replacement)
            lines = body.splitlines()
            start = f"file={names[0]} serial=1"
            for tag in ("RETURN-1", "REACQUIRE-3"):
                index = next(i for i, line in enumerate(lines) if f" tag={tag} " in line)
                serial, name = next((n, f) for n, f in enumerate(names, 1) if f.endswith(f"-{tag}.png"))
                key = f"file={name} serial={serial}"
                call, pixels = [next(row for row in lines if row.startswith(f"{PREFIX}{kind} {start} "))
                                for kind in ("CALL", "PIXELS")]
                call, pixels = call.replace(start, key), pixels.replace(start, key)
                call = call.replace(f"viewerId=1, viewing={role}", f"viewerId={replacement}, viewing=NONE")
                before, after = lines[:index + 1], lines[index + 1:]
                trace(before + [call, pixels] + after, role)
                for old, new, reason in (("DEPTH_ONLY", "VANILLA", "vanilla opponent draw"),
                                         (f"viewerId={replacement},", "viewerId=99,", "stale return viewer"),
                                         ("id=2,", "id=99,", "stale return actor")):
                    with self.subTest(role=role, tag=tag, replacement=replacement, change=new):
                        self.assertIn(old, call)
                        with self.assertRaisesRegex(ValueError, reason):
                            trace(before + [call.replace(old, new), pixels] + after, role)

    def test_originals_and_attempt(self):
        body, names = fixture("SPECTATE")
        body = body.replace("activeragdoll=true", "activeragdoll=false ragdollified=true")
        env = dict(GITHUB_SHA="a"*40, GITHUB_RUN_ID="34", GITHUB_RUN_ATTEMPT="1",
                   GITHUB_REF="refs/heads/test/client-hud-enemy-labels-cc9fe22-provider1",
                   GITHUB_REPOSITORY="anjo7778/Broken-Accord", GITHUB_EVENT_NAME="push")
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            originals = folder / "frames"
            originals.mkdir()
            for name in names:
                (originals / name).write_bytes(bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0")
                                              + name.encode() + bytes.fromhex("0000000049454e44ae426082"))
            (folder / "steps.log").write_text(
                f"BA_LABEL_JOB role=SPECTATE sha={env['GITHUB_SHA']} run=34 attempt=1\n{body}\n"
                "BA_LABEL_LAUNCH oom=0 errors=0\nBA_LABEL_EXIT role=SPECTATE code=0 frames=10\n")
            report = review(folder, "SPECTATE", env)
            self.assertEqual(len(report["frames"][0]["sha256"]), 64)
            self.assertEqual(report["profile"], "tacz-ragdollified")
            for key in ("GITHUB_REF", "GITHUB_REPOSITORY", "GITHUB_EVENT_NAME"):
                with self.assertRaisesRegex(ValueError, "provider push"):
                    review(folder, "SPECTATE", {**env, key: "unrelated"})
            with self.assertRaisesRegex(ValueError, "attempt"):
                review(folder, "SPECTATE", {**env, "GITHUB_RUN_ATTEMPT": "2"})
            (originals / names[0]).rename(folder / "outside")
            with self.assertRaisesRegex(ValueError, "originals"):
                review(folder, "SPECTATE", env)


if __name__ == "__main__":
    hosted()
    unittest.main()
