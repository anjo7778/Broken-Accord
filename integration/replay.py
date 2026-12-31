"""Summarize the modded replay after the driver. RagdollReview owns frame validation."""
import json
import os
from pathlib import Path
import re


def distance(trace, entity, tick):
    prefix = f"BA_CLIENT VISUAL_RANGE id={entity} tick={tick} "
    distances = re.findall(re.escape(prefix) + r"horizontalCm=(\d{1,8}) distanceCm=(\d{1,8})\s*$",
                           trace, re.MULTILINE)
    if len(distances) == 1 and trace.count(prefix) == 1:
        horizontal, total = distances[0]
        return {"horizontalCm": int(horizontal), "distanceCm": int(total)}
    return {"range": "unknown"}


def timing(line):
    row = {}
    for key in ("confirmUs", "selectedUs", "selectionGapUs", "attempts", "lastGapUs",
                "liveWaits", "spacingWaits", "firstNonLiveUs", "readStartUs", "readEndUs"):
        values = re.findall(rf"\b{key}=(-1|\d{{1,9}})(?=\s|$)", line)
        if len(values) == 1:
            row[key] = int(values[0])
    return row


def capture(trace):
    # Match only typed fields. Never echo the config, raw message or player identity.
    if "BA_CLIENT RAGDOLL CAPTURE frames=8 review=pending" not in trace:
        outcome = "missed-transition" if "RAGDOLL Missed death transition" in trace else "incomplete"
        if "RAGDOLL First readback missed death transition" in trace:
            outcome = "late-readback"
        if "RAGDOLL Replay ended before capture completed" in trace:
            outcome = "round-ended"
        result = {"capture": outcome}
        samples = [line for line in trace.splitlines() if "BA_CLIENT RAGDOLL sampling " in line]
        if len(samples) != 1:
            return result
        for key in ("confirmedPolled", "eligible", "PRE_OVERLAP", "STALE_PAIR", "postFrames"):
            values = re.findall(rf"\b{key}=(\d{{1,6}})\b", samples[0])
            if len(values) == 1:
                result[key] = int(values[0])
        transitions = [line for line in trace.splitlines() if "BA_CLIENT RAGDOLL transition " in line]
        change = None
        if (outcome == "incomplete" and "RAGDOLL First front changed or unavailable" in trace
                and trace.count("BA_CLIENT RAGDOLL failure ") == 1
                and 0 <= result.get("postFrames", -1) < 6):
            changes = re.findall(
                r"BA_CLIENT RAGDOLL failure expectedMatch=5 expectedSector=1 "
                r"lastVerifiedTick=(\d{1,10}) observed=Observation\[tick=(\d{1,10}), "
                r"match=5, sector=2, battleTick=(\d{1,10}), lastRound=-1, "
                r"winner=NONE, spectator=true, ", trace)
            if len(changes) == 1:
                last, observed, battle = map(int, changes[0])
                if last < observed and 0 < battle <= observed:
                    change = (last, observed, battle)
        # Without a selected subject there is no death-relative timing to report.
        if (change and not transitions and result.get("eligible") == 0 and result["postFrames"] == 0
                and re.search(r"\bselected=none deathTick=-1 postFrames=0\s*$", samples[0])
                and samples[0].count("selected=") == samples[0].count("deathTick=") == 1):
            result.update(capture="front-changed-before-selection", lastVerifiedTick=change[0],
                          observedBattleTick=change[2])
            return result
        ticks = re.findall(r"\bdeathTick=(\d{1,10})\b", samples[0])
        if len(transitions) == len(ticks) == 1:
            line = transitions[0]
            ids = re.findall(r"BA_CLIENT RAGDOLL transition id=(\d{1,10}) ", line)
            if len(ids) == 1:
                result.update(id=int(ids[0]), deathTick=int(ticks[0]))
                result.update(distance(trace, ids[0], ticks[0]))
                result.update(timing(line))
                if outcome == "round-ended":
                    # Only attribute a result to this replay after the server reports match 5.
                    ends = re.findall(r"BA_CLIENT RAGDOLL failure expectedMatch=5 expectedSector=1 "
                                      r"lastVerifiedTick=(\d{1,10}) observed=Observation\[tick=(\d{1,10}), "
                                      r"match=-1, sector=-1, battleTick=-1, lastRound=5, ", trace)
                    if len(ends) == 1:
                        last, end = map(int, ends[0])
                        if result["deathTick"] <= last < end:
                            result["lastVerifiedTick"] = last
                            result["ticksToResult"] = end - result["deathTick"]
                if change and result["deathTick"] <= change[0]:
                    result.update(capture="front-changed", lastVerifiedTick=change[0],
                                  observedBattleTick=change[2],
                                  ticksToObservedChange=change[1] - result["deathTick"])
        return result

    subjects = re.findall(r"BA_CLIENT RAGDOLL subject=([a-f0-9-]{36}) id=(\d{1,10}) "
                          r"side=(?:NATO|EDC) match=5 deathTick=(\d{1,10}) ", trace)
    if (len(subjects) != 1 or trace.count("BA_CLIENT RAGDOLL subject=") != 1
            or trace.count("BA_CLIENT RAGDOLL CAPTURE ") != 1):
        return {"capture": "ambiguous"}
    subject, entity, tick = subjects[0]
    result = {"capture": "review-pending", "id": int(entity), "deathTick": int(tick)}
    result.update(timing(next(line for line in trace.splitlines() if "BA_CLIENT RAGDOLL subject=" in line)))
    for index, label in ((2, "firstPostUs"), (7, "lastPostUs")):
        times = re.findall(rf"BA_CLIENT RAGDOLL frame={index} subject={re.escape(subject)} dtUs=(\d{{1,7}}) ", trace)
        if len(times) == 1:
            result[label] = int(times[0])
    result.update(distance(trace, entity, tick))
    return result


def overlaps(trace):
    """Count only complete adjacent pairs. Offsets describe screen pixels, not world positions."""
    lines = [s for s in trace.splitlines() if "BA_CLIENT REPLAY_OVERLAP " in s]
    if not lines:
        return None
    if len(lines) > 64 or len(lines) % 2:
        return "incomplete"
    pairs = {}
    for line in lines:
        item = re.search(r"BA_CLIENT REPLAY_OVERLAP id=(\d{1,10}) deathTick=(\d{1,10}) pre=([01]) "
                         r"tick=\d{1,10} dtUs=(-\d{1,7}) status=(VISIBLE|PRE_[A-Z_]+) "
                         r"neighbor=(-1|\d{1,10}) dx=(-?\d{1,3}) dy=(-?\d{1,3}) neighborState=(live|dead|none)\s*$", line)
        if not item:
            return "incomplete"
        entity, tick, pre, age, status, neighbor, dx, dy, state = item.groups()
        pair = pairs.setdefault((entity, tick), {})
        if pre in pair:
            return "ambiguous"
        if status == "PRE_OVERLAP":
            if neighbor in ("-1", entity) or state == "none" or abs(int(dx)) >= 22 or abs(int(dy)) >= 38:
                return "inconsistent"
        elif (neighbor, dx, dy, state) != ("-1", "0", "0", "none"):
            return "inconsistent"
        pair[pre] = (int(age), neighbor, state)
    result = dict(pairs=len(pairs), bothFrames=0, sameNeighbor=0, liveFrames=0, deadFrames=0, ranged=0)
    for (entity, tick), pair in pairs.items():
        if len(pair) != 2 or pair["0"][0] >= pair["1"][0]:
            return "incomplete"
        ids = [neighbor for _, neighbor, state in pair.values() if state != "none"]
        if not ids:
            return "inconsistent"
        result["bothFrames"] += len(ids) == 2
        result["sameNeighbor"] += len(ids) == 2 and ids[0] == ids[1]
        result["liveFrames"] += sum(state == "live" for _, _, state in pair.values())
        result["deadFrames"] += sum(state == "dead" for _, _, state in pair.values())
        result["ranged"] += "distanceCm" in distance(trace, entity, tick)
    return result


def describe(trace):
    result = capture(trace)
    overlap = overlaps(trace)
    if overlap is not None:
        result["overlaps"] = overlap
    if "id" not in result:
        return result
    opening = re.findall(r"BA_CLIENT REPLAY openingReadUs=(\d{1,9}) deferredPng=true", trace)
    if len(opening) == 1:
        result["openingReadUs"] = int(opening[0])
    defaults = re.findall(r"BA_CLIENT VISUAL_DEFAULTS state=read enabled=(true|false|unknown) "
                          r"physics=(true|false|unknown) radius=(\d{1,3}(?:\.\d{1,3})?|unknown) "
                          r"pillagerToken=(true|false|unknown)\s*$", trace, re.MULTILINE)
    if len(defaults) == 1 and trace.count("BA_CLIENT VISUAL_DEFAULTS ") == 1:
        result["configHints"] = dict(zip(("enabled", "physics", "radius", "pillagerToken"), defaults[0]))
    else:
        result["configHints"] = "unknown"
    return result


def matched(row):
    end = row.get("readEndUs", -1)
    return row["capture"] == "review-pending" and 0 <= end < 350000 and row.get("firstPostUs") == end


if __name__ == "__main__":
    from verify import hosted
    hosted()
    log = Path("evidence/client-mods/steps.log")
    trace = log.read_text(encoding="utf-8", errors="replace") if log.is_file() else ""
    observations = describe(trace)
    row = json.dumps(observations, sort_keys=True)
    print("BA_REPLAY_DIAGNOSTIC", row)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print("\nModded replay observations (physics unverified)\n\n    " + row, file=summary)
    if "BA_CLIENT PASS compat=true " in trace and not matched(observations):
        raise SystemExit("Missing or inconsistent replay readback and first post-event frame")
