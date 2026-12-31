"""Compare one size and role across three matched four-way hosted trials."""
import json
import os
import sys
from profile_evidence import check_battle, check_fixture, check_sample, expected
from target_evidence import OUTCOMES
from pathlib import Path
from statistics import median

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    sys.exit("Hosted Actions only")

variants = tuple(expected)
repeats = ("1", "2", "3")
if len(sys.argv) != 13:
    sys.exit("Supply exactly twelve successful M3 records")
samples = {}
identities = set()
common = ("commit", "gameMode", "seed", "dimension", "startSector", "width", "height", "guiScale",
          "frameLimit", "vsync", "renderDistance", "simulationDistance", "entityDistance", "graphics",
          "processors", "heapLimit", "java", "neoforge", "brokenaccord", "tacz", "activeragdoll")
conditions = {}
for filename in sys.argv[1:]:
    data = json.loads(Path(filename).read_text(encoding="utf-8"))
    if data["sampleId"] in identities:
        sys.exit("A sample was reused across trials")
    identities.add(data["sampleId"])
    variant = data["variant"]
    fixture = dict(data["fixture"])
    repeat = fixture.pop("REPEAT")
    key = variant, repeat
    if variant not in variants or repeat not in repeats or key in samples:
        sys.exit(f"Unexpected or duplicate trial {key}")
    lithium, workers = expected[variant]
    if ("approachMinutes" in data or data.get("battleWindow") != "aligned"
            or data["targetOwner"] != "builtin" or not data["sampleId"]):
        sys.exit(f"Ineligible sample {key}")
    # Recheck the downloaded record itself before comparing its configuration.
    check_sample(data, variant, 300, data["gameMode"])
    check_fixture(data, data["fixture"])
    check_battle(data, fixture, workers)
    values = {field: data[field] for field in common}
    values["fixture"] = fixture
    if workers:
        values.update(providerVersion=data["brokenaccord_performance"])
        values.update({setting: data[setting] for setting in ("workers", "adaptive", "grid", "candidates")})
    if lithium:
        values["lithiumVersion"] = data["lithium"]
    for name, value in values.items():
        if conditions.setdefault(name, value) != value:
            sys.exit(f"Cannot match {key}: different {name}")
    samples[key] = data

metrics = ("tickP95Ms", "frameIntervalP95Ms")
summary = {"conditions": conditions, "variants": {}, "pairedDeltaMs": {}, "pairedTrials": {}}
for variant in variants:
    rows = [samples[variant, r] for r in repeats]
    summary["variants"][variant] = {
        "medianOfP95Ms": {k: median(row[k] for row in rows) for k in metrics},
        "tickBudgetExceeded": any(row["tickP95Ms"] > 50 for row in rows),
        "processCpuSeconds": [row.get("processCpuSeconds") for row in rows],
        "rosterEvidence": [{k: row.get(k) for k in ("sampleId", "matchId", "rosterTrace",
                            "startBattleTick", "endBattleTick", "startSector", "endSector",
                            "rosterBoundary", "postWindowTicks", "rosterObservedThroughTick",
                            "emptyPolls", "emptyPollTicks", "redeploymentPolls",
                            "unexpectedEmptyPolls", "redeployments")} for row in rows],
        "medianOnePercentLowFps": median(row["onePercentLowFps"] for row in rows),
        "runs": [{k: row[k] for k in (*metrics, "run", "attempt", "ticks", "frames", "peakSoldiers",
                 "sampleId", "onePercentLowFps", "tickP50Ms", "tickP99Ms", "frameIntervalP50Ms",
                 "frameIntervalP99Ms", "sampledHeapBytes", "peakPending", "peakQueued", "accepted", "applied",
                 "initialPending", "finalPending", "queuedTicks", "longestQueuedTicks",
                 "ticksOver50Ms", "longestTickMs", "framesOver50Ms", "longestFrameIntervalMs",
                 "firstFrameGapMs", "lastFrameGapMs",
                 "invalidated", *OUTCOMES, "submittedTasks", "splitBatches", "completed",
                 "expired", "rejected", "battle")} for row in rows],
    }


def paired_trial(left, right, repeat):
    # Compare the actual work alongside each timing pair. An order that requires
    # a local scan counts even if that scan finds no valid target.
    a, b = left["battle"], right["battle"]
    cpu_a, cpu_b = left.get("processCpuSeconds"), right.get("processCpuSeconds")
    return {
        "repeat": repeat,
        "leftSample": left["sampleId"],
        "rightSample": right["sampleId"],
        "delta": {
            "onePercentLowFps": round(left["onePercentLowFps"] - right["onePercentLowFps"], 3),
            "processCpuSeconds": None if None in (cpu_a, cpu_b) else round(cpu_a - cpu_b, 3),
            "sampledHeapBytes": left["sampledHeapBytes"] - right["sampledHeapBytes"],
            "startBattleTick": left["startBattleTick"] - right["startBattleTick"],
            "ticks": left["ticks"] - right["ticks"],
            "endSector": left["endSector"] - right["endSector"],
            "orders": a["orders"] - b["orders"],
            "fallbackPercentagePoints": round(100 * (a["fallbackScans"] / a["orders"]
                                                       - b["fallbackScans"] / b["orders"]), 3),
        },
    }


for left, right in (("lithium", "baseline"), ("targeting", "baseline"),
                    ("both", "lithium"), ("both", "targeting")):
    name = left + "_minus_" + right
    summary["pairedDeltaMs"][name] = {
        k: [round(samples[left, i][k] - samples[right, i][k], 3) for i in repeats]
        for k in (*metrics, "tickP99Ms", "frameIntervalP99Ms")
    }
    summary["pairedTrials"][name] = [
        paired_trial(samples[left, i], samples[right, i], i) for i in repeats
    ]
print(json.dumps(summary, indent=2, allow_nan=False))
