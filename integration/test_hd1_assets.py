"""Hosted fixtures for the paired HD1 archive and the two SoldierShapeTest classes."""

from io import BytesIO
import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
from zipfile import ZipFile

import hd1_assets as assets
from verify import hosted

hosted()


def samples(folder):
    rows = []
    for package, methods, chest in (
        ("", assets.COMMON, "chestMarksDifferWithoutColor"),
        ("hd1.", assets.COMMON + assets.EXTRA, "chestMarksAreSmallAndDifferWithoutColor"),
    ):
        name = assets.ROOT + package + "SoldierShapeTest"
        root = ET.Element("testsuite", name=name, tests=str(2 * len(methods) + 2),
                          errors="0", failures="0", skipped="0")
        for method in methods:
            for label in ("[1] NATO", "[2] EDC"):
                ET.SubElement(root, "testcase", name=label, classname=name)
                rows.append(f"SoldierShapeTest > {method}(Faction) > {label} PASSED")
        for method in (chest, "limbsKeepTheVanillaPivots"):
            ET.SubElement(root, "testcase", name=method + "()", classname=name)
            rows.append(f"SoldierShapeTest > {method}() PASSED")
        ET.ElementTree(root).write(folder / f"TEST-{name}.xml")
    return rows


class PairedAssets(unittest.TestCase):
    def test_duplicate_display_names_are_preserved(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            rows = samples(folder)
            log = "\n".join(rows)
            self.assertEqual(sorted(assets.paired_cases(folder, log).values()), [10, 18])
            for changed in (rows[1:], rows + rows[:1], [rows[1]] + rows[1:],
                            [rows[2]] + rows[1:]):
                with self.assertRaisesRegex(ValueError, "shape method"):
                    assets.paired_cases(folder, "\n".join(changed))
            path = folder / f"TEST-{assets.ROOT}hd1.SoldierShapeTest.xml"
            original = path.read_text()
            for old, new in (("hd1.", ""), ('skipped="0"', 'skipped="1"'), ("[2] EDC", "[1] NATO")):
                with self.subTest(change=new), self.assertRaises(ValueError):
                    path.write_text(original.replace(old, new))
                    assets.paired_cases(folder, log)

    def test_packaging_both_factions_and_both_resolutions(self):
        atlas = {key: key.encode() for key in assets.PINS}
        pins = {key: hashlib.sha256(data).hexdigest() for key, data in atlas.items()}

        def inspect(content, skip=None):
            with ZipFile(BytesIO(), "w") as jar:
                for name in assets.PAIRED_CLASSES:
                    if name != skip:
                        jar.writestr(name, b"fixture")
                for package in ("", "hd1/"):
                    for name in ("SoldierLook", "SoldierShape"):
                        key = package + name
                        if key != skip:
                            jar.writestr(assets.ROOT.replace(".", "/") + key + ".class", b"fixture")
                for key, payload in content.items():
                    jar.writestr(assets.TEXTURES + key, payload)
                return assets.packaged(jar)

        with patch.dict(assets.PINS, pins):
            self.assertEqual(inspect(atlas), pins)
            with self.assertRaisesRegex(ValueError, "gait history"):
                inspect(atlas, skip=assets.PAIRED_CLASSES[1])
            with self.assertRaisesRegex(ValueError, "soldier model"):
                inspect(atlas, skip="hd1/SoldierLook")
            for key in pins:
                with self.subTest(key=key), self.assertRaisesRegex(ValueError, "atlas"):
                    inspect({k: v for k, v in atlas.items() if k != key})
            with self.assertRaisesRegex(ValueError, "atlas"):
                inspect({**atlas, "hd1/edc.png": atlas["edc.png"]})


if __name__ == "__main__":
    unittest.main()
