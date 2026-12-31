"""Hosted-only fixtures for the proposed gate. No server, network, or build required."""
import tempfile
from pathlib import Path
import unittest

import verify

verify.hosted()

COMBINED = (
    "BA_GAME_TEST PASS botsPerSide=8 compat=true parallel=true NATO wins | All sectors taken | "
    "Sector 2/2 | hits=119 deaths=14 TaCZ=true rifleShots=37 arrows=0 soldierFallbacks=0 "
    "activeragdoll=true API submits=128 applied=666 NATO/EDC slots=8/8 orders=700 "
    "fallbackScans=40 localTargets=32 providerTargets=660 natoPlayerSeconds=0 "
    "edcPlayerSeconds=0 spectatorSeconds=0 watcherSeconds=0"
)
LIVE = """PASS targeting geometry, lifecycle
PASS indexed ranking, pressure
BA_SCALE=full live_roster=160 rounds_per_mode=20 workers=2
BA_VALIDATION passed {}
BA_SYNC rounds=20
live sync_ticks=20 async_ticks=21 sync_p95_us=12 async_p95_us=14 mismatches=0 stats={workers=2, invalidated=6, completed=24, pending=0, applied=3202, expired=0, failed=0}
"""
ACTIVE = ("BA_TARGETING PASS mode=active roster=160 rounds=20 applied=3202 mismatches=0 "
          "candidates=1 vetoes=0 grid=0 adaptive=0")


class EvidenceTests(unittest.TestCase):
    def test_game_count(self):
        log = "1 tests are now running at position 0, 1, 2!\n========= 1 GAME TESTS COMPLETE IN 2 s"
        self.assertEqual(verify.game_count(log), 1)
        for bad in ("", log.replace("1 ", "0 "), log.replace("1 GAME", "2 GAME"),
                    log + "\n1 required tests failed :(", log + "\n" + log):
            with self.assertRaises(ValueError):
                verify.game_count(bad)

    def test_combined(self):
        self.assertTrue(verify.battle("combined", COMBINED)["autonomousSweep"])
        defense = COMBINED.replace("NATO wins | All sectors taken", "EDC wins | Time expired")
        self.assertFalse(verify.battle("combined", defense.replace("2/2", "1/2"))["autonomousSweep"])
        for old, new in (("arrows=0", "arrows=94"), ("TaCZ=true", "TaCZ=false"),
                         ("slots=8/8", "slots=8/7"), ("orders=700", "orders=701"), ("2/2", "1/1"),
                         ("applied=666", "applied=0"), ("soldierFallbacks=0", "soldierFallbacks=1"),
                         ("hits=119", "hits=0"), ("PASS ", ""), ("parallel=true", "parallel=false")):
            with self.subTest(change=new), self.assertRaises(ValueError):
                verify.battle("combined", COMBINED.replace(old, new))

    def test_sync_modes(self):
        sync = (COMBINED.replace("parallel=true", "parallel=false")
                .replace("API submits=128 applied=666", "local targeting")
                .replace("providerTargets=660", "providerTargets=0").replace("orders=700", "orders=40"))
        verify.battle("mods", sync)
        with self.assertRaises(ValueError):
            verify.battle("main", sync)
        solo = sync.replace("=true", "=false").replace("rifleShots=37 arrows=0", "rifleShots=0 arrows=5")
        verify.battle("main", solo)
        with self.assertRaises(ValueError):
            verify.battle("mods", solo)

    def test_active_only(self):
        verify.targeting(LIVE, ACTIVE)
        for log, marker in ((LIVE, "BA_TARGETING PASS mode=disabled workers=0"),
                            (LIVE.replace("invalidated=6", "invalidated=0"), ACTIVE),
                            (LIVE.replace("BA_SYNC", "SKIPPED"), ACTIVE)):
            with self.assertRaises(ValueError):
                verify.targeting(log, marker)

    def test_junit_classes(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            for cls in ("BattleMenuTest", "RiflemanTest", "ShotPolicyTest"):
                path = directory / f"TEST-{cls}.xml"
                cases = "".join(f'<testcase name="{i}" classname="org.brokenaccord.{cls}"/>'
                                for i in range(3))
                path.write_text(f'<testsuite tests="3" failures="0" errors="0" skipped="0">{cases}</testsuite>')
            self.assertEqual(sum(verify.junit(directory).values()), 9)
            path.write_text(path.read_text().replace('skipped="0"', 'skipped="1"'))
            with self.assertRaises(ValueError):
                verify.junit(directory)

    def test_benchmark_matrix(self):
        rows = []
        for workers, adaptive, dispersed in ((2, 0, 0), (1, 0, 0), (4, 0, 0),
                                             (2, 1, 0), (2, 1, 1), (2, 0, 1)):
            a, d = str(bool(adaptive)).lower(), str(bool(dispersed)).lower()
            rows.append(f"BA_SCALE=full soldiers=1024 warmup=30 samples=200 workers={workers} range=32 "
                        f"adaptive={a} grid={a} dispersed={d}\n"
                        f"synthetic_us decisions={150000 if dispersed else 204800} mismatches=0 "
                        f"stats=Stats[workers={workers}, pending=0, accepted=230, rejected=0, "
                        "expired=0, failed=0, completed=230]\n")
        self.assertEqual(len(verify.heavy("".join(rows))), 6)
        for bad in (rows[:-1], rows[:-1] + [rows[0]]):
            with self.assertRaises(ValueError):
                verify.heavy("".join(bad))


if __name__ == "__main__":
    unittest.main()
