"""Hosted CityWorld evidence reader fixtures, never gameplay evidence."""

import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zlib
from struct import pack

from cityworld import (PASS, PHASES, camera, check_scan, collect_settings, expand_path, identities, layout,
                       occupancy, preserve_exports, records, review, separate, views)
from cityworld_driver import BRANCH, DECLARATION, insert


class CityHook(unittest.TestCase):
    def test_only_two_additions_and_one_guarded_failure_capture(self):
        failure = ('            LOG.error("BA_CLIENT FAIL step={} run={} screen={} reason={}", step, run, mc.screen, e.toString(), e);\n'
                   "            try {\n                capture(mc);\n            } catch (Exception frameError) {\n")
        guarded = "if (CITY == null || (mc.screen == null && mc.getOverlay() == null)) capture(mc);"
        for quick in (False, True):
            guard = "step != Step.QUICK && " if quick else ""
            original = ('    private static final boolean ISOLATED_MODE = "true".equals(System.getenv("BA_ISOLATED_SCENE"));\n'
                        "        try {\n            if (" + guard + "Util.getMillis() - started > 180_000L) {\n"
                        "                capture(mc);\n            }\n        } catch (Exception e) {\n" + failure)
            branch = BRANCH.replace("require(!ISOLATED_MODE", "require(!MOVEMENT_MODE && !ISOLATED_MODE") if quick else BRANCH
            updated = insert(original)
            self.assertEqual(updated.count(DECLARATION), 1)
            self.assertEqual(updated.count(branch), 1)
            self.assertEqual(updated.count(guarded), 1)
            self.assertIn(failure.replace("capture(mc);", guarded), updated)
            self.assertEqual(updated.replace(DECLARATION, "").replace(branch, "").replace(guarded, "capture(mc);"), original)
            self.assertLess(updated.index("CITY.tick(mc)"), updated.index("Util.getMillis()"))
            for bad in (updated, original + original, original.replace("180_000L", "200_000L"),
                        original.replace(failure, ""), original + failure, original.replace("frameError", "other"),
                        original.replace("BA_CLIENT FAIL", "BA_CLIENT STOP"), original + failure.split("\n", 1)[1],
                        original.replace("e.toString(), e);\n", "e.toString(), e);\n\n")):
                with self.assertRaises(ValueError):
                    insert(bad)


class CityIdentity(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.digest = hashlib.sha256(b'a.json\0{}\0nested/language.json\0{"key":1}\n\0').hexdigest()
        self.rows = []
        for phase in PHASES:
            root = self.root / "settings" / phase.lower()
            (root / "nested").mkdir(parents=True)
            (root / "nested/language.json").write_bytes(b'{"key":1}\n')
            (root / "a.json").write_bytes(b"{}")
            folder = "control" if phase == "CONTROL" else "first"
            self.rows.extend([
                f"BA_CLIENT CITYWORLD phase={phase} preset=cityworld:city seed=2026123101 "
                f"folder=BA-City-{folder} export=ba-{phase.lower()} "
                "generator=me.daddychurchill.CityWorld.worldgen.CityWorldChunkGenerator "
                "style=MODERN settings=cityworld:modern language=default-en_us stamped=absent "
                f"spawn=-1,68,4 feet=2,68,5 digest={self.digest}",
                f"BA_CLIENT CITYWORLD stopped={phase} detached=true",
            ])
        self.rows.append(PASS)

    def read(self, rows, *, replica=False):
        (self.root / "steps.log").write_text("\n".join(rows), encoding="utf-8")
        return identities(self.root, replica=replica)

    def test_all_three_passes(self):
        self.assertEqual([row["phase"] for row in self.read(self.rows)], list(PHASES))

    def test_backup_is_bound_to_the_same_detached_session(self):
        keys = ("selectWorld.backupJoinConfirmButton", "selectWorld.backupJoinSkipButton", "gui.cancel")
        prefix = "BA_CLIENT CITYWORLD ui="
        steps = [prefix + "backupReady phase=RECOVERY detached=true prior=0",
                 prefix + "BackupConfirmScreen phase=RECOVERY stage=LOADING",
                 *(prefix + f"warningButton phase=RECOVERY index={i} key={key} active=true visible=true"
                   for i, key in enumerate(keys, 1)),
                 prefix + "warningTitle phase=RECOVERY key=selectWorld.backupQuestion.experimental buttons=3 decision=pending",
                 prefix + "backupConfirm phase=RECOVERY attempt=1 experimental=true skip=false",
                 prefix + "backupVerified phase=RECOVERY archives=1 levelDat=matched crc=true"]
        def session(events, split=2):
            return self.rows[:split] + events + self.rows[split:]
        valid = session(steps[:-1] + [prefix + "LevelLoadingScreen phase=RECOVERY stage=LOADING",
                                     prefix + "none phase=RECOVERY stage=LOADING", steps[-1]])
        self.assertEqual(len(self.read(valid, replica=True)), 3)
        with self.assertRaises(ValueError):
            self.read(valid)
        for i in range(len(steps)):
            for n in (0, 2):
                with self.subTest(i=i, copies=n), self.assertRaises(ValueError):
                    self.read(session(steps[:i] + [steps[i]] * n + steps[i+1:]), replica=True)
        for split in (0, 1, 3, 4, 6):
            with self.assertRaises(ValueError):
                self.read(session(steps, split), replica=True)
        for old, new in (("experimental", "unknown"), ("skip=false", "skip=true"), ("prior=0", "prior=1"),
                         ("active=true", "active=false"), ("archives=1", "archives=2"), ("crc=true", "crc=false"),
                         (keys[0], keys[1]), ("LevelLoadingScreen", "AlertScreen"), ("RECOVERY", "CONTROL")):
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.read([s.replace(old, new) for s in valid], replica=True)

    def test_camera_abort_keeps_only_verified_export(self):
        lines = [self.rows[0], "BA_CLIENT CITYWORLD abort=CAMERA phase=FIRST screen=none type=IllegalStateException"]
        source = self.root / "config/cityworld/exports/ba-first"
        source.parent.mkdir(parents=True)
        (self.root / "settings/first").rename(source)
        (source / "omit.txt").write_text("not JSON")
        out = self.root / "evidence"
        (out / "settings").mkdir(parents=True)
        collect_settings(self.root, out)
        preserve_exports(out, lines)
        exports = out / "exports"
        self.assertEqual([path.name for path in exports.iterdir()], ["first"])
        self.assertEqual((exports / "first/a.json").read_bytes(), b"{}")
        self.assertEqual((exports / "first/nested/language.json").read_bytes(), b'{"key":1}\n')
        self.assertFalse((exports / "first/omit.txt").exists())
        with self.assertRaises(ValueError):
            (out / "steps.log").write_text("\n".join(lines))
            identities(out)

    def test_wrong_digest_never_published(self):
        (self.root / "settings/first/a.json").write_bytes(b'{"different":true}')
        with self.assertRaisesRegex(ValueError, "unverified settings"):
            preserve_exports(self.root, self.rows)
        self.assertFalse((self.root / "exports/first").exists())

    def test_full_no_route_capture(self):
        def chunk(kind, payload):
            return pack(">I", len(payload)) + kind + payload + pack(">I", zlib.crc32(kind + payload))

        pixels = bytes(720 * (1 + 1280 * 3))
        png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", pack(">IIBBBBB", 1280, 720, 8, 2, 0, 0, 0))
               + chunk(b"IDAT", zlib.compress(pixels)) + chunk(b"IEND", b""))
        folder = self.root / "frames"
        folder.mkdir()
        rows = []
        for i, phase in enumerate(PHASES):
            rows.append(self.rows[2*i])
            rows.append(f"BA_CLIENT CITY_SCAN phase={phase} status=NO_ROUTE reason=no-surface-pair seed=2026123101 "
                        "spawn=-1,68,4 owner=2,68,5 bounds=-5,-4,3,4 ms=1000 loaded=81 unknown=0 route=none digest=none")
            rows.extend(f"BA_CLIENT CITY_CHUNK phase={phase} at={x},{z} loaded=true"
                        for x in range(-5, 4) for z in range(-4, 5))
            rows.append(f"BA_CLIENT CITYWORLD ui=cameraEntered phase={phase} planned=2 fov=70 hudHidden=false")
            for label, height, yaw, pitch, tick in (("spawn", 69.62, 0, 0, 24), ("overhead", 128, 180, 90, 48)):
                name = f"city-{phase}-{label}.png"
                (folder / name).write_bytes(png)
                rows.append(f"BA_CLIENT CITY_FRAME phase={phase} seed=2026123101 route=none file={name} sector=none "
                            f"faction=none approach=0 ordinal=0 feet=-1,68,4 camera=-0.5,{height},4.5 yaw={yaw} "
                            f"pitch={pitch} fov=70 chunks=-3,-2,1,2 unknown=0 tick={tick} renders=8 mode=PLANNED")
            rows.append(f"BA_CLIENT CITYWORLD ui=cameraRestored phase={phase} captured=2 partial=0 restored=true")
            rows.append(self.rows[2*i+1])
        original = "\n".join(rows + [PASS])
        trace = self.root / "steps.log"
        trace.write_text(original)
        result = review(self.root)
        self.assertEqual(len(result["images"]), 6)
        self.assertEqual(result["staticStatus"], "NO_ROUTE")
        self.assertEqual(result["identicalSpawnOverhead"], list(PHASES))
        self.assertFalse(result["gameplayVerified"])
        for old, new in (("renders=8", "renders=7"), ("restored=true", "restored=false"),
                         ("tick=48", "tick=24"), ("captured=2", "captured=1"),
                         ("unknown=0 tick=", "unknown=2 tick="), ("phase=CONTROL planned=2", "phase=FIRST planned=2")):
            trace.write_text(original.replace(old, new, 1))
            with self.subTest(old=old), self.assertRaises(ValueError):
                review(self.root)
        partial = original.replace("unknown=0 tick=", "unknown=1 tick=", 1).replace("partial=0", "partial=1", 1)
        trace.write_text(partial)
        self.assertTrue(review(self.root)["missingChunks"])
        for data in (png[:24], png[:-1], png[:-1] + b"\0", png + b"junk"):
            (folder / "city-FIRST-spawn.png").write_bytes(data)
            with self.assertRaises(ValueError):
                review(self.root)

    def test_occupancy_links_are_per_slot(self):
        key = dict(sector="1", side="EDC", slot="2", proposed="0,64,1", planned="1,64,1")
        cell = dict(**key, proposedOccupied="false", plannedOccupied="true")
        change = dict(**key, initialProposed="false", proposedNow="false", plannedNow="true")
        group = {"CITY_CELL": [cell], "CITY_OCCUPANCY": [change]}
        self.assertEqual(occupancy(group), (["false"], [("1", "EDC", "2")]))
        for bad in ([], [change, change], [dict(change, slot="3")], [dict(change, plannedNow="false")]):
            with self.assertRaises(ValueError):
                occupancy(dict(group, CITY_OCCUPANCY=bad))

    def test_bad_order_or_shutdown(self):
        r = self.rows
        for rows in (r[:-1], r + [PASS], r[:1] + r[2:], r[:2] + r[4:], r[:2] + r,
                     r[2:4] + r[:2] + r[4:], ["BA_CLIENT CITYWORLD abort=true"] + r):
            with self.assertRaises(ValueError):
                self.read(rows)

    def test_identity_mismatch(self):
        for old, new in (("BA-City-first", "BA-City-control"), ("ba-recovery", "ba-first"),
                         ("-1,68,4", "-2,68,4"), ("2026123101", "0"), ("language=default-en_us", "language=pt"),
                         ("stamped=absent", "stamped=fr"), ("MODERN", "OTHER"),
                         ("cityworld:modern", "cityworld:other"), (self.digest, "0" * 64)):
            rows = self.rows.copy()
            rows[2] = rows[2].replace(old, new)
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.read(rows)

    def test_same_json_different_bytes(self):
        (self.root / "settings/control/a.json").write_bytes(b"{}\n")
        with self.assertRaises(ValueError):
            self.read(self.rows)

    def test_export_rejects_hidden_files_and_local_paths(self):
        extra = self.root / "settings/first/.other.json"
        extra.write_bytes(b"{}")
        with self.assertRaisesRegex(ValueError, "unexpected settings entry"):
            self.read(self.rows)
        extra.rename(extra.with_name("other.json"))
        extra.with_name("other.json").write_bytes(b'{"name":"/home/runner/private"}')
        with self.assertRaisesRegex(ValueError, "unexpected settings content"):
            self.read(self.rows)

    def test_no_route_requires_full_scan(self):
        identity = self.read(self.rows)[0]
        scan = ("BA_CLIENT CITY_SCAN phase=FIRST status=NO_ROUTE reason=no-surface-pair seed=2026123101 "
                "spawn=-1,68,4 owner=2,68,5 bounds=-5,-4,3,4 ms=1000 loaded=81 unknown=0 route=none digest=none")
        chunks = [f"BA_CLIENT CITY_CHUNK phase=FIRST at={x},{z} loaded=true"
                  for x in range(-5, 4) for z in range(-4, 5)]
        lines = [self.rows[0], scan, *chunks, self.rows[1]]
        group = records(lines)["FIRST"]
        result = check_scan(identity, group)
        self.assertEqual(list(views(result, group)), [("spawn", (-1, 68, 4), 0), ("overhead", (-1, 68, 4), 180)])
        for change in (chunks[:-1], chunks[1:] + [chunks[-1]], chunks[:-1] + [chunks[-1].replace("true", "false")]):
            with self.assertRaises(ValueError):
                check_scan(identity, records([self.rows[0], scan, *change, self.rows[1]])["FIRST"])
        with self.assertRaises(ValueError):
            records(lines + [chunks[0]])
        with self.assertRaises(ValueError):
            records([self.rows[0], scan.replace("FIRST", "RECOVERY")])

    def test_planned_camera_is_tied_to_waypoint(self):
        view = ("s2-EDC-1-0", (-1, 68, 4), -90)
        row = dict(phase="CONTROL", route="modern-01", seed="2026123101", mode="PLANNED",
                   file="city-CONTROL-s2-EDC-1-0.png", sector="2", faction="EDC", approach="1", ordinal="0",
                   feet="-1,68,4", camera="-0.5,69.62,4.5", yaw="270", pitch="0", fov="70",
                   chunks="-3,-2,1,2", unknown="0")
        camera(row, "CONTROL", "modern-01", view)
        for key, value in (("phase", "RECOVERY"), ("sector", "1"), ("ordinal", "1"), ("faction", "NATO"),
                           ("file", "../image.png"), ("camera", "-0.5,nan,4.5"), ("yaw", "90"), ("pitch", "90"),
                           ("unknown", "26"), ("chunks", "-2,-2,2,2"), ("mode", "TRAVERSED")):
            with self.subTest(key=key), self.assertRaises(ValueError):
                camera({**row, key: value}, "CONTROL", "modern-01", view)

    def test_exposure_is_separate_from_occupancy(self):
        scan = dict(route="modern-01", status="CANDIDATE")
        group = {k: [] for k in ("CITY_CELL", "CITY_POINT", "CITY_SIGHT", "CITY_SECTOR", "CITY_TRANSFER")}
        for index in range(2):
            sector = str(index + 1)
            center = f"0,64,{index*32}"
            group["CITY_SECTOR"].append(dict(center=center, facing="south"))
            group["CITY_TRANSFER"].append(dict(route="modern-01", ordinal=str(index), mode="PLANNED", feet=center))
            for side, dz in (("NATO", -13), ("EDC", 13)):
                for slot in range(-1, 8):
                    key = dict(sector=sector, side=side, slot=str(slot), route="modern-01")
                    start = 2 if slot == -1 else slot
                    z = dz if start < 5 else (15 if dz > 0 else -15)
                    x = (2 - start % 5) * 2
                    proposed = f"{x},64,{index*32+z}"
                    if slot == 2:
                        x = 1
                    feet = f"{x},64,{index*32+z}"
                    group["CITY_CELL"].append(dict(**key, proposed=proposed, planned=feet, plannedSupport="minecraft:stone",
                        plannedHeadroom="true", plannedDrop="false", mode="PLANNED", proposedOccupied="false",
                        proposedDuplicate=str(slot == 2).lower(), proposedDrop="false", plannedOccupied="false",
                        objectiveSteps=str(abs(x) + abs(z))))
                    if slot == -1:
                        for n in ("1", "2"):
                            group["CITY_POINT"].append(dict(**key, approach=n, ordinal="0", feet=feet))
                    group["CITY_SIGHT"].append(dict(**key, eye="1.62", objective="0,65,1", oppositeOwner="0,65,1",
                        oppositeBots="_".join(["0,65,1"] * 8), exposed="false"))
        reference = layout(scan, group)
        pad = group["CITY_CELL"][1]
        for bad, steps in (("9,64,-13", "22"), ("-9,64,-13", "22"), ("0,64,-20", "20")):
            group["CITY_CELL"][1] = dict(pad, planned=bad, objectiveSteps=steps)
            with self.subTest(planned=bad), self.assertRaisesRegex(ValueError, "outside surveyed search area"):
                layout(scan, group)
        for fields, reason in ((dict(planned="-1,64,-13", objectiveSteps="14"), "outside relocation"),
                               (dict(proposed="5,64,-13"), "incorrect proposed"),
                               (dict(proposedDuplicate="true"), "prior reservation")):
            group["CITY_CELL"][1] = dict(pad, **fields)
            with self.subTest(fields=fields), self.assertRaisesRegex(ValueError, reason):
                layout(scan, group)
        group["CITY_CELL"][1] = pad
        for invalid in ("0", "12", "14", "663"):
            group["CITY_CELL"][0]["objectiveSteps"] = invalid
            with self.assertRaises(ValueError):
                layout(scan, group)
        group["CITY_CELL"][0]["objectiveSteps"] = "13"
        group["CITY_CELL"][0]["plannedOccupied"] = "true"
        self.assertEqual(reference, layout(scan, group))
        group["CITY_SIGHT"][1].update(objective="open", exposed="true")
        with self.assertRaises(ValueError):
            layout(scan, group)
        scan["status"] = "EXPOSED"
        self.assertNotEqual(reference, layout(scan, group))
        group["CITY_SIGHT"].pop()
        with self.assertRaises(ValueError):
            layout(scan, group)

    def test_level_route_separation_and_transfer_bounds(self):
        start, goal = (0, 64, 0), (0, 64, 13)
        direct = expand_path([start, goal], 13)
        with self.assertRaises(ValueError):
            separate(direct, direct)
        for offset in (-1, 1):
            adjacent = expand_path([start, (offset, 64, 0), (offset, 64, 13), goal], 13)
            with self.assertRaises(ValueError):
                separate(direct, adjacent)
        for corner in ((1, 64, 1), (0, 65, 1), (0, 64, 21)):
            with self.assertRaises(ValueError):
                expand_path([start, corner, goal], 13)
        with self.assertRaises(ValueError):
            expand_path([start, (0, 65, 12), (0, 64, 32)], 32)
        self.assertEqual(len(expand_path([start, (0, 64, 32)], 32)), 33)

    def test_route_views_require_both_sides_and_two_paths(self):
        scan = dict(route="modern-01", spawn="0,64,0")
        sectors, points = [], []
        for sector, z in (("1", 0), ("2", 32)):
            sectors.append(dict(route="modern-01", sector=sector, radius="6", facing="south", center=f"0,64,{z}"))
            for side, dz in (("NATO", -13), ("EDC", 13)):
                for approach in ("1", "2"):
                    path = [f"0,64,{z+dz}"]
                    if approach == "2":
                        path.extend([f"3,64,{z+dz}", f"3,64,{z}"])
                    path.append(f"0,64,{z}")
                    for i, feet in enumerate(path):
                        points.append(dict(sector=sector, side=side, approach=approach, ordinal=str(i), feet=feet,
                                           mode="PLANNED", route="modern-01"))
        group = {"CITY_SECTOR": sectors, "CITY_POINT": points}
        plan = list(views(scan, group))
        self.assertEqual(len(plan), 20)
        self.assertEqual(plan[1], ("overhead", (0, 64, 16), 180))
        self.assertEqual(plan[2], ("s1-NATO-1-0", (0, 64, -13), 0))
        self.assertEqual(plan[-1], ("s2-objective", (0, 64, 32), 0))
        for swapped in (True, False):
            shifted = []
            for point in points:
                x, y, z = map(int, point["feet"].split(","))
                if point["sector"] == "1":
                    x, z = (x, -z) if swapped else (z, -x)
                shifted.append(dict(point, feet=f"{x},{y},{z}"))
            with self.subTest(swapped=swapped), self.assertRaisesRegex(ValueError, "wrong owner start"):
                list(views(scan, dict(group, CITY_POINT=shifted)))
        for bad in ("0,64,31", "0,65,32", "0,64,-32"):
            sectors[1]["center"] = bad
            with self.assertRaisesRegex(ValueError, "sector displacement"):
                list(views(scan, group))
        sectors[1]["center"] = "0,64,32"
        sectors[1]["facing"] = "north"
        with self.assertRaises(ValueError):
            list(views(scan, group))
        sectors[1]["facing"] = "south"
        points.pop()
        with self.assertRaises(ValueError):
            list(views(scan, group))


if __name__ == "__main__":
    unittest.main()
