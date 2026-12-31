"""Strict clock and coverage checks shared by the hosted observer and paired report."""


def valid_casualties(data, intervals, polls, end, allowed):
    gaps = data.get("casualtyGaps", [])
    count = data.get("casualtyPolls", 0)
    if (not isinstance(gaps, list) or type(count) is not int or count < 0
            or "incompleteCasualtyGap" in data):
        return False
    if not gaps:
        return count == 0
    if (not allowed or data.get("requestedSeconds") != 60 or data.get("gameMode") != "spectator"
            or data.get("botsPerSide") != 8):
        return False
    previous = data["startBattleTick"]
    covered = 0
    fields = ("tick", "live", "world", "pending", "unprocessed", "deaths", "retries", "next", "last")
    for gap in gaps:
        if not isinstance(gap, dict) or any(type(gap.get(k)) is not int for k in
                ("matchId", "sector", "start", "due", "emptyTicks", "polls")):
            return False
        start, due, steps = gap["start"], gap["due"], gap.get("steps")
        observed = sum(start <= t < due for t in polls)
        if (gap["matchId"] != data["matchId"] or not previous < start < due <= end
                or due - start > 140 or gap["emptyTicks"] != due - start or gap["polls"] != observed
                or due in polls or not isinstance(steps, list) or len(steps) != due - start + 1
                or any(start <= g["due"] and due >= g["advance"] for g in intervals)
                or gap["sector"] != data["startSector"] + sum(g["due"] < start for g in intervals)):
            return False
        last = None
        for tick, step in enumerate(steps, start):
            if not isinstance(step, dict) or any(type(step.get(k)) is not int for k in fields):
                return False
            live, pending, dead = step["live"], step["pending"], step["unprocessed"]
            first, latest = step["next"], step["last"]
            if (step["tick"] != tick or step["world"] != live or step["retries"] != 0
                    or min(live, pending, dead) < 0 or live + pending + dead != 16
                    or step["deaths"] < pending or (tick % 5 == 0 and dead != 0)
                    or (live > 0) != (tick == due) or (tick < due and first != due)):
                return False
            if pending:
                if (not tick < first <= latest <= tick + 140 or first % 5 or latest % 5
                        or (pending == 1 and first != latest)):
                    return False
            elif first or latest:
                return False
            if last is not None:
                processed = last["unprocessed"] - dead
                remaining = 0 if last["last"] == tick else last["last"]
                if (processed < 0 or (processed and tick % 5)
                        or step["deaths"] - last["deaths"] != processed
                        or (not processed and latest != remaining)
                        or (processed and latest not in (max(remaining, tick + 80), max(remaining, tick + 140)))):
                    return False
                if tick == due:
                    all_due = live == last["pending"]
                    if (live > last["pending"] or all_due != (last["last"] == due)
                            or (all_due and processed and first not in (tick + 80, tick + 140))):
                        return False
            last = step
        covered += observed
        previous = due
    return covered == count


def valid_roster(data, *, allow_casualties=False):
    if "firstRosterFault" in data or "incompleteCasualtyGap" in data:
        return False
    raw = data.get("emptyPolls")
    if type(raw) is not int or raw < 0 or data.get("peakSoldiers", 0) <= 0:
        return False
    status = data.get("rosterTrace")
    if status in (None, "missing_counters"):
        # Earlier versions have no evidence that can excuse even one empty poll.
        if ("rosterBoundary" in data or data.get("postWindowTicks", 0) != 0
                or data.get("casualtyGaps", []) != [] or data.get("casualtyPolls", 0) != 0):
            return False
        return raw == 0 and not any(data.get(k) for k in (
            "redeployments", "emptyPollTicks", "redeploymentPolls", "unexpectedEmptyPolls"))
    if status != "verified" or data.get("battleWindow") != "aligned":
        return False
    numbers = ("matchId", "rosterMatchId", "startBattleTick", "endBattleTick", "startSector",
               "endSector", "ticks", "botsPerSide", "redeploymentPolls", "unexpectedEmptyPolls")
    if any(type(data.get(k)) is not int for k in numbers):
        return False
    match = data["matchId"]
    start, end = data["startBattleTick"], data["endBattleTick"]
    sector = data["startSector"]
    polls, gaps = data.get("emptyPollTicks"), data.get("redeployments")
    if (match <= 0 or match != data["rosterMatchId"] or start < 0 or end <= start
            or end - start != data["ticks"] or not 1 <= sector <= data["endSector"] <= 12
            or data["unexpectedEmptyPolls"] != 0
            or not isinstance(polls, list) or len(polls) != raw
            or any(type(t) is not int for t in polls) or polls != sorted(set(polls))
            or not isinstance(gaps, list) or len(gaps) != data["endSector"] - sector):
        return False
    fields = ("matchId", "from", "to", "advance", "due", "restored", "emptyTicks", "polls", "live", "world")
    # Extra observations may finish one already witnessed gap. They never add timed polls.
    after = data.get("postWindowTicks", 0)
    through = data.get("rosterObservedThroughTick", end)
    if (type(after) is not int or not 0 <= after <= 20 or type(through) is not int
            or through != end + after or any(not start < t <= end for t in polls)):
        return False
    if after:
        edge = data.get("rosterBoundary")
        if (not gaps or not isinstance(edge, dict) or any(type(v) is not int for v in edge.values())
                or edge != dict(tick=end, advance=through-20, due=through, live=0, world=0, restored=0)):
            return False
    elif "rosterBoundary" in data:
        return False
    previous, covered = start, 0
    for gap in gaps:
        if not isinstance(gap, dict) or any(type(gap.get(k)) is not int for k in fields):
            return False
        advance, due = gap["advance"], gap["due"]
        observed = sum(advance <= tick < due for tick in polls)
        if (gap["matchId"] != match or gap["from"] != sector or gap["to"] != sector + 1
                or not previous < advance <= end or due > through or due - advance != 20
                or gap["restored"] != due or gap["emptyTicks"] != 20
                or not 2 <= gap["live"] <= 2 * data["botsPerSide"]
                or gap["world"] != gap["live"] or gap["polls"] != observed):
            return False
        covered += observed
        previous, sector = due, sector + 1
    return (covered == data["redeploymentPolls"] and (not after or previous == through)
            and valid_casualties(data, gaps, polls, end, allow_casualties)
            and covered + data.get("casualtyPolls", 0) == raw)
