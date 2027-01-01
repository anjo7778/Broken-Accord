"""Hosted Main job only. Inspect the paired HD1 build, without inferring visual acceptance."""

from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from verify import hosted, require

ROOT = "org.brokenaccord.client.soldiers."
TEXTURES = "assets/brokenaccord/textures/entity/brokenaccord_soldiers/"
PINS = {
    "edc.png": "0487b160d93bd63b2c6a2dc6465c360d913a13edb3fdda8122622ab9a3dcabb3",
    "nato.png": "ab92abd65c78cee89d481630a9af61b64aa08233b7b891977e1289604a30df2f",
    "hd1/edc.png": "a97887064d04275bb7a481b05008c07f01f3f1c95d33ff0e48cae77cf2593aa8",
    "hd1/nato.png": "18abb1bfe16d9a534d85975dde21bcfd4338ba0a67fa99e795b27957c72643ee",
}
COMMON = ("facesFitTheTextureWithoutOverlapping", "everyDrawnPixelIsPainted",
          "staysWithinTheActorHeight", "armsAndLegsArePaired")
EXTRA = ("staysWithinTheGeometryBudget", "bothLevelsHaveTheSameLimbs",
         "usesTheFullResolution", "marksShowFromEverySideAtBothLevels")
PAIRED_CLASSES = ("org/brokenaccord/client/SoldierDetail.class",
                  "org/brokenaccord/locomotion/client/PillagerLocomotion$History.class")


def paired_cases(folder, log):
    # Gradle prints the same short suite name for the two packages. A set would
    # erase the repeated methods, and a simple name cannot distinguish the XMLs.
    expected = Counter()
    counts = {}
    for package, params, chest in (
        ("", COMMON, "chestMarksDifferWithoutColor"),
        ("hd1.", COMMON + EXTRA, "chestMarksAreSmallAndDifferWithoutColor"),
    ):
        name = ROOT + package + "SoldierShapeTest"
        suite = ET.parse(folder / f"TEST-{name}.xml").getroot()
        cases = suite.findall("testcase")
        count = 2 * len(params) + 2
        require(suite.get("name") == name and len(cases) == int(suite.attrib["tests"]) == count
                and all(suite.get(k) == "0" for k in ("failures", "errors", "skipped"))
                and all(case.get("classname") == name and not any(case.find(k) is not None
                        for k in ("failure", "error", "skipped")) for case in cases), f"Incomplete {name}")
        labels = Counter(case.attrib["name"] for case in cases)
        for method in (chest, "limbsKeepTheVanillaPivots"):
            require(labels.pop(method + "()", 0) == 1, f"Missing {name} {method}")
            expected[method, ""] += 1
        factions = Counter()
        for label, multiplicity in labels.items():
            sides = re.findall(r"\b(?:NATO|EDC)\b", label)
            require(len(sides) == 1, f"Ambiguous {name} parameter")
            factions[sides[0]] += multiplicity
        for side in ("NATO", "EDC"):
            require(factions[side] == len(params), f"Wrong {name} faction coverage")
            expected.update((method, side) for method in params)
        counts[name] = count
    actual = Counter()
    for row in log.splitlines():
        event = re.fullmatch(r"SoldierShapeTest > (\w+)\([^)]*\)(?: > (.+))? PASSED", row.strip())
        if event:
            sides = re.findall(r"\b(?:NATO|EDC)\b", event[2] or "")
            require(len(sides) == int(event[2] is not None), "Unexpected soldier shape parameter")
            actual[event[1], sides[0] if sides else ""] += 1
    require(actual == expected, "Missing, repeated or unexpected shape method or faction")
    return counts


def packaged(jar):
    inventory = Counter(jar.namelist())
    require(all(inventory[name] == 1 for name in PAIRED_CLASSES), "Missing detail selection or gait history")
    prefix = ROOT.replace(".", "/")
    for variant in ("", "hd1/"):
        for name in ("SoldierLook", "SoldierShape"):
            require(inventory[prefix + variant + name + ".class"] == 1, "Missing or duplicate soldier model")
    for name, sha in PINS.items():
        path = TEXTURES + name
        require(inventory[path] == 1 and hashlib.sha256(jar.read(path)).hexdigest() == sha,
                f"Wrong or missing atlas {name}")
    return dict(PINS)


def review():
    folder = Path("evidence")
    record = json.loads((folder / "integration.json").read_text(encoding="utf-8"))
    identity = {key: os.environ[key] for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    require(all(record.get(k) == v for k, v in identity.items()) and record["suite"] == "main"
            and record["passed"] is True and record["start_scale"] == "full" and record["suite_exit"] == 0,
            "Expected successful Main evidence from this attempt")
    path = Path("main/build/libs/brokenaccord-0.1.0.jar")
    with path.open("rb") as stream:
        sha = hashlib.file_digest(stream, "sha256").hexdigest()
    require(record["packaged"] == {path.name: sha}, "Main jar changed since inspection")
    require(record["junit"].get(ROOT + "CasualtyLooksTest", 0) >= 4
            and record["junit"].get("org.brokenaccord.client.SoldierDetailTest", 0) >= 2,
            "Missing casualty identity or detail boundary tests")
    with ZipFile(path) as jar:
        textures = packaged(jar)
    cases = paired_cases(folder, (folder / "full.log").read_text(encoding="utf-8", errors="replace"))
    return dict(**identity, jar=sha, textures=textures, shapeCases=cases, visualReview="pending")


if __name__ == "__main__":
    hosted()
    Path("evidence/hd1-assets.json").write_text(json.dumps(review(), indent=2) + "\n", encoding="utf-8")
