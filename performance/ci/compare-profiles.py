"""Compare one size and role across three matched four-way hosted trials."""
import json
import os
import sys
from roster_evidence import valid_roster
from target_evidence import OUTCOMES, valid_outcomes
from pathlib import Path
from statistics import median

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    sys.exit("Hosted Actions only")

variants = ("baseline", "lithium", "targeting", "both")
repeats = ("1", "2", "3")
if len(sys.argv) != 13:
    sys.exit("Supply exactly twelve successful M3 records")
samples = {}
identities = set()
common = ("commit", "gameMode", "seed", "dimension", "width", "height", "guiScale",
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
    workers = variant in ("targeting", "both")
    lithium = variant in ("lithium", "both")
    if ("approachMinutes" in data or data.get("battleWindow") != "aligned" or int(fixture["BOTS"]) != data["botsPerSide"]
            or data["requestedSeconds"] != 300 or data["seconds"] < 300 or data["end"] != "elapsed"
            or data["displayChanged"] or data["paused"] or not valid_roster(data) or data["failed"]
            or data["targetOwner"] != "builtin" or data["peakSoldiers"] <= 0 or not valid_outcomes(data, workers)
            or any(data[k] != "absent" for k in ("sodium", "immediatelyfast", "entityculling", "ferritecore"))
            or data["targetingActivity"] != ("active" if workers else "absent")
            or (data["lithium"] != "absent") != lithium
            or (data["brokenaccord_performance"] != "absent") != workers):
        sys.exit(f"Ineligible sample {key}")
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
summary = {"conditions": conditions, "variants": {}, "pairedDeltaMs": {}}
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

for left, right in (("lithium", "baseline"), ("targeting", "baseline"),
                    ("both", "lithium"), ("both", "targeting")):
    summary["pairedDeltaMs"][left + "_minus_" + right] = {
        k: [round(samples[left, i][k] - samples[right, i][k], 3) for i in repeats]
        for k in metrics
    }
print(json.dumps(summary, indent=2))
