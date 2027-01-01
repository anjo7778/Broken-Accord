"""Timing portion of the hosted soldier appearance comparison.

The integration reader owns launch provenance, setup, positions, actor identity
and the separate transition and cleanup audit. This module issues no receipt.
"""
from math import ceil


HOLDS = ("FAR", "GAP_APPROACH", "NEAR", "GAP_RETREAT", "FAR_RETURN")
COUNTERS = ("processCpuNanos", "gcCount", "gcMillis", "sampledHeapBytes",
            "serverAllocatedBytes", "renderAllocatedBytes")
FIELDS = {"name", "anchorSerial", "endSerial", "frameNanos", "tickNanos", "draws",
          "paused", "captures", *COUNTERS}


def integer(value, minimum=0):
    return type(value) is int and minimum <= value <= 2**63 - 1


def samples(values, kind):
    if not isinstance(values, list) or not values or not all(integer(v, 1) for v in values):
        raise ValueError(f"invalid or missing {kind} durations")
    ordered = sorted(values)
    size = len(ordered)
    result = {"count": size, "maxMs": ordered[-1] / 1e6}
    for pct in (50, 95, 99):
        result[f"p{pct}Ms"] = ordered[(size * pct - 1) // 100] / 1e6
    for budget in (40, 50):
        misses = sum(v > budget * 1_000_000 for v in ordered)
        result[f"over{budget}Ms"] = misses
        result[f"over{budget}Percent"] = 100 * misses / size
    return result


def read_holds(rows, hd, duration_ns, actors):
    if not isinstance(rows, list) or len(rows) != len(HOLDS):
        raise ValueError("expected five ordered holds")
    previous_end = -1
    result = {}
    for name, row in zip(HOLDS, rows):
        if not isinstance(row, dict) or set(row) != FIELDS or row["name"] != name:
            raise ValueError(f"missing or invalid hold {name}")
        if row["paused"] is not False or not integer(row["captures"]) or row["captures"]:
            raise ValueError(f"{name} interrupted by pause or capture")
        frames, ticks = row["frameNanos"], row["tickNanos"]
        frame_stats, tick_stats = samples(frames, "frame"), samples(ticks, "tick")
        start, end = row["anchorSerial"], row["endSerial"]
        if (not integer(start) or not integer(end) or start <= previous_end
                or end - start != len(frames)):
            raise ValueError(f"{name} invalid render serial range")
        previous_end = end
        # First completed interval reaching the target closes the window.
        # Keep long frames, including the one crossing the boundary.
        elapsed = sum(frames)
        if not elapsed - frames[-1] < duration_ns <= elapsed or sum(ticks) > elapsed:
            raise ValueError(f"{name} invalid duration or overlapping tick time")
        draws = row["draws"]
        if not isinstance(draws, list) or len(draws) != len(frames):
            raise ValueError(f"{name} missing completed draw observations")
        expected = [0, 0, 0]
        detail = "control" if not hd else ("near" if name in ("NEAR", "GAP_RETREAT") else "far")
        expected[("control", "near", "far").index(detail)] = actors
        for draw in draws:
            if (not isinstance(draw, list) or len(draw) != 4 or not all(integer(v) for v in draw)
                    or draw[:3] != expected):
                raise ValueError(f"{name} unmatched actor count or detail")
        for field in COUNTERS:
            value = row[field]
            if value is not None and not integer(value, 1 if field == "sampledHeapBytes" else 0):
                raise ValueError(f"{name} invalid {field}")
        cpu = row["processCpuNanos"]
        render = row["renderAllocatedBytes"]
        server = row["serverAllocatedBytes"]
        slow_count = ceil(len(frames) / 100)
        slow_ns = sum(sorted(frames, reverse=True)[:slow_count])
        frame_stats["onePercentLowFps"] = slow_count * 1e9 / slow_ns
        result[name] = dict(elapsedNanos=elapsed, frames=frame_stats, ticks=tick_stats,
                            detail=detail, distinctActorsPerFrame=actors,
                            repeatedPasses=sum(draw[3] for draw in draws),
                            processCores=None if cpu is None else cpu / elapsed,
                            renderBytesPerFrame=None if render is None else render / len(frames),
                            serverBytesPerSecond=None if server is None else server * 1e9 / elapsed,
                            **{field: row[field] for field in COUNTERS})
    return result


def compare_holds(control, hd1, *, duration_ns, actors):
    """Call after binding each arm to the same independently verified scene."""
    if not integer(duration_ns, 1) or not integer(actors, 1):
        raise ValueError("invalid expected duration or actor count")
    base = read_holds(control, False, duration_ns, actors)
    hd = read_holds(hd1, True, duration_ns, actors)
    differences = {}
    for name in HOLDS:
        left, right = base[name], hd[name]
        delta = {}
        for kind in ("frames", "ticks"):
            delta[kind] = {k: right[kind][k] - left[kind][k] for k in
                           ("p50Ms", "p95Ms", "p99Ms", "maxMs", "over40Percent", "over50Percent")}
        for k in ("processCores", "renderBytesPerFrame", "serverBytesPerSecond", "sampledHeapBytes"):
            delta[k] = None if left[k] is None or right[k] is None else right[k] - left[k]
        differences[name] = delta
    return dict(scope="timing only, visual review separate", durationNanos=duration_ns,
                control=base, hd1=hd, hd1MinusControl=differences)

