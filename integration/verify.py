"""Battle CI evidence checks. Run from the repository root on GitHub-hosted Linux."""
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tomllib
import xml.etree.ElementTree as ET
from zipfile import ZipFile

SUITES = ("downloads", "main", "performance", "heavy", "mods", "combined")
EVIDENCE = Path("evidence")
PINS = {
    "tacz.jar": "b7e1ce718ae38d62fa20d50708038265128350c1f9b363c21ca084613c8d6ce1",
    "gore.jar": "ff2a28746a1a7b3cf465671832a931de8d69ab775cafe37450107d10b4fad05f",
}
PROVIDER = "brokenaccord-performance-1.0.0.jar"
BLOCKOUT = "assets/brokenaccord/equipment/blockout.properties"
# Minimum distinct test cases, including individual parameterized invocations.
JUNIT_MINIMUMS = {
    "ShotPolicyTest": 3, "BattleMenuTest": 4, "RiflemanTest": 4,
    "battlefield.BattlefieldPlanTest": 7, "battlefield.PresetTest": 4,
    "DeploymentLayoutTest": 1, "battlefield.SpawnPreviewTest": 5, "infantry.InfantryTacticsTest": 14,
    "infantry.SquadOrdersTest": 6, "squadcontroller.SquadControllerTest": 23,
    "squadruntime.SquadSessionTest": 10, "squadruntime.WalkingTerrainTest": 7,
    "client.editor.BattlefieldDraftTest": 10,
    "client.BattleMapTest": 9, "editorpreview.EditorPreviewServiceTest": 20,
    "editorgateway.EditorSessionGatewayTest": 25, "griddeployment.GridDeploymentTest": 20,
    "wavesampling.WaveSamplerTest": 23,
    "village.VillageBlueprintTest": 13,
    "villageadapter.VillageAdapterTest": 13, "terrainsampling.SamplingPolicyTest": 15,
    "placement.VillagePlacementTest": 15, "presetcatalog.PresetCatalogTest": 8,
    "botreload.BotReloadControllerTest": 27,
    "pathrecovery.PathRecoveryTest": 21,
    "cover.CoverSelectorTest": 27, "spawnreview.SpawnReviewTest": 24,
    "coversampling.CoverSamplerTest": 23, "firelane.FireLaneGuardTest": 45,
    "lanesampling.FriendlyLaneSamplerTest": 53, "lanesampling.BowFirstStepTest": 34,
    "locomotion.KinematicsTest": 7, "locomotion.LocomotionTest": 16, "locomotion.RigidPoseTest": 4,
    "locomotion.client.SoldierGaitTest": 11,
    "soak.SoakSessionTest": 4, "soak.SoakWindowsTest": 5,
    "tacmap.TacticalMapTest": 14, "tacmap.SectorCuesTest": 10, "tacmap.RegroupTest": 7,
    "equipment.KitCatalogTest": 11, "equipment.BlockoutTest": 4,
}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def hosted():
    require(os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.environ.get("RUNNER_OS") == "Linux", "GitHub-hosted Linux only")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_compat(suite, directory):
    expected = set(PINS)
    if suite == "combined":
        expected.add(PROVIDER)
    require({p.name for p in directory.glob("*.jar")} == expected, "Unexpected compatibility jar set")
    hashes = {name: digest(directory / name) for name in sorted(expected)}
    for name, pin in PINS.items():
        require(hashes[name] == pin, f"Wrong {name} digest")
    if suite == "combined":
        require(hashes[PROVIDER] == digest(Path("performance/build/libs") / PROVIDER),
                "Provider copy differs from the jar built in this job")
    return hashes


def check_blockout(jar, source):
    require(jar.namelist().count(BLOCKOUT) == 1, "Missing or duplicate equipment blockout")
    require(jar.read(BLOCKOUT) == source.read_bytes(), "Packaged blockout differs from source")


def map_labels(labels):
    # The renderer has English fallbacks. A working screenshot alone cannot
    # establish that the packaged translations exist and accept their arguments.
    for count, keys in enumerate((("inside", "unknown", "edge"),
                                 ("route_one", "route", "edge_short", "above", "below"),
                                 ("next", "edge_compact", "regroup_edge", "edge_block", "edge_blocks"),
                                 ("sector",))):
        for key in keys:
            value = labels.get("brokenaccord.mapview." + key)
            require(isinstance(value, str) and value.strip() and value.count("%s") == count,
                    f"Missing or inconsistent packaged map label {key}")


def inspect_jar(project):
    main = project == "main"
    filename = "brokenaccord-0.1.0.jar" if main else PROVIDER
    path = Path(project, "build/libs", filename)
    prefix = "org/brokenaccord/" if main else "dev/brokenaccord/performance/"
    classes = (("BrokenAccord", "Soldier", "Battle", "Weapons", "ShotPolicy", "Rifleman",
                "BrokenAccord$RoundSummary", "SoldierRoster", "SoldierRoster$Snapshot",
                "client/RiflemanRenderer", "client/RiflemanRenderer$StrideModel",
                "BattleMenu", "MenuController", "client/BattleClient", "client/ui/BattleUi",
                "client/editor/BattlefieldEditorScreen", "client/editor/BattlefieldMap",
                "client/editor/BattlefieldDraft", "client/editor/EditorGateway",
                "client/BattleMap", "client/BattleMap$Frame",
                "editorpreview/EditorPreviewService", "editorpreview/EditorPreviewService$Preview",
                "editorpreview/EditorPreviewService$Confirmed",
                "editorgateway/EditorSessionGateway", "editorgateway/EditorSessionGateway$Session",
                "DeploymentLayout", "griddeployment/GridDeployment", "griddeployment/GridDeployment$Batch",
                "wavesampling/WaveSampler", "wavesampling/ServerWaveSampler",
                "village/VillageBlueprint", "village/VillageBlueprint$Material",
                "villageadapter/VillageAdapter", "villageadapter/ServerArena",
                "terrainsampling/SamplingPolicy", "terrainsampling/ServerTerrainSampler",
                "placement/VillagePlacement", "presetcatalog/PresetCatalog",
                "presetcatalog/PresetCatalog$Listing", "presetcatalog/PresetCatalog$Summary",
                "botreload/BotReloadController", "botreload/ReloadAdapter", "botreload/ReloadAdapter$Observation",
                "pathrecovery/PathRecovery", "pathrecovery/PathRecovery$Memory", "pathrecovery/PathRecovery$Terrain",
                "squadcontroller/SquadController", "squadcontroller/SquadController$Order",
                "squadruntime/SquadRuntime", "squadruntime/SquadRuntime$Stats",
                "squadruntime/SquadSession", "squadruntime/WalkingTerrain",
                "cover/CoverSelector", "cover/CoverSelector$Memory",
                "coversampling/CoverSampler", "coversampling/CoverSampler$TerrainSnapshot",
                "firelane/FireLaneGuard", "firelane/FriendlyBody", "firelane/LaneDecision",
                "firelane/LaneSample", "firelane/Point3", "firelane/ShotSegment",
                "lanesampling/AllyMotion", "lanesampling/AllySnapshot", "lanesampling/EntitySnapshots",
                "lanesampling/FriendlyLaneSampler", "lanesampling/LaneRoster", "lanesampling/Sampling",
                "locomotion/Curves", "locomotion/Joint", "locomotion/Kinematics", "locomotion/Locomotion",
                "locomotion/Motion", "locomotion/Point", "locomotion/Pose", "locomotion/Rig",
                "locomotion/RigidPose", "locomotion/Rotation", "locomotion/UpperBody",
                "locomotion/client/PillagerLocomotion", "locomotion/client/PillagerLocomotion$Limbs",
                "locomotion/client/PillagerLocomotion$Outcome", "locomotion/client/SoldierGait",
                "tacmap/TacticalMap", "tacmap/SectorCues", "tacmap/Regroup",
                "client/mapview/MapLayout", "client/mapview/MapState", "client/mapview/TacticalMapPanel",
                "client/BrokenAccordClient", "equipment/KitCatalog", "equipment/Blockout") if main else
               ("TargetingApi", "TargetingEngine", "TargetingEngine$Validation", "PerformancePolicy", "TargetSearch",
                "TacticalPlan", "SquadRoutes", "VisibilityMemo"))
    with ZipFile(path) as jar:
        require(jar.testzip() is None, f"Corrupt {filename}")
        entries = jar.namelist()
        if main:
            check_blockout(jar, Path("main/src/main/resources") / BLOCKOUT)
            language = "assets/brokenaccord/lang/en_us.json"
            require(entries.count(language) == 1, "Missing or duplicate English language file")
            labels = json.loads(jar.read(language))
            require(labels.get("key.brokenaccord.battle_menu", "").strip(), "Missing packaged battle menu translation")
            map_labels(labels)
        for cls in classes:
            require(entries.count(prefix + cls + ".class") == 1, f"Missing or duplicate {cls}")
        for name in entries:
            require(not name.startswith(("org/brokenaccord/BattleGameTest",
                                         "org/brokenaccord/HostedShotScene",
                                         "org/brokenaccord/HostedIsolatedScene",
                                         "org/brokenaccord/HostedControlScene",
                                         "org/brokenaccord/HostedCombatScene",
                                         "org/brokenaccord/HostedPlayerCrossing",
                                         "org/brokenaccord/HostedPlayerMovement",
                                         "org/brokenaccord/MovementControls",
                                         "org/brokenaccord/MovementObserver",
                                         "org/brokenaccord/HostedPlayerPacing",
                                         "org/brokenaccord/HostedMatchPause",
                                         "org/brokenaccord/PacingTrace",
                                         "org/brokenaccord/HostedDeployment",
                                         "org/brokenaccord/HostedCapacity",
                                         "org/brokenaccord/HostedGait",
                                         "org/brokenaccord/HostedDetail",
                                         "org/brokenaccord/DetailDraw",
                                         "org/brokenaccord/DetailTiming",
                                         "org/brokenaccord/HostedEnemyLabels",
                                         "org/brokenaccord/LabelScene",
                                         "org/brokenaccord/LabelEvidence",
                                         "org/brokenaccord/HostedDeadline",
                                         "org/brokenaccord/SectorDeadlineGameTest",
                                         "org/brokenaccord/HostedSquadDeployment",
                                         "org/brokenaccord/HostedSquadTrial",
                                         "org/brokenaccord/HostedLaneTrial",
                                         "org/brokenaccord/HostedLanePair",
                                         "org/brokenaccord/HostedBotReload",
                                         "org/brokenaccord/smoke/",
                                         "org/brokenaccord/locomotion/Drive",
                                         "org/brokenaccord/locomotion/KinematicsTest",
                                         "org/brokenaccord/locomotion/LocomotionTest",
                                         "org/brokenaccord/locomotion/RigidPoseTest",
                                         "org/brokenaccord/locomotion/client/SoldierGaitTest",
                                         "org/brokenaccord/lanesampling/FriendlyLaneSamplerTest",
                                         "org/brokenaccord/spawnreview/",
                                         "org/brokenaccord/soak/",
                                         "org/brokenaccord/integration/",
                                         "dev/brokenaccord/performance/TargetingGameTests",
                                         "dev/brokenaccord/performance/BattleSoundChecks",
                                         "dev/brokenaccord/profile/",
                                         "dev/brokenaccord/capacity/",
                                         "dev/brokenaccord/" if main else "org/brokenaccord/"))
                    and name != "data/brokenaccord/structure/arena.nbt"
                    and not name.endswith(".jar"), f"Unexpected packaged file {name}")
        data = tomllib.loads(jar.read("META-INF/neoforge.mods.toml").decode())
        ident = "brokenaccord" if main else "brokenaccord_performance"
        require([mod["modId"] for mod in data["mods"]] == [ident], "Unexpected mod ID")
        required = {d["modId"] for d in data["dependencies"][ident] if d["type"] == "required"}
        require(required == {"minecraft", "neoforge"}, f"Unexpected required dependencies {required}")
    return {filename: digest(path)}


def qualified_cases(cls, labels, log):
    # Gradle's XML can reuse a display name such as "[1] 1" in six methods.
    # Match the entire multiset against the method-qualified events before counting.
    cases = set()
    suite = cls.rsplit(".", 1)[-1]
    pattern = re.compile(rf"^{re.escape(suite)} > (\w+\([^)]*\))(?: > (.+))? PASSED$")
    for line in log.splitlines():
        event = pattern.fullmatch(line.strip())
        if not event:
            continue
        key = (event[1], event[2] or event[1])
        require(key not in cases, f"Duplicate {cls} event")
        cases.add(key)
    xml = Counter(labels)
    passed = Counter(label for _, label in cases)
    require(xml == passed, f"{cls} XML labels differ from method-qualified passes "
            f"(XML {len(labels)}, passes {len(cases)}, unmatched XML {sum((xml - passed).values())}, "
            f"unmatched passes {sum((passed - xml).values())})")
    return cases


def junit(directory, log=""):
    counts = {}
    for path in directory.glob("TEST-*.xml"):
        suite = ET.parse(path).getroot()
        cases = suite.findall("testcase")
        require(len(cases) == int(suite.attrib["tests"])
                and all(int(suite.attrib[k]) == 0 for k in ("skipped", "errors", "failures")),
                f"Incomplete JUnit suite {path.name}")
        for case in cases:
            require(not any(case.find(k) is not None for k in ("failure", "error", "skipped")),
                    f"Unsuccessful test in {path.name}")
            name = case.attrib["classname"]
            counts.setdefault(name, []).append(case.attrib["name"])
    for name, labels in counts.items():
        distinct = set(labels)
        if name in ("org.brokenaccord.firelane.FireLaneGuardTest",
                    "org.brokenaccord.lanesampling.FriendlyLaneSamplerTest",
                    "org.brokenaccord.lanesampling.BowFirstStepTest") and (log or len(distinct) != len(labels)):
            distinct = qualified_cases(name, labels, log)
        counts[name] = distinct
    for cls, minimum in JUNIT_MINIMUMS.items():
        found = len(counts.get("org.brokenaccord." + cls, ()))
        require(found >= minimum, f"Expected at least {minimum} cases in {cls}, found {found}")
    return {name: len(cases) for name, cases in counts.items()}


def distinct_methods(log, suite, minimum, series):
    # JUnit XML counts invocations. Check each parameterized series independently.
    passed = {}
    pattern = re.compile(rf"^{re.escape(suite)} > (\w+)\(.* PASSED$")
    for line in log.splitlines():
        event = pattern.match(line.strip())
        if event:
            passed.setdefault(event[1], set()).add(line.strip())
    for method, count in series.items():
        require(len(passed.get(method, ())) >= count, f"Missing {suite} invocations for {method}")
    require(len(passed) >= minimum, f"Expected {minimum} distinct {suite} methods")
    return len(passed)


def spawn_review_methods(log):
    return distinct_methods(log, "SpawnReviewTest", 18, {
        "villageStaggerLeavesAGroundLevelGapFromTheObjective": 4,
        "openGroundExposesEverySlotAndLeavesEveryExitOpen": 4,
    })


FIRE_LANE_SERIES = {
    "allyWellOutsideTheLaneIsClear": 4, "touchingTheClearanceWaitsAndJustOutsideIsClear": 4,
    "allyCrossingIntoTheShotWaits": 4, "allyMovingAwayFromTheLaneIsClear": 4,
    "allyInTheLaneWaitsAndIsNamed": 2, "allyBehindTheTargetIsClear": 2,
    "allyTouchingTheAimPointWaits": 2, "allyRunningBackPastTheTargetWaits": 2,
    "allyBehindTheShooterIsClear": 2, "rifleCanFireShoulderToShoulder": 2,
    "sampleFromAnotherTickRechecks": 3,
}


LANE_SAMPLING_SERIES = {
    "allyInLaneHoldsBothWeapons": 4, "allyBesideLaneAllowsBothWeapons": 4,
    "crossingAllyHoldsBowButNotRifle": 4, "impossibleMotionIsRefused": 6,
    "missingMotionIsRefused": 2, "terminalFallIsOrdinaryMotion": 2,
    "absentPlayerIsLeftOut": 3, "inactiveShooterIsRefused": 3,
    "snapshotFromAnotherTickIsRefusedEvenIfDead": 2,
}


REPLACEMENT_RANKING = dict.fromkeys((
    "blockedCampHasNoChoice",
    "firstClearPositionStopsImmediately",
    "clearAlternativeBeatsAnExposedCamp",
    "fallbackMinimizesThreatsBeforeMaximizingNearestDistanceAndKeepsFirstTie",
    "unknownRayNeverProvesCover",
    "entireNineByNineFootprintCanBeExhaustedAtTheLimit",
    "fullCapacityScoresCompleteRostersWithinRayBudget",
    "rejectPartialMeasurements",
), 1)


BOW_FIRST_STEP_SERIES = {
    "allyBehindCloseTargetHoldsOnlyTheExtendedLane": 2,
    "recordedOvershootHoldsButAllyBesideItDoesNot": 1,
    "allyBetweenShooterAndTargetStillHolds": 1,
    "firesOnTheFirstSampleAfterTheAllyClears": 4,
    "laneIsOneTickAlongTheLaunchDirectionWithLiftAppliedOnce": 1,
    "onlyTargetsWithinTheFirstTickAreExtended": 5,
    "farShotIsUnchanged": 3,
    "verticalShotRunsOneTickStraightUpOrDown": 4,
    "allyWalkingIntoTheOvershootHolds": 2,
    "unknownMotionIsRefused": 2,
    "missingAllyIsRefused": 1,
    "unusableRosterIsRefused": 1,
    "sampleExpiresOnTheNextTick": 1,
    "invalidAimIsRecheckedAsForTheStandardBow": 5,
    "missingAimOrEyeIsRechecked": 1,
}


def fields(line):
    pairs = re.findall(r"\b(\w+)=([\w./-]+)", line)
    require(len(dict(pairs)) == len(pairs), "Duplicate evidence field")
    return dict(pairs)


def expect(values, **wanted):
    for key, value in wanted.items():
        require(values.get(key) == str(value), f"Expected {key}={value}, found {values.get(key)}")


def number(values, key):
    raw = values.get(key, "")
    require(raw.isdecimal(), f"Invalid or missing {key}")
    return int(raw)


def game_failures(lines):
    """Keep the failing fixture names in the summary without copying launcher messages."""
    known = {name.lower(): name for name in ("botBreakthrough", "controlledVolley",
                                             "replacementDeadlines", "controlledFront", "targetingApi")}
    failed = set()
    for line in lines:
        match = re.search(r"\[minecraft/LogTestReporter\]: (\w+) failed at ", line)
        if match and match[1].lower() in known:
            failed.add(known[match[1].lower()])
    return sorted(failed)


def game_count(log):
    started = re.findall(r"\b(\d+) tests are now running at position", log)
    finished = re.findall(r"\b(\d+) GAME TESTS COMPLETE\b", log)
    require(len(started) == 1 and started == finished and int(started[0]) > 0,
            f"Inconsistent GameTest counts, started {started}, finished {finished}")
    require(not re.search(r"\b[1-9]\d* required tests failed", log), "Required GameTest failed")
    return int(started[0])


def battle(suite, marker):
    compat = suite in ("mods", "combined")
    parallel = suite == "combined"
    result = re.search(r"\b(NATO|EDC) wins \| [^|]+ \| Sector ([12])/2 \|", marker)
    require(marker.startswith("BA_GAME_TEST PASS ") and result, "No winner on a two-sector route")
    winner, sector = result.groups()
    require(winner != "NATO" or sector == "2", "NATO win before the final sector")
    v = fields(marker)
    v.update(winner=winner, lastSector=int(sector), autonomousSweep=winner == "NATO")
    flag = str(compat).lower()
    expect(v, providerWorkers=2 if parallel else 0)
    expect(v, botsPerSide=8, slots="8/8", compat=flag, parallel=str(parallel).lower(),
           TaCZ=flag, activeragdoll=flag, soldierFallbacks=0,
           natoPlayerSeconds=0, edcPlayerSeconds=0, spectatorSeconds=0, watcherSeconds=0)
    for key in ("hits", "deaths", "fallbackScans", "rifleShots" if compat else "arrows"):
        require(number(v, key) > 0, f"No {key} in {suite}")
    expect(v, **({"arrows": 0} if compat else {"rifleShots": 0}))
    scans, local, used = (number(v, k) for k in ("fallbackScans", "localTargets", "providerTargets"))
    require(local <= scans and number(v, "orders") == scans + used, "Inconsistent targeting totals")
    if parallel:
        require(number(v, "submits") > 0 and number(v, "applied") >= used > 0,
                "No provider decisions used by soldiers")
    else:
        require(used == 0 and local > 0 and "local targeting" in marker, "Expected local targeting")
    return v


def neutral_checkpoints(log):
    ticks = [9, 169, 279, 322, 362, 402, 429, 445, 660]
    lines = re.findall(r"\bBA_NEUTRAL [^\r\n]*", log)
    require(len(lines) == len(ticks), "Incomplete or duplicate neutral checkpoints")
    initial = None
    for tick, line in zip(ticks, lines):
        expect(fields(line), tick=tick, lookup="same", uuidSame="true", removed="null",
               alive="true", side="null")
        health = re.search(r"\bhealth=(\d+(?:\.\d+)?)->(\d+(?:\.\d+)?)\s", line)
        require(health and float(health[1]) > 0 and health[1] == health[2],
                f"Invalid neutral health at tick {tick}")
        if initial is None:
            initial = health[1]
        require(health[1] == initial, f"Neutral baseline changed at tick {tick}")
    return ticks


def controlled_combat(log, suite):
    defense = ("BA_DEFENSE PASS scripted=true allyBlocked=2 neutralBlocked=2 enemyHurt=2 "
               "finalTicket=1 contestedTimeout=10")
    require(re.findall(r"\bBA_DEFENSE PASS [^\r\n]*", log) == [defense],
            "Expected both scripted damage controls and defensive endings")
    replacement = "BA_REPLACEMENT PASS deaths=2 pending=2 natoDelay=80 edcDelay=140 cost=1"
    require(re.findall(r"\bBA_REPLACEMENT PASS [^\r\n]*", log) == [replacement],
            "Expected one verified casualty replacement cycle")
    windows = re.findall(r"\bBA_REPLACEMENT_WINDOW [^\r\n]*", log)
    require(len(windows) == 1, "Expected one continuous replacement window")
    window = fields(windows[0])
    loss = number(window, "loss")
    processed = (loss // 5 + 1) * 5
    expect(window, first=processed + 80, second=processed + 140,
           contiguous=processed + 140 - loss, retries=0)
    volleys = re.findall(r"\bBA_VOLLEY PASS [^\r\n]*", log)
    require(len(volleys) == 1, "Expected one controlled volley")
    v = fields(volleys[0])
    require(re.fullmatch(r"[0-9]+(?:\.[0-9]+)?", v.get("damage", "")) is not None
            and 0 < float(v["damage"]) < 1000, "Missing live damage to the surviving target")
    if suite == "main":
        expect(v, compat="false", blocked="true", shots=0, ammo="bow", resupplies=0, delay=0)
        require(number(v, "arrows") > 0, "No controlled arrow")
    else:
        expect(v, compat="true", blocked="true", shots=31, ammo="30-29-0-30-29", arrows=0,
               resupplies=1)
        require(number(v, "delay") >= 50, "Rifle fired before the resupply delay")
    return {"replacement": fields(replacement), "window": window, "volley": v,
            "defense": fields(defense), "neutralTicks": neutral_checkpoints(log)}


def squad_routes(log):
    """Additional evidence for the optional two-worker GameTest after normal targeting checks."""
    oracle = "PASS shared route fields, directed oracle, movement, replacement and targeting"
    live = "BA_SQUAD_ROUTE PASS actors=2 steps=2 replay=false"
    rows = [line.strip() for line in re.findall(r"\bBA_SQUAD_ROUTE\b[^\r\n]*", log)]
    require(oracle in log and rows == [live], "Missing or inconsistent squad route observations")
    require(log.index(oracle) < log.index(live) < log.find("BA_VALIDATION passed "),
            "Unexpected squad route phase order")
    return {"actors": 2, "steps": 2, "replay": False, "scope": "stationary API comparison"}


def targeting(log, marker):
    # A Java main fixture can disappear from Gradle discovery without ever running.
    # The mandatory build must supply its own receipt before the live GameTest.
    sound = [line for line in log.splitlines() if "BA_SOUND_BUDGET" in line]
    require(sound == ["BA_SOUND_BUDGET PASS"]
            and log.index("BA_SOUND_BUDGET PASS") < log.find("BA_VALIDATION passed "),
            "Expected one BattleSoundChecks pass before live validation")
    require("PASS targeting geometry," in log and "PASS indexed ranking," in log
            and "PASS optional timing for delivered batches and worker tasks" in log
            and "PASS targeting tick wrap, recursive drain, callback failure and batch replacement" in log
            and "PASS grid pruning against sorted oracle, 12 layouts and 1/2/3 candidates" in log
            and "PASS redeployment timing, identity, continuity and world recovery" in log
            and "PASS frozen timing boundary and first roster fault" in log
            and "PASS casualty-only slot and world recovery" in log,
            "Missing targetingCheck output")
    # The plain Java oracle runs under targetingCheck, separately from the live
    # GameTest. Neither a successful Gradle build nor one marker proves both ran.
    oracle_rows = re.findall(r"\bBA_LOCAL_ORACLE\b[^\r\n]*", log)
    sight_rows = re.findall(r"\bBA_LOCAL_SIGHT\b[^\r\n]*", log)
    require(len(oracle_rows) == 1 and len(sight_rows) == 1,
            "Expected one local search oracle and one live wall check")
    oracle, sight = fields(oracle_rows[0]), fields(sight_rows[0])
    expect(oracle, maxRoster=2048, mismatches=0)
    require(number(oracle, "fullDistances") == number(oracle, "rosterEntries")
            == 2 * number(oracle, "distances") > 0
            and 0 < number(oracle, "predicates") < number(oracle, "fullPredicates")
            and 0 < number(oracle, "blockedNearest") <= number(oracle, "searches")
            and 0 < number(oracle, "selected") <= number(oracle, "searches"),
            "Inconsistent local search oracle work")
    # The same two actors are queried before, during and after a wall edit.
    expect(sight, open="true", blocked="true", restored="true", searches=3,
           selected=2, blockedNearest=1, distances=3, predicates=3, rosterEntries=6,
           bindings=1, boundPasses=1, boundSearches=3)
    return targeting_trial(log, marker, ranked=False) | {"localOracle": oracle, "localSight": sight}


def targeting_trial(log, marker, *, ranked):
    candidates, vetoes = (3, 20) if ranked else (1, 0)
    sight = re.findall(r"\bBA_VISIBILITY .*", log)
    require(len(sight) == 1 and sight[0].strip() == (
        "BA_VISIBILITY PASS positiveLive=true negativeCached=true directed=true "
        "moved=true invalidated=true expired=true"), "Missing or inconsistent live visibility checks")
    require("BA_SCALE=full live_roster=160 rounds_per_mode=20 workers=2" in log
            and "BA_VALIDATION passed " in log and re.search(r"\bBA_SYNC rounds=20\b", log),
            "Incomplete live targeting phases")
    checks = re.findall(r"BA_VALIDATION passed .*", log)
    require(len(checks) == 1, "Expected one initial validation record")
    expect(fields(checks[0]), workers=2, candidates=candidates, grid=0, adaptive=0, completed=4,
           applied=2, invalidated=6, invalidSeeker=1, invalidTarget=1, outsideRange=2,
           predicateVeto=2, alternateApplied=0, pending=0, expired=0, failed=0)
    require(marker.startswith("BA_TARGETING PASS "), "Missing targeting PASS")
    expect(fields(marker), mode="active", roster=160, rounds=20, applied=3202, mismatches=0,
           candidates=candidates, vetoes=vetoes, grid=0, adaptive=0)
    live = re.findall(r"live sync_ticks=.*", log)
    require(len(live) == 1, "Expected one live timing record")
    v = fields(live[0])
    expect(v, workers=2, candidates=candidates, grid=0, adaptive=0, applied=3202, completed=24,
           invalidSeeker=1, invalidTarget=1, outsideRange=2, predicateVeto=2 + vetoes,
           alternateApplied=vetoes, invalidated=6 + vetoes, pending=0, expired=0, failed=0,
           mismatches=0)
    for key in ("sync_ticks", "async_ticks", "sync_p95_us", "async_p95_us"):
        require(number(v, key) > 0, f"Missing live timing {key}")
    return v


def heavy(log):
    # Dispersed rosters may have soldiers with no opponent inside the search radius.
    expected = {(str(n), "false", "false", "false") for n in (1, 2, 4)}
    expected.update({("2", "true", "true", d) for d in ("true", "false")})
    expected.add(("2", "false", "false", "true"))
    rows = re.findall(r"^(?:BA_SCALE=\S+ soldiers=|synthetic_us ).*$", log, re.M)
    require(len(rows) == 2 * len(expected), "Incomplete synthetic comparison matrix")
    results = []
    for header, result in zip(rows[::2], rows[1::2]):
        config, stats = fields(header), fields(result)
        expect(config, BA_SCALE="full", soldiers=1024, warmup=30, samples=200, range=32)
        key = tuple(config[k] for k in ("workers", "adaptive", "grid", "dispersed"))
        require(key in expected, f"Unexpected or repeated configuration {key}")
        expected.remove(key)
        expect(stats, workers=key[0], accepted=230, completed=230, rejected=0, expired=0,
               failed=0, pending=0, mismatches=0)
        decisions = number(stats, "decisions")
        require(0 < decisions <= 204800 and (key[-1] == "true" or decisions == 204800),
                f"Unexpected decision count for {key}")
        results.append({"config": config, "stats": stats})
    return results


def smoke_outputs(build):
    scenes = ("HostedShotScene", "HostedIsolatedScene", "HostedControlScene", "HostedCombatScene",
              "HostedPlayerCrossing", "HostedDeployment", "HostedCapacity", "HostedGait", "HostedDeadline",
              "HostedPlayerMovement", "MovementControls", "MovementObserver",
              "HostedPlayerPacing", "PacingTrace", "HostedMatchPause",
              "HostedCapacityPhases",
              "HostedGaitPlayer", "HostedDetail", "DetailDraw", "DetailTiming",
              "HostedEnemyLabels", "LabelScene", "LabelEvidence",
              "HostedSquadDeployment")
    package = Path("org/brokenaccord/smoke")
    for source_set in ("main", "test"):
        ordinary = build / "classes/java" / source_set / package
        isolated = (*scenes, "HostedBotReload", "HostedSquadTrial", "HostedLaneTrial", "HostedLanePair",
                    "SectorDeadlineGameTest")
        require(not ordinary.exists() and not any(path for scene in isolated
                                                  for path in ordinary.parent.glob(f"{scene}*.class")),
                f"Smoke code leaked into ordinary {source_set} classes")
    outputs = {}
    # The mid-round quit helper and the deployment observer share a simple name.
    for name in ("HostedClientSmoke", "HostedMidRoundQuit", "smoke/HostedDeployment", "HostedAdvance",
                 "HostedLaneMotion", "HostedBootTrace", "FrameReview", "GaitReview",
                 "accessibility/HostedMenuChecks", "editor/HostedEditorChecks",
                 "player/HostedPlayerChecks", "gunplay/HostedGunplayChecks", "gunplay/TaczReader",
                 "gunplay/WeaponInput", "ragdoll/HostedRagdollChecks", "ragdoll/RagdollReview",
                 "gunplay/MovementRifle", "gunplay/PacingTrigger", "HostedPacingCamp",
                 "projectile/HostedProjectileChecks", "reload/HostedReloadChecks", "reload/ReloadInput",
                 "reload/ReloadReader", "isolated/IsolatedReview",
                 "late/HostedLateObservation", "late/LateReview",
                 "control/HostedRagdollControl", "control/ControlReview", "control/HostedRagdollStatus",
                 "control/HostedRagdollStatus$Sink", "control/HostedCombatObservation",
                 "control/CombatReview", *scenes):
        folder = package.parent if name in scenes or name.startswith("smoke/") else package
        path = build / "clientSmoke/classes" / folder / f"{name}.class"
        require(path.is_file() and path.stat().st_size > 0,
                f"Missing compileClientSmoke output for {name}")
        outputs[name] = digest(path)
    return outputs


def reload_signatures(output):
    """Only direct no-argument methods. A declaration cannot establish native bot behavior."""
    names = {"reload", "getSynReloadState", "getSynDrawCoolDown", "getSynShootCoolDown",
             "getSynIsBolting", "getSynBoltCoolDown", "needCheckAmmo"}
    signatures = {}
    for line in output.splitlines():
        match = re.fullmatch(r"\s*public (?:abstract |default )?([\w.$]+) (\w+)\(\);\s*", line)
        if match and match[2] in names:
            signatures[match[2]] = match[1]
    return signatures


def shot_api(path):
    """Report direct signatures in the pinned jar even if a client stops before the shot."""
    stack = "net.minecraft.world.item.ItemStack"
    signatures = {
        "api.item.IAmmo": (f"getIAmmoOrNull({stack})", f"getAmmoId({stack})"),
        "api.entity.IGunOperator": ("fromLivingEntity(net.minecraft.world.entity.LivingEntity)",
                                    "getSynReloadState()"),
        "entity.EntityKineticBullet": ("getGunId()",),
    }
    result = {}
    with ZipFile(path) as jar:
        language = "assets/tacz/lang/en_us.json"
        result["reloadTranslation"] = (language in jar.namelist()
                                       and b'"key.tacz.reload.desc"' in jar.read(language))
        for suffix, methods in signatures.items():
            name = "com.tacz.guns." + suffix
            if name.replace(".", "/") + ".class" not in jar.namelist():
                result[suffix] = None
                continue
            output = subprocess.run(["javap", "-public", "-classpath", str(path), name],
                                    capture_output=True, text=True, timeout=30, check=True).stdout
            result[suffix] = [method.split("(")[0] for method in methods if f" {method}" in output]
            if suffix == "api.entity.IGunOperator":
                result["operatorNoArgReturns"] = reload_signatures(output)
    print("BA_SHOT_API direct", json.dumps(result, sort_keys=True))
    return result


def gunplay_api(path):
    """Read the pinned jar without loading it. Only the client can prove the binding works."""
    api = "com.tacz.guns.api.item.IGun"
    output = subprocess.run(["javap", "-public", "-classpath", str(path), api],
                            capture_output=True, text=True, timeout=30, check=True).stdout
    methods = ("getIGunOrNull", "getGunId", "getCurrentAmmoCount", "hasBulletInBarrel", "getFireMode")
    stack = "(net.minecraft.world.item.ItemStack)"
    direct = [name for name in methods if f" {name}{stack}" in output]
    with ZipFile(path) as jar:
        language = "assets/tacz/lang/en_us.json"
        translated = language in jar.namelist() and b'"key.tacz.shoot.desc"' in jar.read(language)
    # Inherited methods and untranslated keys can still resolve at runtime.
    print(f"BA_GUNPLAY_API direct={','.join(direct)} shootTranslation={translated}")
    return {"directItemStackMethods": direct, "shootTranslation": translated}


def review(suite, compat, record):
    if suite in ("downloads", "mods", "combined"):
        record["compat"] = check_compat(suite, compat)
    if suite == "downloads":
        record["gunplay_api"] = gunplay_api(compat / "tacz.jar")
        record["shot_api"] = shot_api(compat / "tacz.jar")
        return
    log = (EVIDENCE / "full.log").read_text(encoding="utf-8", errors="replace")
    require(not any((EVIDENCE / f"{s}.log").exists() for s in ("small", "tiny")),
            "Reduced workload is diagnostic only")
    expected_builds = 1 if suite in ("heavy", "mods") else 2
    require(log.count("BUILD SUCCESSFUL") == expected_builds and "BUILD FAILED" not in log,
            f"Expected {expected_builds} successful Gradle invocations")
    if suite == "heavy":
        record["benchmarks"] = heavy(log)
        return
    if suite == "main":
        require("Broken Accord rules passed 13 checks." in log, "Missing rules pass")
        record["junit"] = junit(Path("main/build/test-results/test"), log)
        record["spawn_review_methods"] = spawn_review_methods(log)
        record["fire_lane_methods"] = distinct_methods(log, "FireLaneGuardTest", 25, FIRE_LANE_SERIES)
        record["lane_sampling_methods"] = distinct_methods(log, "FriendlyLaneSamplerTest", 32, LANE_SAMPLING_SERIES)
        record["bow_first_step_methods"] = distinct_methods(log, "BowFirstStepTest", 15, BOW_FIRST_STEP_SERIES)
        record["replacement_ranking_methods"] = distinct_methods(log, "ReplacementRankingTest", 8, REPLACEMENT_RANKING)
        record["client_smoke_classes"] = smoke_outputs(Path("main/build"))
        require(log.count("BA_VILLAGE_REGISTRY PASS materials=12") == 1,
                "Expected one live registry check for the 12 village block IDs")
        record["village_blocks"] = 12
    if suite in ("main", "performance", "combined"):
        record["packaged"] = inspect_jar("main" if suite == "main" else "performance")
    record["game_tests"] = game_count(log)
    path = ("performance/build/reports/brokenaccord/targeting.txt" if suite == "performance"
            else "main/build/reports/brokenaccord/battle.txt")
    marker = Path(path).read_text(encoding="utf-8").strip()
    require(marker and len(marker.splitlines()) == 1 and marker in log,
            "Expected one completion marker echoed by the current Gradle task")
    record["marker"] = marker
    if suite == "performance":
        record["metrics"] = targeting(log, marker)
        if os.environ.get("BA_ROUTE_CHECK") == "true":
            record["squad_routes"] = squad_routes(log)
    else:
        lifecycle = Path(path).with_name("lifecycle.txt").read_text(encoding="utf-8").strip()
        require(record["game_tests"] >= 4 and lifecycle in log
                and lifecycle == "BA_LIFECYCLE PASS controlled=true sectors=2 restarts=3",
                "Missing controlled sector transfer and three restarts")
        record["controlled_restarts"] = 3
        record["controlled_combat"] = controlled_combat(log, suite)
        record["metrics"] = battle(suite, marker)
        if not record["metrics"]["autonomousSweep"]:
            print("::notice::EDC held the line. No autonomous two-sector capture on this leg.")


def main(suite):
    hosted()
    require(suite in SUITES, "Unknown suite")
    compat = Path(os.environ["RUNNER_TEMP"]) / "compat"
    # Fresh checkout only. Never delete a previous attempt or relabel its evidence.
    for path in (EVIDENCE, Path("main/build"), Path("performance/build"), compat):
        require(not path.exists(), f"Existing output before launch: {path}")
    record = {k: os.environ[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    record.update(suite=suite, passed=False, start_scale=os.environ.get("START_SCALE", "full"))
    EVIDENCE.mkdir()
    try:
        code = subprocess.run(["bash", "ci/run.sh", suite], check=False).returncode
        record["suite_exit"] = code
        if code:
            for scale in ("full", "small", "tiny"):
                log = EVIDENCE / f"{scale}.log"
                if log.is_file():
                    with log.open(encoding="utf-8", errors="replace") as stream:
                        failures = game_failures(stream)
                    if failures:
                        record.setdefault("failed_game_tests", {})[scale] = failures
                        print(f"::error::{suite} / {scale} failed GameTests: {', '.join(failures)}")
            print(f"::error::{suite} failed with exit {code}. See the suite logs.")
            return code
        require(record["start_scale"] == "full", "Reduced run cannot pass this gate")
        review(suite, compat, record)
        record["passed"] = True
        print(f"BA_INTEGRATION PASS suite={suite} sha={record['GITHUB_SHA']}")
        return 0
    except Exception as error:
        record["error"] = str(error)
        raise
    finally:
        for path in (Path("main/build/reports/brokenaccord/battle.txt"),
                     Path("main/build/reports/brokenaccord/lifecycle.txt"),
                     Path("performance/build/reports/brokenaccord/targeting.txt"),
                     *Path("main/build/test-results/test").glob("TEST-*.xml")):
            if path.is_file():
                shutil.copyfile(path, EVIDENCE / path.name)
        (EVIDENCE / "integration.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            outcome = "PASS" if record["passed"] else "FAIL"
            print(f"\nIntegration **{suite} {outcome}** · {record['GITHUB_SHA']} · "
                  f"attempt {record['GITHUB_RUN_ATTEMPT']}", file=summary)
            for scale, failures in record.get("failed_game_tests", {}).items():
                print(f"\nFailed GameTests at {scale} scale — {', '.join(failures)}", file=summary)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
