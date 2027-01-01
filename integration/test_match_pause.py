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
    emit("KEY", "action=OPEN synthetic=true pressUs=2000200 releaseUs=2000300 "
         "frameRequestUs=2000120 frameReadyUs=2000180")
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
    emit("IN_PLACE", snapshot(5210000, 2, 1, True) + " order=EXACT pairs=0 stepPending=false")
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

    def test_active_callback_timing(self):
        data = fixture()
        result = trace(data.splitlines(), "standalone", "NATO")
        self.assertEqual(result["timing"], dict(activeToOpenUs=100, requestToReadyUs=60,
                                                openToFirstSampleUs=99800))
        # Distinct callbacks can share one microsecond after truncation.
        equal = data.replace("2000120", "2000200").replace("2000180", "2000200")
        self.assertEqual(trace(equal.splitlines(), "standalone", "NATO")["timing"]["requestToReadyUs"], 0)
        for old, new in ((" frameRequestUs=2000120", ""), (" frameReadyUs=2000180", ""),
                         ("2000120", "2000099"), ("2000180", "2000119"), ("2000180", "2000201"),
                         ("releaseUs=2000300", "releaseUs=2100001"),
                         ("action=FORWARD", "action=FORWARD frameReadyUs=2000180"),
                         ("action=RESUME", "action=RESUME frameRequestUs=2000120"),
                         ("frameReadyUs=2000180", "frameReadyUs=2000180 frameReadyUs=2000180")):
            with self.subTest(old=old, new=new):
                self.assertIn(old, data)
                with self.assertRaises(ValueError):
                    trace(data.replace(old, new, 1).splitlines(), "standalone", "NATO")

    def test_client_before_server(self):
        escape = "5199999,46,1.5,65.0,-4.0,-0.125,-0.078,0.25,20.0,0.0,0.0"
        pre = "5200120," + escape.split(",", 1)[1]
        post = "5200180,47,1.375,65.0,-3.75,-0.0625,-0.078,0.125,20.0,0.0,0.0"
        marker = PREFIX + "IN_PLACE"
        step = PREFIX + f"STEP role=EDC index=1 pre={pre} post={post} preNeutral=true postNeutral=true cutX=false cutZ=false\n"
        source = (fixture("EDC").replace("releaseUs=5200100", "releaseUs=5200100 client=" + escape)
                  .replace("forwardRelease=1", f"forwardRelease=1 clientPre={pre} clientPost={post}")
                  .replace(marker, step + marker).replace("pairs=0", "pairs=1")
                  .replace("x=1.5 y=65.0 z=-4.0 reserve=32 order=EXACT",
                           "x=1.375 y=65.0 z=-3.75 reserve=32 order=CLIENT_FIRST"))
        self.assertEqual(trace(source.splitlines(), "standalone", "EDC")["order"], "CLIENT_FIRST")
        direct = source.replace(step, "").replace("pairs=1 stepPending=false", "pairs=0 stepPending=true")
        direct = direct.replace("x=1.375 y=65.0 z=-3.75 reserve=32 order=CLIENT_FIRST",
                                "x=1.5 y=65.0 z=-4.0 reserve=32 order=EXACT").replace("5210000", "5200150")
        self.assertEqual(trace(direct.splitlines(), "standalone", "EDC")["order"], "EXACT")
        extended = source.replace("-0.0625", "-0.002")
        second = step.replace("index=1", "index=2").replace(pre, post.replace("5200180", "5200250").replace("-0.0625", "-0.002"))
        second = second.replace(post, "5200300,48,1.375,65.0,-3.625,0.0,-0.078,0.0625,20.0,0.0,0.0").replace("cutX=false", "cutX=true")
        extended = extended.replace(marker, second + marker).replace("pairs=1", "pairs=2").replace("z=-3.75", "z=-3.625")
        self.assertEqual(len(trace(extended.splitlines(), "standalone", "EDC")["steps"]), 2)
        for old, new in (("pairs=2", "pairs=9"), ("stepPending=false", "stepPending=true"),
                         ("index=2", "index=3"), ("preNeutral=true", "preNeutral=false"),
                         ("cutX=true", "cutX=false"), ("-0.002", "-0.003"), ("5200250", "5200180"),
                         ("-3.625,0.0", "-3.625,0.001"), ("5200250,47,1.375", "5200250,47,1.374"),
                         ("5200250,47", "5200250,48"), ("z=-3.625", "z=-3.75"),
                         ("5200250,47,1.375,65.0,-3.75,-0.002", "5200250,47,1.375,65.0,-3.75,-0.0021")):
            with self.subTest(change=new), self.assertRaises(ValueError):
                self.assertIn(old, extended)
                trace(extended.replace(old, new, 1).splitlines(), "standalone", "EDC")
        with self.assertRaises(ValueError):
            trace(extended.replace("-0.002", "-0.003").splitlines(), "standalone", "EDC")
        with self.assertRaises(ValueError):
            trace([line.replace("pending=0", "pending=1") if line.startswith(marker) else line
                   for line in extended.splitlines()], "standalone", "EDC")
        for old, new in (("CLIENT_FIRST", "EXACT"), ("CLIENT_FIRST", "UNKNOWN"),
                         (" clientPre=" + pre, ""), (" order=CLIENT_FIRST", ""),
                         (escape, escape.replace("1.5", "1.6")), (pre, pre.replace("0.25", "0.5")),
                         (pre, pre.replace("5200120", "5200050")), (post, post.replace("47,", "48,")),
                         (post, post.replace("5200180", "5210000")), (post, post.replace("0.0,0.0", "0.0,1.0")),
                         (post, post.replace("20.0", "19.0")), (post, post.replace("65.0", "65.1")),
                         ("1.375", "1.375000000000001"), ("z=-3.75", "z=-3.8"),
                         ("reserve=32 order=", "reserve=31 order="), ("clientPost=" + post, "clientPost=na")):
            with self.subTest(change=new), self.assertRaises(ValueError):
                trace(source.replace(old, new).splitlines(), "standalone", "EDC")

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
