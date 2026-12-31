"""Recheck a hosted four-way group or a separate one-versus-three candidate pair. Never produce M3 records."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    sys.exit("Hosted Actions only")

variants = ("baseline", "lithium", "targeting", "both")
pair = sys.argv[1:2] == ["--ranked-pair"]
if pair and len(sys.argv) != 4:
    sys.exit("Supply targeting artifacts in candidate order: 1, 3")
if not pair and len(sys.argv) != 5:
    sys.exit("Supply four spectator artifact directories from this attempt")
origin = {k: os.environ["GITHUB_" + k] for k in ("SHA", "RUN_ID", "RUN_ATTEMPT")}
validator = Path(__file__).resolve().with_name("check-profile.py")
env = dict(os.environ, BA_PROFILE_MODE="spectator", BA_PROFILE_DRIVE="spectator-8",
           BA_PROFILE_SECONDS="60", BA_TARGET_OWNER="builtin", BA_OPTIONAL_OPTIMIZER="none")


def read_sample(directory, candidates=None):
    trace = directory / "trace.log"
    text = trace.read_text(encoding="utf-8")
    starts = re.findall(r"BA_PROFILE_BEGIN variant=(\w+) mode=spectator seconds=60\b", text)
    if (len(starts) != 1 or starts[0] not in variants or "BA_SPECTATOR_FAILED" in text
            or text.count("BA_SPECTATOR_FRONT sector=1 sectors=12") != 1
            or len(re.findall(r"BA_SPECTATOR_DONE bots=8 sectors=12 warmup=200 "
                              r"lastSector=(?:[1-9]|1[0-2]) end=elapsed\b", text)) != 1):
        sys.exit("Incomplete spectator launch")
    variant = starts[0]
    if candidates is not None and variant != "targeting":
        sys.exit("Ranked pair requires targeting alone in both jobs")
    expected = env if candidates is None else dict(env, BA_PROFILE_CANDIDATES=str(candidates))
    check = subprocess.run([sys.executable, "-B", validator, variant, trace],
                           env=expected, capture_output=True, text=True, timeout=20)
    if check.returncode:
        sys.exit(f"{variant} trace rejected: {check.stderr.strip()}")
    receipt = "BA_SPECTATOR_VERIFIED " + " ".join((*origin.values(), variant)) + "\n"
    if (directory / "validation.log").read_text(encoding="utf-8") != check.stdout + receipt:
        sys.exit(f"{variant} validation or attempt differs")
    row = json.loads(check.stdout.splitlines()[0])
    if (row.get("rosterTrace") != "verified" or row["startBattleTick"] != 200
            or row["peakSoldiers"] > 16 or not row["sampleId"]):
        sys.exit(f"{variant} requires a verified 8v8 window after warmup")
    if row["heapLimit"] != 3840 * 1024 * 1024:
        sys.exit(f"{variant} did not use the 3840 MiB diagnostic heap limit")
    return row


common = ("gameMode", "seed", "dimension", "botsPerSide", "startSector", "width", "height",
          "guiScale", "frameLimit", "vsync", "renderDistance", "simulationDistance", "entityDistance",
          "graphics", "processors", "heapLimit", "java", "neoforge", "brokenaccord", "tacz", "activeragdoll")


def compare_ranked(single, ranked):
    if single["sampleId"] == ranked["sampleId"]:
        sys.exit("Reused ranked sample")
    settings = (*common, "brokenaccord_performance", "workers", "grid", "adaptive")
    for key in settings:
        if single[key] != ranked[key]:
            sys.exit(f"Cannot match ranked pair: different {key}")
    for row in (single, ranked):
        if (row["grid"] or row["adaptive"] or row["peakSoldiers"] != 16
                or row["startSector"] != 1 or row["frameLimit"] != 30
                or (row["width"], row["height"]) != (1280, 720)
                or row["splitBatches"] or row["onePercentLowFps"] <= 0):
            sys.exit("Unexpected ranked pair settings or workload")
    # Applied proposals can include actors without an order. Count fallback searches
    # from Main directly. Neither failed proposals nor alternates measure scans saved.
    def fallback_percent(row):
        return 100 * row["battle"]["fallbackScans"] / row["battle"]["orders"]

    differences = {k: round(ranked[k] - single[k], 3) for k in (
        "tickP95Ms", "tickP99Ms", "frameIntervalP95Ms", "frameIntervalP99Ms", "onePercentLowFps")}
    differences["fallbackPercentagePoints"] = round(fallback_percent(ranked) - fallback_percent(single), 3)
    return dict(scope="hosted ranked targeting diagnostic only", origin=origin,
                conditions={k: single[k] for k in settings},
                alternateObserved=ranked["alternateApplied"] > 0,
                fallbackPercent={key: round(fallback_percent(row), 3)
                                 for key, row in (("single", single), ("ranked", ranked))},
                rankedMinusSingle=differences, single=single, ranked=ranked)


if pair:
    result = compare_ranked(read_sample(Path(sys.argv[2]), 1), read_sample(Path(sys.argv[3]), 3))
    print(json.dumps(result, indent=2, allow_nan=False))
    sys.exit(0)

samples = {}
conditions = {}
identities = set()
for directory in sys.argv[1:]:
    row = read_sample(Path(directory))
    variant = row["variant"]
    if variant in samples or row["sampleId"] in identities:
        sys.exit("Duplicate spectator sample or variant")
    identities.add(row["sampleId"])
    settings = {k: row[k] for k in common}
    if variant in ("targeting", "both"):
        settings.update({k: row[k] for k in ("brokenaccord_performance", "workers", "grid",
                                             "adaptive", "candidates")})
    if variant in ("lithium", "both"):
        settings["lithium"] = row["lithium"]
    for key, value in settings.items():
        if conditions.setdefault(key, value) != value:
            sys.exit(f"Cannot match {variant}: different {key}")
    samples[variant] = row

deltas = {}
for left, right in (("lithium", "baseline"), ("targeting", "baseline"),
                    ("both", "lithium"), ("both", "targeting")):
    deltas[left + "_minus_" + right] = {
        k: round(samples[left][k] - samples[right][k], 3)
        for k in ("tickP95Ms", "frameIntervalP95Ms")}
print(json.dumps(dict(scope="hosted spectator diagnostic only", origin=origin, conditions=conditions,
                      observedDeltaMs=deltas, variants=samples), indent=2, allow_nan=False))
