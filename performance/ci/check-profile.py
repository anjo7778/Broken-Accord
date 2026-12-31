"""Validate a single hosted client log. Never treat a partial sample as acceptance."""
import json
import os
import sys
from roster_evidence import valid_roster
from target_evidence import valid_outcomes

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    sys.exit("Hosted Actions only")

variant, path, *output = sys.argv[1:]
if len(output) > 1:
    sys.exit("Usage: check-profile.py VARIANT LOG [M3_RECORD.json]")
owner = os.getenv("BA_TARGET_OWNER", "builtin")
if owner != "builtin":
    sys.exit(f"BA_PROFILE_BYPASS declared targeting owner={owner}. Exclude from built-in targeting comparisons.")
seconds = int(os.getenv("BA_PROFILE_SECONDS", "300"))
mode = os.getenv("BA_PROFILE_MODE", "survival")
if seconds not in (60, 300) or mode not in ("survival", "spectator"):
    sys.exit("Expected a 60 or 300 second sample in survival or spectator mode")
expected = {"baseline": (False, False), "lithium": (True, False),
            "targeting": (False, True), "both": (True, True)}
lithium, workers = expected[variant]
extras = {"sodium", "immediatelyfast", "entityculling", "ferritecore"}
trial = os.getenv("BA_OPTIONAL_OPTIMIZER", "none")
if trial != "none" and (trial not in extras or variant != "baseline" or output):
    sys.exit("Extra optimizer trials must stay separate from the four-way M3 matrix")
marker = "BA_PROFILE_RESULT "
with open(path, encoding="utf-8", errors="replace") as log:
    records = []
    layouts = 0
    for line in log:
        if marker in line:
            records.append(json.loads(line.split(marker, 1)[1]))
        if "BA_SPECTATOR_APPROACH layout=offset-v1 blocks=960" in line:
            layouts += 1
if len(records) != 1:
    sys.exit(f"Expected one integrated sample, got {len(records)}")
data = records[0]
print(json.dumps(data, sort_keys=True))
checks = {
    "variant": data["variant"] == variant,
    "isolated optimizer": all((data[k] != "absent") == (k == trial) for k in extras),
    "stable display": (not data["displayChanged"] and isinstance(data["vsync"], bool)
                       and bool(data.get("graphics")) and min(data[k] for k in (
                           "width", "height", "guiScale", "frameLimit", "renderDistance",
                           "simulationDistance", "entityDistance")) > 0),
    "sampling edges": (data.get("firstFrameGapMs", -1) >= 0 and data.get("lastFrameGapMs", -1) >= 0
                       and data["firstFrameGapMs"] + data["lastFrameGapMs"] < data["seconds"] * 1000),
    "long intervals": (0 <= data["ticksOver50Ms"] <= data["ticks"]
                       and 0 <= data["framesOver50Ms"] <= data["frames"]
                       and (data["ticksOver50Ms"] > 0) == (data["longestTickMs"] > 50)
                       and (data["framesOver50Ms"] > 0) == (data["longestFrameIntervalMs"] > 50)),
    "observed targeting path": data["targetingActivity"] == ("active" if workers else "absent"),
    "lithium": (data["lithium"] != "absent") == lithium,
    "provider": (data["brokenaccord_performance"] != "absent") == workers,
    "gameplay": all(data[k] != "absent" for k in ["neoforge", "brokenaccord", "tacz", "activeragdoll"]),
    "game mode": data["gameMode"] == mode,
    "completed": (data["end"] == "elapsed" and data["requestedSeconds"] == seconds
                  and data["seconds"] >= seconds and not data["paused"]),
    "active battle": valid_roster(data, allow_casualties=not output and
                                  os.getenv("BA_PROFILE_DRIVE") == "spectator-8"),
    "timings": all(data[k] > 0 for k in ["ticks", "frames", "frameIntervalP95Ms", "tickP95Ms"]),
    "worker failures": data["failed"] == 0,
    "live validation outcomes": valid_outcomes(data, workers),
    "worker limits": (1 <= data["workers"] <= 4 if workers else data["workers"] == 0),
    "queue samples": (0 <= data["peakQueued"] <= 8 * data["workers"]
                      and 0 <= data["longestQueuedTicks"] <= data["queuedTicks"] <= data["ticks"]
                      and (data["queuedTicks"] > 0) == (data["longestQueuedTicks"] > 0)
                      and (not data["queuedTicks"] or data["peakQueued"] > 0)),
    "in-flight batches": (0 <= data["initialPending"] <= data["peakPending"] <= (8 if workers else 0)
                          and 0 <= data["finalPending"] <= data["peakPending"]),
    "monotonic counters": all(data[k] >= 0 for k in ("accepted", "applied", "completed", "invalidated",
                                                    "expired", "rejected", "submittedTasks", "splitBatches")),
    "task counts": (0 <= data["splitBatches"] <= data["accepted"]
                    and data["accepted"] + data["splitBatches"] <= data["submittedTasks"]
                    <= data["accepted"] * data["workers"]),
    "worker activity": all((data[k] > 0) == workers for k in ["workers", "accepted", "applied"]),
}
failures = [k for k, ok in checks.items() if not ok]
if failures:
    sys.exit("Unusable sample: " + ", ".join(failures))
automatic = os.getenv("BA_PROFILE_DRIVE") == "spectator-8"
pilot = os.getenv("BA_PROFILE_DRIVE") == "approach-8"
if pilot:
    if (output or variant != "baseline" or trial != "none" or mode != "spectator" or seconds != 300
            or layouts != 1 or data.get("seed") != "21010074" or data.get("dimension") != "minecraft:overworld"
            or data.get("botsPerSide") != 8 or data.get("rosterTrace") != "verified"
            or data.get("startBattleTick") != 200 or data["heapLimit"] != 3840 * 1024 * 1024
            or data["peakSoldiers"] != 16 or data["frameLimit"] != 30
            or (data["width"], data["height"]) != (1280, 720)):
        sys.exit("Unexpected approach pilot conditions")
    minutes = data.get("approachMinutes")
    if not isinstance(minutes, list) or len(minutes) != 5:
        sys.exit("Incomplete approach pilot intervals")
    through = data["startBattleTick"]
    totals = dict.fromkeys(("orders", "localTargets", "providerTargets", "spectatorSeconds", "soldierDeaths"), 0)
    for index, row in enumerate(minutes, 1):
        fields = (*totals, "through", "elapsedMs", "matchId")
        if (not isinstance(row, dict) or any(type(row.get(k)) is not int for k in fields)
                or row["matchId"] != data["matchId"] or row["through"] <= through
                or not 60000 * index <= row["elapsedMs"] < 60000 * (index + 1)
                or row["elapsedMs"] > data["seconds"] * 1000
                or row["spectatorSeconds"] != row["through"] // 20 - through // 20
                or row["spectatorSeconds"] <= 0 or row["soldierDeaths"] <= 0
                or not 0 < row["localTargets"] <= row["orders"] or row["providerTargets"] != 0):
            sys.exit(f"Inactive or inconsistent approach minute {index}")
        for key in totals:
            totals[key] += row[key]
        through = row["through"]
    if through != data["endBattleTick"] or any(data["battle"].get(k) != v for k, v in totals.items()):
        sys.exit("Approach totals differ from the measured window")
    labels = {"ROLE": "spectator"}
elif "approachMinutes" in data or layouts:
    sys.exit("Approach pilot evidence cannot be reused in another fixture")
elif automatic:
    if (output or seconds != 60 or mode != "spectator" or data.get("battleWindow") != "aligned"
            or data.get("seed") != "21010074" or data.get("dimension") != "minecraft:overworld"
            or data.get("botsPerSide") != 8):
        sys.exit("Unexpected automatic spectator window")
    if workers and str(data["candidates"]) != os.getenv("BA_PROFILE_CANDIDATES", "1"):
        sys.exit("Observed candidate count differs from the requested short trial")
    labels = {"ROLE": "spectator"}
elif output:
    if seconds != 300:
        sys.exit("Short diagnostics cannot generate M3 records")
    # The fixture labels must agree with Main's deltas over exactly this timing window.
    if data.get("battleWindow") != "aligned":
        sys.exit("M3 requires matching round counters: " + str(data.get("battleWindow")))
    labels = {key: os.environ["BA_PROFILE_" + key].strip()
              for key in ("FIXTURE", "CAMERA", "RENDERER", "ROLE", "BOTS", "REPEAT")}
    if not all(labels.values()) or labels["BOTS"] not in ("8","16","32") or labels["REPEAT"] not in ("1","2","3"):
        sys.exit("Missing or invalid M3 fixture labels")
    allowed = ("spectator",) if mode == "spectator" else ("nato", "edc")
    if labels["ROLE"] not in allowed:
        sys.exit("Declared role does not match the observed game mode")
    if int(labels["BOTS"]) != data["botsPerSide"]:
        sys.exit("Observed squad setup differs from the fixture")
if output or automatic or pilot:
    # One active match and a stable round. Unexplained cancellations or a counter reset
    # invalidate the trial. A completed snapshot can await the next order tick at either edge.
    if (data["peakPending"] > 1 or data["initialPending"] + data["accepted"] !=
            data["completed"] + data["expired"] + data["finalPending"]):
        sys.exit("Unaccounted targeting batches in the single-match window")
    battle = data["battle"]
    if (battle["orders"] <= 0 or battle["orders"] != battle["fallbackScans"] + battle["providerTargets"]
            or not 0 <= battle["localTargets"] <= battle["fallbackScans"]
            or not 0 <= battle["providerTargets"] <= data["applied"]
            or (battle["providerTargets"] > 0) != workers):
        sys.exit("Inconsistent or absent targeting use in the measured interval")
    roles = {"nato": "natoPlayerSeconds", "edc": "edcPlayerSeconds", "spectator": "spectatorSeconds"}
    if battle["watcherSeconds"] != 0 or any((battle[field] > 0) != (role == labels["ROLE"])
                                             for role, field in roles.items()):
        sys.exit("Observed role differs from the fixture or includes HUD-only watching")
if output:
    data["fixture"] = labels
    data["commit"] = os.environ["GITHUB_SHA"]
    data["run"] = os.environ["GITHUB_RUN_ID"]
    data["attempt"] = os.environ["GITHUB_RUN_ATTEMPT"]
    data["targetOwner"] = owner
    with open(output[0], "x", encoding="utf-8") as record:
        json.dump(data, record, sort_keys=True, indent=2)
if output:
    print("BA_PROFILE_FULL_WINDOW")
else:
    print("BA_PROFILE_DIAGNOSTIC_ONLY")
