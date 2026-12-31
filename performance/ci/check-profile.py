"""Validate a single hosted client log. Never treat a partial sample as acceptance."""
import json
import os
import sys
from profile_evidence import check_battle, check_fixture, check_sample, expected, extras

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
_, workers = expected[variant]
trial = os.getenv("BA_OPTIONAL_OPTIMIZER", "none")
if trial != "none" and (trial not in extras or variant != "baseline" or output):
    sys.exit("Extra optimizer trials must stay separate from the four-way M3 matrix")
def verify_warmup(row, evidence):
    fields = {"matchId", "previousSector", "sector", "advance", "due", "restored", "start",
              "warmupTicks", "waitTicks", "waitNanos", "live", "world"}
    if len(evidence) != 1 or not isinstance(evidence[0], dict) or set(evidence[0]) != fields:
        sys.exit("Missing or duplicate spectator warmup")
    proof = evidence[0]
    if any(type(x) is not int for x in proof.values()):
        sys.exit("Invalid spectator warmup fields")
    start, sector, advance = proof["start"], proof["sector"], proof["advance"]
    if (proof["matchId"] != row.get("matchId") or not 1 <= sector == row.get("startSector") <= 12
            or proof["warmupTicks"] != 200 or start != row.get("startBattleTick") or start - 200 != proof["waitTicks"]
            or proof["waitNanos"] < 0 or (proof["waitNanos"] > 0) != (proof["waitTicks"] > 0)
            or not 1 <= proof["live"] == proof["world"] <= 16 or proof["restored"] != proof["due"]
            or proof["due"] > start or (row.get("warmup", proof) != proof)):
        sys.exit("Inconsistent roster after warmup")
    if sector == 1:
        valid = advance == proof["due"] == 0
    else:
        valid = 0 < advance <= 200 and advance % 20 == 0 and proof["due"] == advance + 20
    if advance == 200:
        valid = valid and start == 220 and proof["previousSector"] == sector - 1 and proof["live"] >= 2
    else:
        valid = valid and start == 200 and proof["previousSector"] == sector
    if not valid:
        sys.exit("Invalid transfer after warmup")
    row["warmup"] = proof


marker = "BA_PROFILE_RESULT "
warm_marker = "BA_SPECTATOR_WARMUP "
warmups = []
started = False
with open(path, encoding="utf-8", errors="replace") as log:
    records = []
    layouts = 0
    for line in log:
        if warm_marker in line:
            if started or records:
                sys.exit("Late spectator warmup marker")
            warmups.append(json.loads(line.split(warm_marker, 1)[1]))
        if "BA_PROFILE_BEGIN " in line:
            started = True
        if marker in line:
            records.append(json.loads(line.split(marker, 1)[1]))
        if "BA_SPECTATOR_APPROACH layout=offset-v1 blocks=960" in line:
            layouts += 1
if len(records) != 1:
    sys.exit(f"Expected one integrated sample, got {len(records)}")
data = records[0]
if os.getenv("BA_PROFILE_DRIVE") in ("spectator-8", "approach-8"):
    verify_warmup(data, warmups)
print(json.dumps(data, sort_keys=True))
check_sample(data, variant, seconds, mode, trial,
             allow_casualties=not output and os.getenv("BA_PROFILE_DRIVE") == "spectator-8")
automatic = os.getenv("BA_PROFILE_DRIVE") == "spectator-8"
pilot = os.getenv("BA_PROFILE_DRIVE") == "approach-8"
if pilot:
    if (output or variant != "baseline" or trial != "none" or mode != "spectator" or seconds != 300
            or layouts != 1 or data.get("seed") != "21010074" or data.get("dimension") != "minecraft:overworld"
            or data.get("botsPerSide") != 8 or data.get("rosterTrace") != "verified"
            or data["heapLimit"] != 3840 * 1024 * 1024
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
    requested = os.getenv("BA_PROFILE_WORKERS")
    if requested:
        timing = data.get("providerTiming")
        fields = {"batches", "parts", "snapshotNanos", "submitNanos", "dispatchNanos",
                  "searchNanos", "applyNanos"}
        if (variant != "targeting" or requested not in ("2", "4") or str(data["workers"]) != requested
                or data["candidates"] != 1 or data["grid"] or data["adaptive"] or data["splitBatches"]
                or not isinstance(timing, dict) or set(timing) != fields
                or any(type(v) is not int or v <= 0 for v in timing.values())
                or timing["batches"] != data["completed"] or timing["parts"] != timing["batches"]):
            sys.exit("Invalid worker trial settings or timing counters")
    elif "providerTiming" in data:
        sys.exit("Unexpected worker timing in ordinary trial")
    # Whole-round combat and manual stop are independent of the measured deltas.
    stopped = data.get("cleanup")
    zero = ("targetingFailures", "soldierFallbacks", "arrowsFired",
            "remainingSoldiers", "remainingArrows", "worldSoldiers")
    if workers:
        zero += ("pending", "queued")
    counts = (*zero, "matchId", "natoDeployed", "edcDeployed", "rifleShots", "soldierDeaths")
    if (not isinstance(stopped, dict) or "error" in stopped
            or any(type(stopped.get(k)) is not int for k in counts)
            or stopped["matchId"] != data["matchId"] or stopped.get("winner") != "NONE"
            or stopped.get("inactive") is not True
            or stopped["natoDeployed"] != 8 or stopped["edcDeployed"] != 8
            or stopped["rifleShots"] <= 0 or stopped["soldierDeaths"] <= 0
            or any(stopped[k] != 0 for k in zero)
            or (not workers and ("pending" in stopped or "queued" in stopped))):
        sys.exit("Incomplete spectator combat or cleanup evidence")
    labels = {"ROLE": "spectator"}
elif output:
    if seconds != 300:
        sys.exit("Short diagnostics cannot generate M3 records")
    # The fixture labels must agree with Main's deltas over exactly this timing window.
    if data.get("battleWindow") != "aligned":
        sys.exit("M3 requires matching round counters: " + str(data.get("battleWindow")))
    labels = {key: os.environ["BA_PROFILE_" + key].strip()
              for key in ("FIXTURE", "CAMERA", "RENDERER", "ROLE", "BOTS", "REPEAT")}
    check_fixture(data, labels)
if output or automatic or pilot:
    check_battle(data, labels, workers)
activity = os.getenv("BA_PROFILE_ACTIVITY", "false")
if activity == "true":
    if (not automatic or output or pilot or trial != "none" or os.getenv("BA_PROFILE_WORKERS")
            or variant not in ("baseline", "targeting")):
        sys.exit("Activity sampling requires an isolated short spectator trial")
    from activity_evidence import check_activity
    check_activity(data)
elif activity != "false" or "activity" in data:
    sys.exit("Unexpected activity sampling")
from local_evidence import check_local
check_local(data, os.getenv("BA_PROFILE_LOCAL_SEARCH", "off"))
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
