"""Hosted trace reader fixtures. These make no gameplay claims."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from match_pause import PREFIX, TAGS, review, trace


def fixture(role="NATO", profile="standalone", input_late=False):
    mods = profile == "mods"
    flag = str(mods).lower()
    hand = "tacz:modern_kinetic_gun" if mods else "minecraft:bow"
    rows = []

    def emit(marker, data=""):
        rows.append(f"{PREFIX}{marker} role={role} {data}".rstrip())

    def snapshot(us, n, shots, pre=False):
        return (f"us={us} tick={120+n+int(pre)} world={920+n} battle={40+n} sector=1 seconds={118-n//20} "
                f"tickets=30 progress=0 state=EDC_control shots={shots} spawns=16 deaths=0 replacements=0 "
                f"live=16 pending=0 dying=0 retries=0 rosterHash=-420 player=1 hp=20.0 x=1.5 y=65.0 z=-4.0 "
                f"reserve={30 if mods else 32}")

    def frame(i, us):
        tag = TAGS[i]
        pause = str(i == 1).lower()
        screen = "PauseScreen" if i == 1 else "world"
        flags = f"screen={screen} paused={pause} serverPaused={pause}"
        emit("HUD", f"tag={tag} render={i+10} us={us} sector=1 progress=0.0 seconds=118 tickets=30 hand={hand} {flags}")
        emit("FRAME", f"tag={tag} file={role}-{tag}.png {flags}")

    emit("START", "match=1 bots=8 tickets=30 seconds=120 sectors=2 survival=true synthetic=true "
         f"tacz={flag} activeragdoll={flag} seed=-42")
    emit("ROSTER", "nato=8 edc=8 tick=85")
    emit("COMBAT", snapshot(2000000, 0, 1))
    frame(0, 2000100)
    emit("KEY", "action=OPEN synthetic=true pressUs=2000200 releaseUs=2000300")
    actors = " ".join(f"{i+2}={'NATO' if i < 8 else 'EDC'},20.0,{i},64,0" for i in range(16))
    for i in range(3):
        emit("ACTORS", f"sample={i+1} {actors}")
        emit("FROZEN", f"sample={i+1} spanUs={i*1500000} serverPaused=true " + snapshot(2100000+i*1500000, 2, 1))
        if i == 1:
            emit("KEY", "action=FORWARD synthetic=true pressUs=3700000 releaseUs=3700100")
    frame(1, 5100100)
    emit("KEY", "action=RESUME synthetic=true pressUs=5200000 releaseUs=5200100")
    neutral = "first=true neutral=true forwardPress=1 forwardRelease=1"
    if not input_late:
        emit("INPUT", "us=5200200 " + neutral)
    emit("IN_PLACE", snapshot(5210000, 2, 1, True))
    emit("FIRST", "requestUs=5200000 " + snapshot(5220000, 3, 1))
    if input_late:
        emit("INPUT", "us=5230000 " + neutral)
    emit("FOLLOW", f"ticks=20 elapsedUs=950000 newShots=1 newArrows={int(not mods)} " + snapshot(6170000, 22, 2))
    frame(2, 6200000)
    emit("SUMMARY", "RoundSummary[matchId=1, winner=NONE, natoDeployed=8, edcDeployed=8, playerDeaths=0, "
         "playerCombatDeaths=0, remainingSoldiers=0, remainingArrows=0, soldierFallbacks=0, "
         f"arrowsFired={0 if mods else 2}, rifleShots={2 if mods else 0}, targetingFailures=0, "
         f"natoPlayerSeconds={3 if role == 'NATO' else 0}, edcPlayerSeconds={3 if role == 'EDC' else 0}, "
         "spectatorSeconds=0, watcherSeconds=0]")
    emit("STOP", "stage=SETUP match=1")
    emit("END", "complete=true cleaned=true summaryMatches=true neutralTicks=21")
    emit("CLOSED", "frames=3 inputsReleased=true")
    emit("SERVER_STOPPED")
    rows += ["BA_MATCH_PAUSE_LAUNCH oom=0", f"BA_MATCH_PAUSE_EXIT profile={profile} role={role} code=0"]
    return "\n".join(rows)


class PauseChecks(unittest.TestCase):
    def test_all_profiles_and_input_order(self):
        for role in ("NATO", "EDC"):
            for profile in ("standalone", "mods"):
                for late in (True, False):
                    data = fixture(role, profile, late)
                    self.assertEqual(trace(data.splitlines(), profile, role)["pauseUs"], 3000000)

    def test_broken_evidence(self):
        source = fixture()
        for old, new in (("tacz=false", "tacz=true"), ("role=NATO", "role=EDC"), ("nato=8", "nato=7"),
                         ("2=NATO,20.0", "2=NATO,19.0"), ("spanUs=3000000", "spanUs=2900000"),
                         ("serverPaused=true", "serverPaused=false"), ("tick=123", "tick=122"),
                         ("world=923", "world=922"), ("battle=62", "battle=63"),
                         ("seconds=117", "seconds=118"), ("shots=2", "shots=1"),
                         ("newArrows=1", "newArrows=0"), ("neutral=true", "neutral=false"),
                         ("remainingSoldiers=0", "remainingSoldiers=1"), ("natoPlayerSeconds=3", "natoPlayerSeconds=0"),
                         ("hand=minecraft:bow", "hand=minecraft:air"), ("render=12", "render=11"),
                         ("tick=120", "tick=120 tick=120"), ("oom=0", "oom=1"), ("code=0", "code=1")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                trace(source.replace(old, new, 1).splitlines(), "standalone", "NATO")
        for bad in (source.replace("950000", "650000").replace("6170000", "5870000"),
                    source.replace("SERVER_STOPPED", "CLOSED"), source.replace("16=EDC,", "15=EDC,"),
                    source.replace("reserve=32", "reserve=30"), source.replace("live=16", "live=15")):
            with self.assertRaises(ValueError):
                trace(bad.splitlines(), "standalone", "NATO")

    def test_original_inventory(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            (folder / "steps.log").write_text(fixture())
            frames = folder / "frames"
            frames.mkdir()
            for tag in TAGS:
                (frames / f"NATO-{tag}.png").write_bytes(
                    bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0") + tag.encode()
                    + bytes.fromhex("0000000049454e44ae426082"))
            self.assertEqual(len(review(folder, "standalone", "NATO")["hud"]), 3)
            (frames / "NATO-PAUSED.png").write_bytes((frames / "NATO-ACTIVE.png").read_bytes())
            with self.assertRaisesRegex(ValueError, "duplicate frames"):
                review(folder, "standalone", "NATO")
            (frames / "NATO-PAUSED.png").unlink()
            with self.assertRaisesRegex(ValueError, "unexpected frames"):
                review(folder, "standalone", "NATO")


if __name__ == "__main__":
    unittest.main()
