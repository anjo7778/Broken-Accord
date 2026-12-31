"""Strict clock and coverage checks shared by the hosted observer and paired report."""


def valid_roster(data):
    raw = data.get("emptyPolls")
    if type(raw) is not int or raw < 0 or data.get("peakSoldiers", 0) <= 0:
        return False
    status = data.get("rosterTrace")
    if status in (None, "missing_counters"):
        # Earlier versions have no evidence that can excuse even one empty poll.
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
            or data["redeploymentPolls"] != raw or data["unexpectedEmptyPolls"] != 0
            or not isinstance(polls, list) or len(polls) != raw
            or any(type(t) is not int for t in polls) or polls != sorted(set(polls))
            or not isinstance(gaps, list) or len(gaps) != data["endSector"] - sector):
        return False
    fields = ("matchId", "from", "to", "advance", "due", "restored", "emptyTicks", "polls", "live", "world")
    previous, covered = start, 0
    for gap in gaps:
        if not isinstance(gap, dict) or any(type(gap.get(k)) is not int for k in fields):
            return False
        advance, due = gap["advance"], gap["due"]
        observed = sum(advance <= tick < due for tick in polls)
        if (gap["matchId"] != match or gap["from"] != sector or gap["to"] != sector + 1
                or not previous < advance < due <= end or due - advance != 20
                or gap["restored"] != due or gap["emptyTicks"] != 20
                or not 2 <= gap["live"] <= 2 * data["botsPerSide"]
                or gap["world"] != gap["live"] or gap["polls"] != observed):
            return False
        covered += observed
        previous, sector = due, sector + 1
    return covered == raw
