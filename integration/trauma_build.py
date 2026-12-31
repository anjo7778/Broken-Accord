"""Hosted build evidence for optional Trauma. The gameplay clients never receive this jar."""
import json
import os
from pathlib import Path
import subprocess
import tomllib
from xml.etree import ElementTree as ET
from zipfile import ZipFile

from verify import EVIDENCE, digest, hosted, require

MAIN = Path("main/build/libs/brokenaccord-0.1.0.jar")
BUILD = Path("trauma/build")
JAR = BUILD / "libs/brokenaccord_trauma-0.1.0.jar"
PACKAGE = "org/brokenaccord/trauma/"
MOD = "brokenaccord_trauma"
CASES = {
    "onlyMatchingProjectileAndDamageKeys", "onlyPositiveOpposingDamageWhenEnabled",
    "splitDoesNotConsumeAnotherBurstOrHidePenetrationOrFollowUp",
    "exactTickAndRollingLimitsWithPartialBurst", "rejectedFloodCannotGrowHistory",
    "clientTickLiveCapAndExpiredBacklogAreIndependent",
}


def check_tests(directory):
    found = set()
    for path in directory.glob("TEST-*.xml"):
        suite = ET.parse(path).getroot()
        cases = suite.findall("testcase")
        require(len(cases) == int(suite.attrib["tests"]) and
                all(int(suite.attrib[k]) == 0 for k in ("skipped", "errors", "failures")),
                "Incomplete Trauma test report")
        for case in cases:
            require(all(case.find(k) is None for k in ("skipped", "failure", "error")),
                    "Unsuccessful Trauma test")
            if case.attrib["classname"] == "org.brokenaccord.trauma.ImpactBudgetTest":
                found.add(case.attrib["name"].removesuffix("()"))
    require(CASES <= found, "Missing Trauma controls: " + ", ".join(sorted(CASES - found)))
    return sorted(found)


def check_jars(main, companion):
    with ZipFile(main) as jar:
        names = jar.namelist()
        require(names.count("org/brokenaccord/BattleEffects.class") == 1
                and not any(name.startswith(PACKAGE) for name in names), "Main and Trauma must stay separate")
    with ZipFile(companion) as jar:
        names = jar.namelist()
        require(len(names) == len(set(names)) and jar.testzip() is None, "Corrupt or duplicate Trauma entries")
        classes = {name for name in names if name.endswith(".class")}
        require(all(name.startswith(PACKAGE) and "/" not in name[len(PACKAGE):]
                    and not name.endswith("Test.class") for name in classes)
                and not any(name.lower().endswith((".jar", ".so", ".dll", ".dylib")) for name in names),
                "Unexpected embedded code in Trauma")
        for name in ("Trauma", "Spray", "Spray$Drop", "TraumaConfig", "TraumaTrace", "ImpactBudget"):
            require(PACKAGE + name + ".class" in classes, "Missing Trauma class " + name)
        meta = tomllib.loads(jar.read("META-INF/neoforge.mods.toml").decode())
        require([m["modId"] for m in meta["mods"]] == [MOD], "Incorrect Trauma mod ID")
        deps = meta["dependencies"][MOD]
        require({d["modId"] for d in deps if d["type"] == "required"} == {"neoforge", "minecraft", "brokenaccord"},
                "Unexpected Trauma dependency contract")
    return {main.name: digest(main), companion.name: digest(companion)}


def main():
    hosted()
    run = {key: os.environ[key] for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    ordinary = json.loads((EVIDENCE / "integration.json").read_text())
    require(all(ordinary[key] == value for key, value in run.items()) and ordinary["suite"] == "main"
            and ordinary["passed"] is True and ordinary["start_scale"] == "full", "Unverified Main build")
    expected = ordinary["packaged"][MAIN.name]
    require(digest(MAIN) == expected and not BUILD.exists(), "Stale inputs before Trauma build")
    subprocess.run(["bash", "main/gradlew", "--no-daemon", "--console=plain", "--max-workers=2",
                    "-p", "trauma", "-PmainJar=" + str(MAIN.resolve(strict=True)), "clean", "build"], check=True)
    tests = check_tests(BUILD / "test-results/test")
    jars = check_jars(MAIN, JAR)
    require(jars[MAIN.name] == expected, "Ordinary jar changed during companion build")
    with (EVIDENCE / "trauma-build.json").open("x", encoding="utf-8") as output:
        json.dump(dict(run, sha256=jars, impactBudget=tests, gameplay="unverified"), output, indent=2)
    print(f"BA_TRAUMA_BUILD PASS main={expected} companion={jars[JAR.name]} tests={len(tests)} launch=false")


if __name__ == "__main__":
    main()
