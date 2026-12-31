"""Apply the same observer checks during capture and after hosted artifact transfer."""
from math import ceil, isfinite
import sys
from roster_evidence import valid_roster
from target_evidence import valid_outcomes

expected = {"baseline": (False, False), "lithium": (True, False),
            "targeting": (False, True), "both": (True, True)}
extras = {"sodium", "immediatelyfast", "entityculling", "ferritecore"}


def timings(data):
    # Match IntegratedProfile.Times. A duration greater than 50 ms lands strictly
    # above the 50.0 bin, so the exact stall count constrains every nearest rank.
    for clock, total, peak in (("tick", "ticks", "longestTickMs"),
                               ("frameInterval", "frames", "longestFrameIntervalMs")):
        count, over, longest = data.get(total), data.get(total + "Over50Ms"), data.get(peak)
        if (type(count) is not int or count <= 0 or type(over) is not int or not 0 <= over <= count
                or type(longest) not in (int, float) or not isfinite(longest) or longest <= 0
                or (over > 0) != (longest > 50)):
            return False
        # The raw maximum is in milliseconds. Restore nanoseconds before rounding
        # upward, retaining the histogram's ten-second overflow bin.
        nanos = round(min(10_000, longest) * 1_000_000)
        upper = ((nanos + 99_999) // 100_000) / 10
        previous = 0
        for p in (50, 95, 99):
            value = data.get(f"{clock}P{p}Ms")
            rank = ceil(count * (p / 100))
            if (type(value) not in (float, int) or not 0 < value <= upper
                    or value < previous or round(value * 10) / 10 != value
                    or (value > 50) != (rank > count - over)):
                return False
            previous = value
        if clock == "frameInterval":
            low = data.get("onePercentLowFps")
            if type(low) not in (float, int) or not isfinite(low) or low <= 0:
                return False
            # The slowest 1% average cannot fall below p99 or exceed the upper bin.
            if not previous - 1e-8 <= 1000 / low <= upper + 1e-8:
                return False
    return True


def check_sample(data, variant, seconds, mode, trial="none", *, allow_casualties=False):
    lithium, workers = expected[variant]
    checks = {
        "variant": data["variant"] == variant,
        "isolated optimizer": all(isinstance(data.get(k), str) and data[k].strip()
                                  and (data[k] != "absent") == (k == trial) for k in extras),
        "stable display": (not data["displayChanged"] and isinstance(data["vsync"], bool)
                           and bool(data.get("graphics")) and min(data[k] for k in (
                               "width", "height", "guiScale", "frameLimit", "renderDistance",
                               "simulationDistance", "entityDistance")) > 0),
        "sampling edges": (data.get("firstFrameGapMs", -1) >= 0 and data.get("lastFrameGapMs", -1) >= 0
                           and data["firstFrameGapMs"] + data["lastFrameGapMs"] < data["seconds"] * 1000),
        "timings and long intervals": timings(data),
        "observed targeting path": data["targetingActivity"] == ("active" if workers else "absent"),
        "lithium": (data["lithium"] != "absent") == lithium,
        "provider": (data["brokenaccord_performance"] != "absent") == workers,
        "gameplay": all(data[k] != "absent" for k in ["neoforge", "brokenaccord", "tacz", "activeragdoll"]),
        "game mode": data["gameMode"] == mode,
        "completed": (data["end"] == "elapsed" and data["requestedSeconds"] == seconds
                      and isfinite(data["seconds"]) and data["seconds"] >= seconds and not data["paused"]),
        "active battle": valid_roster(data, allow_casualties=allow_casualties),
        "worker failures": data["failed"] == 0,
        "live validation outcomes": valid_outcomes(data, workers),
        "worker limits": (1 <= data["workers"] <= 4 if workers else data["workers"] == 0),
        "queue samples": (0 <= data["peakQueued"] <= 8 * data["workers"]
                          and 0 <= data["longestQueuedTicks"] <= data["queuedTicks"] <= data["ticks"]
                          and (data["queuedTicks"] > 0) == (data["longestQueuedTicks"] > 0)
                          and (not data["queuedTicks"] or data["peakQueued"] > 0)),
        "in-flight batches": (0 <= data["initialPending"] <= data["peakPending"] <= (8 if workers else 0)
                              and 0 <= data["finalPending"] <= data["peakPending"]),
        "monotonic counters": all(type(data[k]) is int and data[k] >= 0 for k in (
            "workers", "accepted", "applied", "completed", "invalidated", "expired", "rejected",
            "submittedTasks", "splitBatches", "initialPending", "finalPending", "peakPending",
            "peakQueued", "queuedTicks", "longestQueuedTicks", "failed")),
        "task counts": (0 <= data["splitBatches"] <= data["accepted"]
                        and data["accepted"] + data["splitBatches"] <= data["submittedTasks"]
                        <= data["accepted"] + data["splitBatches"] * (data["workers"] - 1)),
        "worker activity": all((data[k] > 0) == workers for k in ["workers", "accepted", "applied"]),
    }
    failures = [k for k, ok in checks.items() if not ok]
    if failures:
        sys.exit("Unusable sample: " + ", ".join(failures))


def paired_trial(left, right):
    # Compare the actual work alongside each timing pair. An order that requires
    # a local scan counts even if that scan finds no valid target.
    a, b = left["battle"], right["battle"]
    cpu_a, cpu_b = left.get("processCpuSeconds"), right.get("processCpuSeconds")
    return {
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


def timed_empty_ticks(data):
    """Only use validated traces. Count [advance, due) inside (start, end]."""
    stop = data["endBattleTick"] + 1
    transfers = sum(min(stop, gap["due"]) - gap["advance"] for gap in data["redeployments"])
    # Casualty intervals, when permitted, must finish in the measured window.
    casualties = sum(gap["emptyTicks"] for gap in data.get("casualtyGaps", []))
    return {"redeployment": transfers, "casualties": casualties}


def check_resources(data):
    heap, limit = data.get("sampledHeapBytes"), data.get("heapLimit")
    if type(heap) is not int or type(limit) is not int or not 0 < heap <= limit:
        sys.exit("Missing or inconsistent sampled heap")
    cpu = data.get("processCpuSeconds")
    if cpu is not None and (type(cpu) not in (float, int) or not isfinite(cpu) or cpu < 0):
        sys.exit("Invalid process CPU duration")


def check_fixture(data, labels):
    check_resources(data)
    mode = data["gameMode"]
    if mode not in ("spectator", "survival"):
        sys.exit("Invalid profile game mode")
    keys = {"FIXTURE", "CAMERA", "RENDERER", "ROLE", "BOTS", "REPEAT"}
    if set(labels) != keys or any(not isinstance(v, str) or not v.strip() for v in labels.values()):
        sys.exit("Missing or invalid M3 fixture labels")
    if labels["BOTS"] not in ("8", "16", "32") or labels["REPEAT"] not in ("1", "2", "3"):
        sys.exit("Missing or invalid M3 fixture labels")
    allowed = ("spectator",) if mode == "spectator" else ("nato", "edc")
    if labels["ROLE"] not in allowed:
        sys.exit("Declared role does not match the observed game mode")
    if int(labels["BOTS"]) != data["botsPerSide"]:
        sys.exit("Observed squad setup differs from the fixture")
    if data.get("rosterTrace") != "verified" or data["peakSoldiers"] > 2 * data["botsPerSide"]:
        sys.exit("M3 requires verified roster coverage within the configured slots")
    # The single spectator is alive at every 20-tick count. Survival can include
    # respawn gaps, so only bound the accumulated live time for faction trials.
    possible = data["endBattleTick"] // 20 - data["startBattleTick"] // 20
    battle = data["battle"]
    if ((mode == "spectator" and battle["spectatorSeconds"] != possible)
            or battle["natoPlayerSeconds"] + battle["edcPlayerSeconds"] > possible):
        sys.exit("Role time disagrees with the battle clock")


def check_battle(data, labels, workers):
    # One active match and a stable round. Unexplained cancellations or a counter reset
    # invalidate the trial. A completed snapshot can await the next order tick at either edge.
    if (data["peakPending"] > 1 or data["initialPending"] + data["accepted"] !=
            data["completed"] + data["expired"] + data["finalPending"]):
        sys.exit("Unaccounted targeting batches in the single-match window")
    battle = data["battle"]
    if any(type(value) is not int or value < 0 for value in battle.values()):
        sys.exit("Invalid battle counters")
    if (battle["orders"] <= 0 or battle["orders"] != battle["fallbackScans"] + battle["providerTargets"]
            or not 0 <= battle["localTargets"] <= battle["fallbackScans"]
            or not 0 <= battle["providerTargets"] <= data["applied"]
            or (battle["providerTargets"] > 0) != workers):
        sys.exit("Inconsistent or absent targeting use in the measured interval")
    roles = {"nato": "natoPlayerSeconds", "edc": "edcPlayerSeconds", "spectator": "spectatorSeconds"}
    if battle["watcherSeconds"] != 0 or any((battle[field] > 0) != (role == labels["ROLE"])
                                             for role, field in roles.items()):
        sys.exit("Observed role differs from the fixture or includes HUD-only watching")
