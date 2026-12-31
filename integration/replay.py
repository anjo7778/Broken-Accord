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
        result = {"capture": outcome}
        samples = [line for line in trace.splitlines() if "BA_CLIENT RAGDOLL sampling " in line]
        if len(samples) != 1:
            return result
        for key in ("confirmedPolled", "eligible", "PRE_OVERLAP", "postFrames"):
            values = re.findall(rf"\b{key}=(\d{{1,6}})\b", samples[0])
            if len(values) == 1:
                result[key] = int(values[0])
        transitions = [line for line in trace.splitlines() if "BA_CLIENT RAGDOLL transition " in line]
        ticks = re.findall(r"\bdeathTick=(\d{1,10})\b", samples[0])
        if len(transitions) == len(ticks) == 1:
            line = transitions[0]
            ids = re.findall(r"BA_CLIENT RAGDOLL transition id=(\d{1,10}) ", line)
            if len(ids) == 1:
                result.update(id=int(ids[0]), deathTick=int(ticks[0]))
                result.update(distance(trace, ids[0], ticks[0]))
                result.update(timing(line))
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


def describe(trace):
    result = capture(trace)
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
