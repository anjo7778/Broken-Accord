"""Reconcile the hosted 256v256 measurement against Main's live observations."""
import hashlib
import json
import os
import re
from pathlib import Path
from uuid import UUID

from local_evidence import DIRECT, PROVIDER, TIMING, check_local, workload
from target_evidence import valid_outcomes

ARMS = ("control", "nearest")
RUN = ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")
RESULT = "BA_CLIENT CAPACITY_SEARCH RESULT "
PREFIX = "BA_CLIENT CAPACITY "
PHASES = PREFIX + "PHASES "
BATTLE = ("orders", "fallbackScans", "localTargets", "providerTargets", "rifleShots",
          "soldierDeaths", "soldierReplacements", "spawnCollisionChecks", "spawnEntityQueries",
          "navigationRequests", *DIRECT, *TIMING)
LOCAL = tuple(k for k in PROVIDER if not k.startswith("warmup"))
GAUGES = {"queued", "pending", "workers", "grid", "adaptive", "candidates"}
ORDER = ("orders", "fallbackScans", *TIMING, "navigationRequests")
EVENTS = ("rifleShots", "soldierDeaths", "soldierReplacements")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unsigned(values):
    return all(type(x) is int and x >= 0 for x in values)


def delta(start, end, keys):
    result = {k: end[k] - start[k] for k in keys}
    require(unsigned(result.values()), "counter reset")
    return result


def identity(data, arm):
    require(arm in ARMS and data["arm"] == arm and UUID(data["sample"]).version == 4, "sample identity")
    for key in RUN:
        require(data[key] == os.environ[key] and re.fullmatch(
            "[0-9a-f]{40}" if key == RUN[0] else "[1-9][0-9]*", data[key]), key)
    require(data["GITHUB_JOB"] and data["java"] == 21 and data["seed"] == 21010074
            and data["processors"] > 0 and 0 < data["peakUsed"] <= data["heapLimit"]
            and data["heapLimit"] == 3840 * 1024**2, "environment")
    mods = data["mods"]
    require(mods["minecraft"] == "1.21.1" and mods["neoforge"] == "21.1.262"
            and mods["brokenaccord"] not in ("", "absent") and mods["brokenaccord_performance"] == "1.0.0"
            and mods["tacz"] == "1.2.0-hotfix2" and mods["activeragdoll"] == "0.6.1"
            and all(mods[k] == "absent" for k in ("lithium", "sodium", "immediatelyfast",
                    "entityculling", "ferritecore", "ba_integrated_profile")), "loaded mods")
    view = data["display"]
    require(view["render"] == view["simulation"] == 5 and view["limit"] == 30 and view["vsync"] is False
            and min(view[k] for k in ("width", "height", "scale", "entityDistance")) > 0
            and view["graphics"], "display")


def frames(f):
    n = f["count"]
    require(unsigned(f.values()) and 0 < n < 32768 and f["slowCount"] == (n + 99) // 100
            and 0 < f["p95"] <= f["p99"] <= f["worst"] <= f["slowSum"] <= f["total"]
            and f["p99"] * f["slowCount"] <= f["slowSum"] <= f["worst"] * f["slowCount"]
            and f["over50"] <= f["over40"] <= n, "frame totals")
    for ms in (40, 50):
        for p, key in ((95, "p95"), (99, "p99"), (100, "worst")):
            require((f[key] > ms * 10**6) == ((p*n+99)//100 > n - f[f"over{ms}"]), "frame ranks")
    return dict(frameIntervals=n, fps=round(1e9*n/f["total"], 2),
                onePercentLow=round(1e9*f["slowCount"]/f["slowSum"], 2),
                p95Ms=round(f["p95"]/1e6, 3), p99Ms=round(f["p99"]/1e6, 3),
                maxMs=round(f["worst"]/1e6, 3), over40=f["over40"], over50=f["over50"])


def tick_times(ticks):
    ordered = sorted(ticks)
    require(unsigned(ordered) and ordered[0] > 0, "tick duration")
    return {**{f"p{p}Ms": round(ordered[(p*len(ticks)-1)//100]/1e6, 3) for p in (50, 95, 99)},
            "maxMs": round(ordered[-1]/1e6, 3), "over50": sum(t > 50_000_000 for t in ticks)}


def boundary(point, tick, arm):
    b, p, local = point["battle"], point["provider"], point["local"]
    require(unsigned(b.values()) and unsigned(p.values()) and unsigned(local.values())
            and set(local) == set(LOCAL) and b["matchId"] == 1 and b["botsPerSide"] == 256
            and b["battleTick"] == tick and b["sector"] == 1 and b["lastAdvanceTick"] == 0
            and b["liveSoldiers"] + b["unprocessedDeaths"] + b["pendingReplacements"] + b["spawnRetries"] == 512
            and b["soldierDeaths"] - b["soldierReplacements"] == b["pendingReplacements"] + b["spawnRetries"]
            and b["orders"] == b["providerTargets"] + b["fallbackScans"]
            and b["localTargets"] <= b["fallbackScans"] and b["providerTargets"] <= p["applied"]
            and b["spawnEntityQueries"] <= b["spawnCollisionChecks"], "battle boundary")
    require(valid_outcomes(p, True) and p["workers"] == 2 and p["candidates"] == 1
            and p["adaptive"] == p["grid"] == p["failed"] == 0
            and p["pending"] <= 1 and p["queued"] <= 2
            and p["accepted"] == p["completed"] + p["expired"] + p["pending"]
            and p["submittedTasks"] == p["accepted"] + p["splitBatches"]
            and p["splitBatches"] <= p["accepted"] and p["accepted"] + p["rejected"] == tick//5,
            "provider boundary")
    if arm == "nearest":
        require(local["bindings"] == 1 and local["boundPasses"] == tick//5
                and local["searches"] == local["boundSearches"] == b["fallbackScans"]
                and local["selected"] == b["localTargets"] and all(b[k] == 0 for k in DIRECT),
                "nearest coverage")
    else:
        require(not any(local.values()) and b["localSetupNanos"] == 0, "mixed control")
    require(point["nanos"] > 0 and point["cpu"] > 0 and point["allocated"] >= -1, "boundary timing")


def interval(left, right, steps, ticks, render, arm, *, complete=False):
    elapsed = right["nanos"] - left["nanos"]
    cpu = right["cpu"] - left["cpu"]
    require(elapsed >= sum(ticks) and cpu > 0, "elapsed time or CPU")
    b = delta(left["battle"], right["battle"], BATTLE)
    p = delta(left["provider"], right["provider"], set(left["provider"]) - GAUGES)
    require(b["orders"] == b["providerTargets"] + b["fallbackScans"] == sum(s[0]+s[8] for s in steps)
            and b["providerTargets"] <= p["applied"] and b["localTargets"] <= b["fallbackScans"]
            and b["spawnEntityQueries"] <= b["spawnCollisionChecks"], "order delta")
    local = delta(left["local"], right["local"], LOCAL)
    local.update({k: b[k] for k in DIRECT + TIMING})
    local.update(mode=arm, warmupBindings=left["local"]["bindings"],
                 warmupSetupNanos=left["battle"]["localSetupNanos"])
    if left["allocated"] != -1 or right["allocated"] != -1:
        require(0 <= left["allocated"] <= right["allocated"], "allocation counter")
        local["serverAllocatedBytes"] = right["allocated"] - left["allocated"]
    row = dict(variant="targeting", activity=b, ticks=len(ticks), battle=b, localSearch=local)
    if complete:
        require(min(b["providerTargets"], b["rifleShots"], b["soldierDeaths"],
                    b["soldierReplacements"], p["completed"], p["splitBatches"]) > 0, "inactive workload")
        check_local(row, arm, roster_limit=513)
    before = [left["battle"][k] for k in (*EVENTS[1:], "spawnCollisionChecks", "spawnEntityQueries", *ORDER)]
    spikes = []
    for i, step in enumerate(steps):
        require(len(step) == 15 and unsigned(step), "order observation")
        live, pending, deaths, returns, _, _, batches, queued, unprocessed, retries = step[:10]
        counters = step[2:6] + step[10:]
        change = [v-u for v, u in zip(counters, before)]
        orders, scans, setup, search, navigation = change[4:]
        duration = ticks[5*i+4]
        require(unsigned(change) and change[3] <= change[2] and live + pending + unprocessed + retries == 512
                and deaths - returns == pending + retries and batches <= 1 and queued <= 2
                and setup+search <= duration and max(scans, navigation) <= orders == live+unprocessed,
                "order conservation")
        before = counters
        spikes.append(dict(tick=left["battle"]["battleTick"] + 5*(i+1), deaths=change[0],
                           returns=change[1], checks=change[2], queries=change[3], orders=orders,
                           scans=scans, navigation=navigation, searchNanos=setup+search,
                           searchMs=round((setup+search)/1e6, 3),
                           tickMs=round(duration/1e6, 3)))
    require(steps[-1] == [right["battle"][k] for k in ("liveSoldiers", "pendingReplacements",
            *EVENTS[1:], "spawnCollisionChecks", "spawnEntityQueries")] +
            [right["provider"][k] for k in ("pending", "queued")] +
            [right["battle"][k] for k in ("unprocessedDeaths", "spawnRetries", *ORDER)], "step endpoint")
    groups = {}
    for label, select in (("noReturn", lambda s: s["returns"] == 0),
                          ("oneReturn", lambda s: s["returns"] == 1),
                          ("multiReturn", lambda s: s["returns"] >= 2),
                          ("multiLossAndReturn", lambda s: s["deaths"] >= 2 and s["returns"] >= 2)):
        rows = [i for i, s in enumerate(spikes) if select(s)]
        if rows:
            groups[label] = dict(count=len(rows), ticks=tick_times([ticks[5*i+4] for i in rows]),
                                 scans=sum(spikes[i]["scans"] for i in rows),
                                 searchMs=round(sum(spikes[i]["searchMs"] for i in rows), 3))
    return dict(through=right["battle"]["battleTick"], elapsedMs=round(elapsed/1e6, 3),
                effectiveTps=round(len(ticks)*1e9/elapsed, 2), processCores=round(cpu/elapsed, 3),
                ticks=tick_times(ticks), orderTicks=tick_times(ticks[4::5]),
                otherTicks=tick_times([v for i, v in enumerate(ticks) if i % 5 != 4]),
                frames=frames(render), provider=p, battle=b, local=local,
                perSearch=workload(row) if b["fallbackScans"] else None,
                lowLive=min(s[0] for s in steps), peakWaiting=max(s[1] for s in steps),
                peakPending=max(s[6] for s in steps), peakQueue=max(s[7] for s in steps),
                peakUnprocessed=max(s[8] for s in steps), peakRetries=max(s[9] for s in steps),
                orderGroups=groups, slowestOrder=max(spikes, key=lambda s: s["tickMs"]),
                busiestLoss=max(spikes, key=lambda s: s["deaths"]),
                busiestReturn=max(spikes, key=lambda s: s["returns"]),
                **({"orderSamples": spikes} if complete else {}))


def summarize(data, arm):
    identity(data, arm)
    points, steps, ticks = data["boundaries"], data["steps"], data["ticks"]
    render, windows = data["frames"], data["frameWindows"]
    require(len(points) == 4 and len(steps) == 36 and len(ticks) == 180 and len(windows) == 3,
            "incomplete 41..220 sample")
    require(points[0]["nanos"] <= data["firstFrameNanos"] <= data["lastFrameNanos"] <= points[3]["nanos"]
            and data["lastFrameNanos"] - data["firstFrameNanos"] == render["total"]
            and data["renderAllocatedBytes"] >= -1
            and all(sum(w[k] for w in windows) == render[k] for k in ("count", "total", "over40", "over50"))
            and max(w["worst"] for w in windows) == render["worst"], "frame coverage")
    for i, point in enumerate(points):
        boundary(point, 40+60*i, arm)
    for key in EVENTS:
        first = data["first"][key]
        require(1 <= first["tick"] <= 220 and first["nanos"] > 0 and all(
            (first["tick"] <= p["battle"]["battleTick"]) == (p["battle"][key] > 0)
            == (first["nanos"] <= p["nanos"]) for p in points), "event timing")
    for j, key in enumerate(EVENTS[1:]):
        if data["first"][key]["tick"] > 40:
            require(next((45+i*5 for i, s in enumerate(steps) if s[2+j]), None)
                    == data["first"][key]["tick"], "event cadence")
    result = interval(points[0], points[3], steps, ticks, render, arm, complete=True)
    result.update(sample=data["sample"], job=data["GITHUB_JOB"], first=data["first"],
                  peakUsed=data["peakUsed"], renderAllocatedBytes=data["renderAllocatedBytes"],
                  frameEdgesMs=[round((data["firstFrameNanos"] - points[0]["nanos"])/1e6, 3),
                                round((points[3]["nanos"] - data["lastFrameNanos"])/1e6, 3)],
                  windows=[interval(points[i], points[i+1], steps[i*12:i*12+12], ticks[i*60:i*60+60],
                                    windows[i], arm) for i in range(3)])
    return result


def phase_breakdown(data, trace, orders, census_shots):
    """Join each order to the following four ticks, across 60-tick window cuts."""
    require(type(trace) is dict and set(trace) == {"schema", "arm", "match", "ticks", "shots"}
            and type(trace["schema"]) is int and trace["schema"] == 1
            and type(trace["match"]) is int and trace["match"] == 1 and trace["arm"] == data["arm"],
            "phase identity")
    times, shots = trace["ticks"], trace["shots"]
    require(type(times) is list and len(times) == len(data["ticks"]) == 180
            and type(shots) is list and len(shots) == len(orders) == 36, "phase coverage")
    raw = []
    for tick, (row, elapsed) in enumerate(zip(times, data["ticks"]), start=41):
        # Main's LOWEST Post timestamp is later than Performance's LOW timestamp.
        # Only the overworld interval must nest within the original server duration.
        require(type(row) is list and len(row) == 3 and unsigned(row)
                and row[0] == tick and 0 < row[1] <= elapsed and row[2] > 0, "phase tick")
        raw.append([tick, elapsed, row[1], row[2]])

    boundaries = {p["battle"]["battleTick"]: p["battle"]["rifleShots"] for p in data["boundaries"]}
    cumulative = boundaries[40]
    groups = []
    for index, (row, order) in enumerate(zip(shots, orders)):
        tick = 45 + 5*index
        require(type(row) is list and len(row) == 2 and unsigned(row)
                and row[0] == tick == order["tick"] and row[1] <= order["orders"], "phase shots")
        # Setup and fallback scans are inside Battle.tick in ServerTickEvent.Post.
        # They follow the world update and finish before both observers stop.
        _, elapsed, level, post = raw[tick-41]
        require(order["searchNanos"] <= post and level + order["searchNanos"] <= elapsed,
                "phase excludes measured search")
        cumulative += row[1]
        if tick in boundaries:
            require(cumulative == boundaries[tick], "phase shots disagree with boundary")
        if tick in census_shots:
            require(cumulative == census_shots[tick], "phase shots disagree with census")
        groups.append(dict(order, shots=row[1], timings=raw[tick-41:tick-41+5]))
    if boundaries[40] == 0:
        require(next((g["tick"] for g in groups if g["shots"]), None) == data["first"]["rifleShots"]["tick"],
                "phase first shot")
    # 41..44 follow a warmup order. 220 has no measured successors.
    trailing = groups.pop()

    def summarize_groups(selected):
        if not selected:
            return dict(count=0, totals=None, offsets=None)
        totals = {key: sum(g[key] for g in selected)
                  for key in ("orders", "shots", "navigation", "deaths", "returns", "scans")}
        offsets = []
        for offset in range(5):
            columns = zip(*(g["timings"][offset] for g in selected))
            _, server, level, post = columns
            offsets.append(dict(offset=offset, server=tick_times(server), overworld=tick_times(level),
                                serverPost=tick_times(post)))
        return dict(count=len(selected), totals=totals, offsets=offsets)

    strata = {}
    for label, firing, returning in (("silentNoReturn", False, False), ("silentReturn", False, True),
                                     ("firingNoReturn", True, False), ("firingReturn", True, True)):
        strata[label] = summarize_groups([g for g in groups if bool(g["shots"]) == firing
                                         and bool(g["returns"]) == returning])
    return dict(timingColumns=["tick", "serverNanos", "overworldNanos", "serverPostNanos"],
                leading=raw[:4], groups=groups, trailing=trailing,
                complete=summarize_groups(groups), byActivity=strata)


def unique(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), "duplicate key")
    return obj


def read(path, arm):
    raw = Path(path).read_bytes()
    lines = raw.decode("utf-8").splitlines()

    def one(prefix):
        matches = [s[len(prefix):] for s in lines if s.startswith(prefix)]
        require(len(matches) == 1, f"expected one {prefix}")
        return matches[0]

    def fields(marker):
        return unique([s.split("=", 1) for s in one(PREFIX + marker + " ").split()])

    require(one("BA_CAPACITY_LAUNCH ") == "oom=0" and not any(s.startswith("BA_CLIENT FAIL") for s in lines)
            and one(PREFIX + "LIMIT ") == "default=8 rejected=257 ui=true server=true"
            and one(PREFIX + "START ") == "match=1 side=NATO bots=256 tickets=1000 seconds=120 sectors=2 commands=true squads=false mods=true"
            and one(PREFIX + "ACTIVE ") == "role=NATO slots=2 survival=true"
            and one(PREFIX + "DRAIN ") == f"arm={arm} pending=0 queued=0"
            and re.fullmatch(r"bots=512 defaults=8 respawns=[0-9]+ cleaned=true", one(PREFIX + "PASS ")),
            "deployment or teardown")
    route = one(PREFIX + "ROUTE ")
    xyz = r"-?\d+,-?\d+,-?\d+"
    require(re.fullmatch(f"seed=21010074 origin={xyz} facing=(NORTH|SOUTH|EAST|WEST) player={xyz}", route),
            "route")
    result = one(RESULT)
    data = json.loads(result, object_pairs_hook=unique)
    summary = summarize(data, arm)
    loss, returned, reset = (fields(name) for name in ("LOSS", "RETURN", "RESET"))
    require(int(loss["tick"]) == int(returned["firstLoss"]) == data["first"]["soldierDeaths"]["tick"]
            < int(returned["earliestDue"]) <= int(returned["tick"])
            == data["first"]["soldierReplacements"]["tick"] and int(loss["pending"]) > 0
            and int(returned["earliestDue"]) <= int(loss["nextDue"])
            and int(returned["replacements"]) > 0, "first loss and due-time return")
    require(reset["peak"] == "256/256" and reset["together"] == "512"
            and reset["targetingFailures"] == reset["soldiers"] == reset["arrowsLeft"] == reset["arrows"] == "0"
            and 240 <= int(reset["tick"]) <= 720 and int(reset["hits"]) > 0 and 0 < int(reset["tickets"]) < 1005
            and min(map(int, reset["moved"].split("/"))) > 0, "reset")
    end = data["boundaries"][-1]["battle"]
    for key, other in (("orders", "orders"), ("localTargets", "localTargets"), ("providerTargets", "providerTargets"),
                       ("rifleShots", "shots"), ("soldierDeaths", "deaths"), ("soldierReplacements", "replacements")):
        require(end[key] <= int(reset[other]), "post-window reset counters")
    first = one(PREFIX + "SAMPLE tick=5 ")
    require(first.startswith("assigned=256/256 deployed=256/256 live=256/256 retries=0 failedAttempts=0/0 ")
            and " orders=512 " in first, "first wave")
    census_shots = {}
    for t in (60, 120, 180):
        census = fields(f"SAMPLE tick={t}")
        census_shots[t] = int(census["shots"])
        step = data["steps"][(t-45)//5]
        require(census["assigned"] == "256/256" and int(census["orders"]) == step[10]
                and int(census["deaths"]) == step[2] and int(census["replacements"]) == step[3],
                "driver and observer disagree")
    phase_trace = json.loads(one(PHASES), object_pairs_hook=unique)
    summary["orderPhases"] = phase_breakdown(data, phase_trace, summary.pop("orderSamples"), census_shots)
    sequence = [PREFIX + "SAMPLE tick=5 "] + [PREFIX + f"SAMPLE tick={t} " for t in (60, 120, 180)]
    sequence += [RESULT, PHASES, PREFIX + "SAMPLE tick=240 ", PREFIX + "DRAIN ", PREFIX + "RESET ", PREFIX + "PASS "]
    positions = [lines.index(k + one(k)) for k in sequence]
    require(positions == sorted(positions), "out-of-order deployment")
    summary.update(route=route, reset=reset, due=int(returned["earliestDue"]))
    receipt = "BA_CAPACITY_SEARCH_VERIFIED " + " ".join([*(data[k] for k in RUN), arm,
                                                       data["sample"], hashlib.sha256(raw).hexdigest()])
    return data, summary, receipt


def compare(control, nearest):
    samples = {}
    for arm, folder in zip(ARMS, (control, nearest)):
        path = Path(folder)
        data, summary, receipt = read(path / "steps.log", arm)
        require((path / "validation.log").read_text(encoding="utf-8").splitlines() == [receipt], "receipt")
        samples[arm] = (data, summary)
    a, left = samples["control"]
    b, right = samples["nearest"]
    keys = (*RUN, "java", "mods", "processors", "heapLimit", "display", "seed")
    require(a["sample"] != b["sample"] and left["route"] == right["route"]
            and all(a[k] == b[k] for k in keys), "unmatched samples")
    def measurements(row):
        return dict(searchUs=row["perSearch"]["microsPerSearchIncludingSetup"],
                    distances=row["perSearch"]["distancesPerSearch"],
                    predicates=row["perSearch"]["predicatesPerSearch"],
                    searchTotalMs=sum(row["local"][k] for k in TIMING)/1e6,
                    serverBytes=row["perSearch"]["serverAllocatedBytes"], peakUsed=row["peakUsed"],
                    processCores=row["processCores"], effectiveTps=row["effectiveTps"],
                    orderP95Ms=row["orderTicks"]["p95Ms"], tickP95Ms=row["ticks"]["p95Ms"],
                    frameP95Ms=row["frames"]["p95Ms"], lowFps=row["frames"]["onePercentLow"],
                    deaths=row["battle"]["soldierDeaths"], replacements=row["battle"]["soldierReplacements"],
                    providerTargets=row["battle"]["providerTargets"], scans=row["battle"]["fallbackScans"])
    x, y = measurements(left), measurements(right)
    return dict(setup={k: a[k] for k in keys}, control=left, nearest=right,
                nearestMinusControl={k: round(y[k]-x[k], 3) for k in x if x[k] is not None and y[k] is not None},
                scope="Single hosted flat 256v256 pair. Combat varies. No default or desktop FPS inference.")
