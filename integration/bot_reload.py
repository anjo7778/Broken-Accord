"""Cross-check the optional GameTest summaries against the launcher's validated timelines."""
import os
from pathlib import Path
import re

from verify import hosted, require


def reconcile(steps, observations):
    guns = ("tacz:m4a1", "tacz:ak47")
    rows = steps.splitlines()
    require(len(rows) == 10 and rows[6] ==
            "BA_BOT_RELOAD PASS guns=2 shots=130 requests=6 completed=6 resupplies=0 quiet=20"
            and rows[9] == "BA_BOT_CHECK PASS synthetic=true rifles=2 cycles=6", "Missing reload summaries")
    cycles = {gun: [] for gun in guns}
    for row in rows[:6]:
        match = re.fullmatch(r"BA_BOT_CYCLE gun=(tacz:m4a1|tacz:ak47) cycle=([123]) rounds=(\d{1,2}) "
                             r"ticks=([1-9]\d{0,3}) shots=(\d{1,2})", row)
        require(match, "Invalid reload cycle")
        cycles[match[1]].append(tuple(map(int, match.groups()[1:])))
    counts = dict.fromkeys(guns, 0)
    pending = {gun: [0, 0, 0] for gun in guns}
    for line in observations.splitlines():
        fields = line.split()
        require(len(fields) == 11 and fields[0] == "BA_BOT_ROW" and fields[1] in counts, "Invalid observation")
        counts[fields[1]] += 1
        # Both guns are sampled once per tick. RELOADING includes the request
        # tick and excludes the first READY tick, exactly as Reload.ticks().
        if fields[7] == "RELOADING":
            require(fields[9] in ("1", "2", "3"), "Invalid request number")
            pending[fields[1]][int(fields[9]) - 1] += 1
    require(20 < counts[guns[0]] == counts[guns[1]] < 1500, "Unaligned observation totals")
    for gun in guns:
        require([(n, rounds, shots) for n, rounds, _, shots in cycles[gun]] ==
                [(1, 2, 1), (2, 30, 32), (3, 3, 62)], "Unexpected cycle sequence")
        require([ticks for _, _, ticks, _ in cycles[gun]] == pending[gun], "Cycle duration differs from trace")
        require(f"BA_BOT_TRACE gun={gun} ticks={counts[gun]} shots=65 native=3 conserved=true" in rows[7:9],
                "Missing or inconsistent rifle trace")
    return counts[guns[0]]


if __name__ == "__main__":
    hosted()
    root = Path("evidence/bot-reload")
    total = reconcile((root / "steps.log").read_text(), (root / "observations.txt").read_text())
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print(f"Isolated reload fixture passed with {total} observations per rifle and six cycles. "
              "Live bot behavior and animation remain unverified.", file=summary)
