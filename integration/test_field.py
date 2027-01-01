"""Hosted parser fixtures only. These do not establish a visible fall or expiry."""
import unittest
from uuid import UUID

from field import read
from verify import hosted


def trace(viewer):
    kits = {"NATO": "tacz:m4a1", "EDC": "tacz:ak47"}
    victim, delay, tickets = ("EDC", 140, 30) if viewer == "NATO" else ("NATO", 80, 29)
    owner, target, ally, fresh = (str(UUID(int=n)) for n in range(1, 5))
    due = 40 + delay
    rows = [
        f"START viewer={viewer} victim={victim} match=7 owner={owner} kit={kits[viewer]} tickets=30 "
        "x=0 y=0 z=0 tacz=true ragdollified=true gore=false trauma=false performance=false",
        f"LANE victim={target} id=15 item={kits[victim]} ally={ally} allyId=16 allyItem={kits[viewer]} distance=15 tick=110",
    ]
    frames = 0

    def frame(tick, shots):
        nonlocal frames
        frames += 1
        age = max(-1, tick - 140)
        present = "true" if age < 20 else "false"
        new = tick >= 140 + delay
        rows.append(
            f"FRAME file=field-{frames:04}.png render={70 + frames} ns={frames * 33000000} match=7 "
            f"tick={tick} battle={tick - 100} clientTime={tick} dead={age} shots={shots} "
            f"tickets={30 if age < 0 else tickets} viewer={viewer} kit={kits[viewer]} camera=first hud=true "
            f"x=0 y=1 z=0 yaw=90 pitch=0 id=15 uuid={target} sx=16 sy=0 sz=0 "
            f"present={present} live={'true' if age < 0 else 'false'} ally=true "
            f"fresh={fresh if new else 'none'} freshId={17 if new else -1} "
            f"freshLive={'true' if new else 'false'} freshItem={kits[victim] if new else 'none'}")

    for tick in range(110, 122):
        frame(tick, 0)
    rows.append(f"OUTGOING tick=122 victim={target} target={ally}")
    for tick in (122, 122, 123):
        frame(tick, 1)
    rows += [
        f"DEATH match=7 tick=140 victim={target} attacker={ally} direct=EntityKineticBullet id=42 "
        "ownerMatch=true canceled=false owned=true events=1",
        f"CREDIT match=7 tick=140 battle=40 due={due} kills=1 otherKills=0 deaths=1 hits=1 tickets={tickets} shots=2",
    ]
    frame(140, 2)
    frame(160, 2)
    rows.append(f"RETURN match=7 tick={100 + due} battle={due} due={due} side={victim} uuid={fresh} "
                f"id=17 item={kits[victim]} x=30 y=0 z=0 originalGone=true")
    frame(100 + due, 2)
    frame(780, 2)
    rows += [
        "STOP match=7 tick=781 dead=641 shots=2 playerDeaths=0 replacements=1 soldiers=0 arrows=0 reset=true",
        f"PASS viewer={viewer} frames={frames} armed=12 live=3 absent=3 replacement=2 cleaned=true expiry=review",
    ]
    return "".join("BA_CLIENT FIELD " + row + "\n" for row in rows)


class FieldEvidence(unittest.TestCase):
    def test_both_viewers_and_repeated_server_ticks(self):
        for viewer, due in (("NATO", "180"), ("EDC", "120")):
            with self.subTest(viewer=viewer):
                events, frames = read(trace(viewer).splitlines(), viewer)
                self.assertEqual(events["RETURN"]["battle"], due)
                self.assertEqual(frames[-1]["dead"], "640")
                self.assertEqual(events["PASS"]["expiry"], "review")

    def test_reject_invalid_attribution_timing_and_camera(self):
        original = trace("EDC")
        for before, after in (
            ("gore=false", "gore=true"), ("ownerMatch=true", "ownerMatch=false"),
            ("canceled=false", "canceled=true"), ("EntityKineticBullet", "genericKill"),
            ("allyId=16", "allyId=15"), (f"attacker={UUID(int=3)}", f"attacker={UUID(int=1)}"),
            (f"uuid={UUID(int=4)}", f"uuid={UUID(int=2)}"),
            ("tickets=29 shots=2", "tickets=30 shots=2"), ("tick=220 battle=120", "tick=219 battle=120"),
            ("originalGone=true", "originalGone=false"), ("freshId=17", "freshId=15"),
            ("shots=2 playerDeaths=0", "shots=3 playerDeaths=0"), ("reset=true", "reset=false"),
            ("hud=true", "hud=false"), ("camera=first", "camera=third"), ("pitch=0", "pitch=NaN"),
            ("render=72", "render=71"), ("ns=66000000", "ns=33000000"),
            ("field-0002.png", "field-0001.png"), ("dead=640", "dead=639"),
            ("armed=12", "armed=11"), ("live=3", "live=2"), ("absent=3", "absent=2"),
            ("replacement=2", "replacement=1"), ("viewer=EDC", "viewer=EDC viewer=EDC"),
        ):
            with self.subTest(change=after):
                self.assertIn(before, original)
                with self.assertRaises(ValueError):
                    read(original.replace(before, after, 1).splitlines(), "EDC")

    def test_missing_duplicate_and_reordered_credit(self):
        rows = trace("NATO").splitlines()
        index = next(i for i, row in enumerate(rows) if " CREDIT " in row)
        for changed in (rows[:index] + rows[index + 1:], rows[:index + 1] + rows[index:],
                        rows[:index - 1] + [rows[index], rows[index - 1]] + rows[index + 1:]):
            with self.assertRaisesRegex(ValueError, "duplicate field event|field order"):
                read(changed, "NATO")


if __name__ == "__main__":
    hosted()
    unittest.main()
