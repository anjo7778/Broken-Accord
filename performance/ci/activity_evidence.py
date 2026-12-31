"""Reconcile twelve activity intervals with an already checked hosted spectator sample."""
import sys

PERIOD = 5_000_000_000
EVENTS = ("soldierDeaths", "soldierReplacements", "rifleShots", "spawnCollisionChecks",
          "spawnEntityQueries", "navigationRequests")
BATTLE = (*EVENTS, "orders", "fallbackScans", "providerTargets")
TOTALS = ("ticks", "frames", "ticksOver50Ms", "framesOver50Ms", "queuedTicks")


def nonnegative(row, keys):
    return all(type(row.get(k)) is int and row[k] >= 0 for k in keys)


def valid_times(row, name):
    size = name + "s"
    percentiles = [name + kind + "Nanos" for kind in ("P95", "P99", "Max")]
    counts = [size + f"Over{ms}Ms" for ms in (40, 50)]
    if not nonnegative(row, [size, *percentiles, *counts]):
        return False
    n = row[size]
    if not (0 < row[percentiles[0]] <= row[percentiles[1]] <= row[percentiles[2]]
            and row[counts[1]] <= row[counts[0]] <= n and n > 0):
        return False
    # Nearest-rank raw timings, independent of the whole-window histogram.
    for p, key in zip((95, 99, 100), percentiles):
        rank = (n * p + 99) // 100
        for ms, field in zip((40, 50), counts):
            if (row[key] > ms * 1_000_000) != (rank > n - row[field]):
                return False
    return True


def valid_tick_examples(row, start):
    busy, slow = row.get("busiestCasualtyTick"), row.get("slowestTick")
    fields = (*BATTLE, "throughTick", "throughNanos", "tickNanos", "queued")
    for item in (busy, slow):
        if (not isinstance(item, dict) or not nonnegative(item, fields)
                or not row["throughTick"] - row["ticks"] < item["throughTick"] <= row["throughTick"]
                or not start < item["throughNanos"] <= row["throughNanos"]
                or not 0 < item["tickNanos"] <= row["tickMaxNanos"]
                or item["queued"] > row["peakQueued"]
                or item["orders"] != item["fallbackScans"] + item["providerTargets"]
                or item["spawnEntityQueries"] > item["spawnCollisionChecks"]
                or any(item[k] > row[k] for k in BATTLE)):
            return False
    if slow["tickNanos"] != row["tickMaxNanos"]:
        return False
    if busy["throughTick"] == slow["throughTick"]:
        if busy != slow:
            return False
    elif (any(busy[k] + slow[k] > row[k] for k in BATTLE)
          or (busy["throughTick"] < slow["throughTick"]) != (busy["throughNanos"] < slow["throughNanos"])
          or busy["throughNanos"] == slow["throughNanos"]):
        return False
    events = lambda t: t["soldierDeaths"] + t["soldierReplacements"]
    return events(busy) >= events(slow) and events(busy) * row["ticks"] >= events(row)


def check_activity(data):
    trace = data.get("activity")
    if (not isinstance(trace, dict) or trace.get("particleSetting") not in ("ALL", "DECREASED", "MINIMAL")
            or not isinstance(trace.get("windows"), list) or len(trace["windows"]) != 12
            or data.get("startBattleTick") != 200 or data.get("startSector") != 1
            or data.get("rosterTrace") != "verified" or data["frameLimit"] != 30
            or (data["width"], data["height"]) != (1280, 720)
            or data["grid"] or data["adaptive"] or data["splitBatches"]
            or (data["variant"] == "targeting" and (data["workers"], data["candidates"]) != (2, 1))):
        sys.exit("Invalid activity settings or missing intervals")
    rows = trace["windows"]
    tick = data["startBattleTick"]
    for i, row in enumerate(rows, 1):
        fields = (*BATTLE, "throughNanos", "throughTick", "sector", "matchId", "queuedTicks",
                  "peakQueued", "particlePolls", "peakParticles")
        if (not isinstance(row, dict) or not nonnegative(row, fields)
                or not valid_times(row, "tick") or not valid_times(row, "frame")
                or not valid_tick_examples(row, rows[i - 2]["throughNanos"] if i > 1 else 0)
                or ("renderAllocatedBytes" in row and not nonnegative(row, ["renderAllocatedBytes"]))
                or row["matchId"] != data["matchId"] or row["throughTick"] != tick + row["ticks"]
                or not PERIOD * i <= row["throughNanos"] < PERIOD * (i + 1)
                or row["sector"] != 1 + sum(g["advance"] <= row["throughTick"] for g in data["redeployments"])
                or row["spawnEntityQueries"] > row["spawnCollisionChecks"]
                or row["orders"] != row["fallbackScans"] + row["providerTargets"]
                or row["queuedTicks"] > row["ticks"] or row["peakQueued"] > data["peakQueued"]
                or bool(row["queuedTicks"]) != bool(row["peakQueued"])
                or not 0 < row["particlePolls"] <= row["frames"] + int(i == 1)):
            sys.exit(f"Inconsistent activity interval {i}")
        tick = row["throughTick"]
    battle = data["battle"]
    if (tick != data["endBattleTick"] or rows[-1]["sector"] != data["endSector"]
            or rows[-1]["throughNanos"] != round(data["seconds"] * 1e9)
            or any(sum(r[k] for r in rows) != data[k] for k in TOTALS)
            or any(sum(r[k] for r in rows) != battle.get(k) for k in BATTLE)
            or any(battle[k] <= 0 for k in EVENTS)
            or any(battle[k] > data["cleanup"][k] for k in ("rifleShots", "soldierDeaths"))
            or max(r["frameMaxNanos"] for r in rows) != round(data["longestFrameIntervalMs"] * 1e6)
            or max(r["tickMaxNanos"] for r in rows) != round(data["longestTickMs"] * 1e6)):
        sys.exit("Activity totals differ from the battle or lack observed work")


def highlights(data):
    rows = data["activity"]["windows"]
    # Include all ties. The full row preserves exposure time, counts and queue depth.
    fields = ["frameMaxNanos", "frameP99Nanos", "tickMaxNanos", "framesOver40Ms",
              "soldierDeaths", "soldierReplacements", "peakParticles", "queuedTicks"]
    allocation = all("renderAllocatedBytes" in r for r in rows)
    if allocation:
        fields.append("renderAllocatedBytes")
    peaks = {}
    for k in fields:
        highest = max(row[k] for row in rows)
        peaks[k] = [i for i, row in enumerate(rows, 1) if row[k] == highest] if highest else []
    frame_seconds = data["seconds"] - (data["firstFrameGapMs"] + data["lastFrameGapMs"]) / 1000
    return dict(peakWindows=peaks, framesOver40Ms=sum(r["framesOver40Ms"] for r in rows),
                completeIntervalFps=round(data["frames"] / frame_seconds, 3),
                slowestIntervalFps=round(1000 / data["longestFrameIntervalMs"], 3),
                ticksOver40Ms=sum(r["ticksOver40Ms"] for r in rows),
                renderAllocatedBytes=sum(r["renderAllocatedBytes"] for r in rows) if allocation else None,
                observedTicksPerSecond=round(data["ticks"] / data["seconds"], 3))
