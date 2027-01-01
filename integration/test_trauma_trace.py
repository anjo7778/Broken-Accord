"""Hosted trace reader fixtures. Visual review requires the real, full field recordings."""
import unittest
from uuid import UUID

from field import read, read_trauma
from test_field import trace
from trauma_trace import LIMITS, reconcile
from verify import hosted


def fixture(case):
    enabled = "true" if case == "on" else "false"
    target, ally = str(UUID(int=2)), str(UUID(int=3))
    events = dict(START=dict(match="7", trauma="true"),
                  LANE=dict(id="15", victim=target, allyId="16", ally=ally),
                  DEATH=dict(victim=target, id="42", tick="140"))
    frames = [dict(file=f"field-{i:04}.png", render=str(i + 70), ns=str(i * 100)) for i in range(1, 12)]
    rows = [f"LANE match=7 enabled={enabled} subject=15 ally=16"]

    def record(n, text):
        frame = frames[n-1]
        rows.append("TRACE render={render} file={file} ns={ns} BA_TRAUMA ".format(**frame)
                    + text + f" nanos={100*n-1}")

    for n, tick, direct in ((3, 125, 41), (6, 140, 42)):
        key = f"match=7 tick={tick} shot={UUID(int=direct)} victim=15"
        for index, kind in enumerate(("bullet", "bullet_ignore_armor") if n == 3 else ("bullet",)):
            damage = f"{key} shooter=16 type=tacz:{kind} amount=2.5"
            rows.append(f"OBSERVED {damage} uuid={target} direct={direct} health=0.0")
            record(n, f"POST {damage} opposing=true enabled={enabled}")
            if case == "off":
                continue
            if n == 3 and not index:
                record(n, f"OPEN match=7 limits={LIMITS}")
            if not index:
                record(n, f"START {key} delay=1 count=8 active=8 peak=8")
                record(n, f"HIT {key} decision=EMIT count=8 queued=true")
            else:
                record(n, f"HIT {key} decision=DUPLICATE count=0 queued=false")
        if case == "on":
            record(n+1, f"DRAW {key} age=1")
            record(n+2, f"EXPIRE {key} reason=expiry drawn=true")
    rows.append(f"LETHAL {key} direct=42 uuid={target}")
    if case == "on":
        record(9, "CLEAR match=7 queued=0")
        record(10, "RELEASE match=7 active=0 peak=8")
    rows.append(f"OBSERVER_PASS match=7 enabled={enabled} portions=3 pairs=2 targetHits=2 splits=1 "
                f"bursts={2 if case == 'on' else 0} frames=11 visual=review")
    return ["BA_CLIENT TRAUMA " + r for r in rows], events, frames


class TraumaEvidence(unittest.TestCase):
    def test_profile_isolation_and_common_lifecycle(self):
        for viewer in ("NATO", "EDC"):
            original = trace(viewer)
            arm = original.replace("trauma=false", "trauma=true")
            self.assertEqual(read(original.splitlines(), viewer)[1], read_trauma(arm.splitlines(), viewer)[1])
            with self.assertRaisesRegex(ValueError, "wrong profile"):
                read(arm.splitlines(), viewer)
            with self.assertRaisesRegex(ValueError, "wrong profile"):
                read_trauma(original.splitlines(), viewer)
            for bad in ("gore=false", "performance=false", "reset=true", "owned=true", "hud=true"):
                with self.assertRaises(ValueError):
                    read_trauma(arm.replace(bad, bad.split("=")[0] + "=invalid", 1).splitlines(), viewer)

    def test_positive_references_in_both_arms(self):
        for case in ("off", "on"):
            report = reconcile(*fixture(case), case)
            self.assertEqual([p["file"] for p in report["positivePosts"]], ["field-0003.png", "field-0006.png"])
            self.assertEqual([e["portions"] for e in report["effects"]], [2, 1] if case == "on" else [])
            self.assertEqual(report["visualReview"], "pending")

    def test_reject_corrupted_trace(self):
        rows, events, frames = fixture("on")
        text = "\n".join(rows)
        for before, after in (
            ("nanos=399", "nanos=300"), ("file=field-0003.png", "file=field-0004.png"),
            ("direct=42", "direct=43"), ("queued=true", "queued=true queued=true"),
            ("DUPLICATE count=0 queued=false", "EMIT count=8 queued=true"),
            ("amount=2.5", "amount=2.6"), ("maxActive=96", "maxActive=97"),
            ("active=0 peak=8", "active=1 peak=8"), ("enabled=true", "enabled=false"),
        ):
            with self.subTest(after=after):
                self.assertIn(before, text)
                with self.assertRaises(ValueError):
                    reconcile(text.replace(before, after, 1).splitlines(), events, frames, "on")
        with self.assertRaises(ValueError):
            reconcile([row for row in rows if " DRAW " not in row], events, frames, "on")

    def test_invalid_order_and_disabled_burst(self):
        rows, events, frames = fixture("on")
        i = next(i for i, row in enumerate(rows) if " OPEN " in row)
        j = next(j for j, row in enumerate(rows) if " RELEASE " in row)
        with self.assertRaisesRegex(ValueError, "outside scene"):
            reconcile(rows[:i] + [rows[i+1], rows[i]] + rows[i+2:], events, frames, "on")
        early = rows[i].split("BA_TRAUMA ")[0] + "BA_TRAUMA " + rows[j].split("BA_TRAUMA ")[1]
        with self.assertRaisesRegex(ValueError, "invalid scene order"):
            reconcile(rows[:i] + [early] + rows[i:j] + rows[j+1:], events, frames, "on")
        off, events, frames = fixture("off")
        with self.assertRaisesRegex(ValueError, "disabled output"):
            reconcile(off[:3] + [rows[i+1]] + off[3:], events, frames, "off")


if __name__ == "__main__":
    hosted()
    unittest.main()
