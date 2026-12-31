"""Describe slow windows after the hosted combined soak passes. No M3 verdict."""

import argparse
import json
import os
from pathlib import Path
import sys

from soak import validate as gate


def describe(rounds, count_key, p95_key):
    windows = over = total = minimum = maximum = longest = 0
    by_role = {role: 0 for role in sorted(gate.ROLES)}
    by_phase = dict(first=0, interior=0, last=0, only=0)
    worst = None
    after_reopen = False
    for row in rounds:
        streak = 0
        samples = row["samples"]
        for index, sample in enumerate(samples):
            windows += 1
            count, p95 = sample[count_key], sample[p95_key]
            total += count
            phase = ("only" if len(samples) == 1 else "first" if index == 0
                     else "last" if index == len(samples) - 1 else "interior")
            if worst is None or p95 > worst["p95Ms"]:
                worst = dict(matchId=row["matchId"], role=row["role"], window=index + 1,
                             phase=phase, roundAfterReopen=after_reopen,
                             fromMs=sample["fromMs"], toMs=sample["toMs"],
                             count=count, p95Ms=p95, sampledHeapBytes=sample["sampledHeapBytes"])
            # SoakWindows uses rank ceil(.95 * count) and rounds up to 0.1 ms.
            # A bin of 50.0 therefore cannot include an interval above 50 ms.
            above_rank = count // 20
            if p95 > 50:
                minimum += above_rank + 1
                maximum += count
                over += 1
                by_role[row["role"]] += 1
                by_phase[phase] += 1
                streak += 1
                longest = max(longest, streak)
            else:
                maximum += above_rank
                streak = 0
        after_reopen = row["reopenedAfter"]
    return dict(windows=windows, windowsP95Over50Ms=over, slowWindowsByRole=by_role,
                slowWindowsByPhase=by_phase, longestSlowWindowStreakWithinRound=longest,
                observations=total, minObservationsOver50Ms=minimum,
                maxObservationsOver50Ms=maximum, worstWindow=worst)


def diagnose(directory, records, env):
    gate.hosted(env)
    receipt = gate.read_json(directory / "validation.log")
    gate.check_identity(receipt, env)
    gate.require(receipt.get("passed") is True and receipt.get("classification") == "full",
                 "need a successful full soak receipt")
    trace = gate.read_json(directory / "trace.json")
    # A positive receipt requires exit 0. Replay that validation against the same
    # attempt's build records before printing any timings. Never issue a new receipt.
    checked = gate.validate(trace, records, "combined", "full", 0, env)
    gate.require(checked == receipt, "receipt differs from validated trace")
    rounds = trace["rounds"]
    return dict(**{key: receipt[key] for key in gate.IDENTITY},
                diagnostic="combined-full-soak-windows", activeMs=receipt["activeMs"],
                ticks=describe(rounds, "ticks", "tickP95Ms"),
                frameIntervals=describe(rounds, "frames", "frameIntervalP95Ms"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="successful combined full soak folder")
    parser.add_argument("records", type=Path, help="same-attempt build records")
    args = parser.parse_args()
    try:
        print(json.dumps(diagnose(args.directory, args.records, os.environ), sort_keys=True))
    except (OSError, ValueError, TypeError, OverflowError, RecursionError) as error:
        sys.exit(f"BA_SOAK_WINDOWS_INVALID {error}")
