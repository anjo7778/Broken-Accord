"""Hosted negative cases for the field gear index."""
import unittest

from field import read
from field_gear import join
from test_field import trace
from verify import hosted


def fixture(viewer):
    events, frames = read(trace(viewer).splitlines(), viewer)
    lane = events["LANE"]
    identity = f"match=7 uuid={lane['victim']} id=15"
    weapon = lane["item"]
    lines = [f"BA_CLIENT GEAR DEATH {identity} tick=140 head=none weapon={weapon}"]
    for row in frames:
        if int(row["dead"]) > 35:
            continue
        live = int(row["live"] == "true")
        gone = row["present"] == "false"
        items = "deathTime=-1 head=absent weapon=absent" if gone else f"deathTime={1-live} head=none weapon={weapon}"
        angle = "0" if live else "NaN"
        lines.append(f"BA_CLIENT GEAR FRAME {identity} tick={row['tick']} file={row['file']} "
                     f"present={row['present']} live={row['live']} {items} renderer={'none' if gone else 'Rifleman'} "
                     f"pre={int(not gone)} canceled={int(not gone)-live} post={live} vanilla=0 setup={live} "
                     f"posed={live} restored={live} hands={live} headY={angle} torsoY={angle} "
                     f"headPitch={angle} torsoPitch={angle}")
    return lines, dict(events=events, frames=frames)


class Gear(unittest.TestCase):
    def test_both_views(self):
        for viewer in ("NATO", "EDC"):
            rows, report = fixture(viewer)
            result = join(rows, report)
            self.assertEqual(len(result["changes"]), 3)
            self.assertEqual(result["providerPose"], "unobserved")
            for bad in (rows[1:], rows[:-1], rows[:1] + rows, [rows[0], rows[1], *rows[1:]]):
                with self.assertRaises(ValueError):
                    join(bad, report)
            for old, new in (("tick=140", "tick=141"), ("id=15", "id=14"), ("pre=1", "pre=0"),
                             ("headY=0", "headY=NaN"), ("head=absent", "head=none"),
                             ("field-0002", "field-0001"), ("hands=1", "hands=1 hands=1")):
                with self.subTest(old=old), self.assertRaises(ValueError):
                    join([s.replace(old, new) for s in rows], report)


if __name__ == "__main__":
    hosted()
    unittest.main()
