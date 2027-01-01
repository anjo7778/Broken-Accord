"""Check a single hosted observer log after the ordinary spectator checks."""
import json
import re
import sys


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def check(arm, trace, lines):
    require(arm in ("control", "audio", "loading", "combined") and trace in ("true", "false"),
            "Unknown presentation trial")
    staged = arm in ("loading", "combined")
    filtered = arm in ("audio", "combined")
    rows = {}
    for number, line in enumerate(lines):
        marker = re.search(r"\bBA_(SPECTATOR_(?:PREP|WARMUP|FRAME|DRAIN|DONE)|PROFILE_RESULT|"
                           r"GUN_CHANNEL|AUDIO|CUE) (.*)", line)
        if marker:
            rows.setdefault(marker[1], []).append((number, marker[2].strip()))

    def one(key):
        items = rows.get(key, [])
        require(len(items) == 1, f"Expected one {key} record")
        return items[0]

    prep, initial = one("SPECTATOR_PREP")
    warm, proof = one("SPECTATOR_WARMUP")
    sampled, result = one("PROFILE_RESULT")
    drained, end = one("SPECTATOR_DRAIN")
    require(prep < warm < sampled < drained < one("SPECTATOR_DONE")[0], "Presentation order")
    match = json.loads(result)["matchId"]
    require(match > 0 and json.loads(proof)["matchId"] == match, "Presentation match")
    prefix = f"arm={arm} matchId={match}"
    require(end == prefix, "Teardown mismatch")
    start = re.fullmatch(rf"arm={arm} trace={trace} matchId={match} startToLiveNanos=([1-9]\d*) "
                         r"live=(\d+) tick=0 orders=0 shots=0 deaths=0", initial)
    require(start and int(start[2]) == (16 if staged else 0), "Unexpected start or staged roster")
    frames = rows.get("SPECTATOR_FRAME", [])
    if trace == "false":
        require(not frames and not any(k in rows for k in ("GUN_CHANNEL", "AUDIO", "CUE")),
                "Tracing contaminated the timing trial")
        return
    names = [f"{prefix} name=live"]
    if staged:
        names.insert(0, f"{prefix} name=opening")
    require([value for _, value in frames] == names and prep < frames[-1][0] < warm
            and (not staged or frames[0][0] < prep), "Missing or late original frame")
    channel, receipt = one("GUN_CHANNEL")
    audio, summary = one("AUDIO")
    require(warm < channel < audio < drained, "Unmatched audio teardown")
    gun = re.fullmatch(r"tracked=(\d+) confirmed=(\d+) overwritten=(\d+)", receipt)
    require(gun, "Invalid channel receipt")
    tracked, confirmed, overwritten = map(int, gun.groups())
    report = re.fullmatch(r"enabled=(true|false) requested=(\[[0-9, ]+\]) admitted=(\[[0-9, ]+\])", summary)
    require(report and report[1] == str(filtered).lower(), "Wrong audio arm")
    requested, admitted = json.loads(report[2]), json.loads(report[3])
    require(len(requested) == len(admitted) == 12
            and all(a <= r for a, r in zip(admitted, requested))
            and (filtered or requested == admitted), "Invalid admission totals")
    print("BA_GUN_CHANNEL", receipt)
    print("BA_AUDIO", summary)
    seen = set()
    for index, cue in rows.get("CUE", []):
        record = re.fullmatch(r"id=([a-z0-9_.-]+:[a-z0-9_./-]+) requests=(\d+) withheld=(\d+)", cue)
        require(record and audio < index < drained and record[1] not in seen and len(seen) < 96
                and int(record[3]) <= int(record[2]) and (filtered or int(record[3]) == 0),
                "Invalid cue detail")
        seen.add(record[1])
        print("BA_CUE", cue)
    require(confirmed > 0 and confirmed + overwritten <= tracked <= sum(admitted[:3]),
            "No confirmed TaCZ gun starts or inconsistent channel counts")
    print(f"BA_PRESENTATION_AUDIO withheld={sum(requested) - sum(admitted)} unconfirmed={tracked - confirmed}")


if __name__ == "__main__":
    with open(sys.argv[3], encoding="utf-8", errors="replace") as log:
        check(sys.argv[1], sys.argv[2], log)
