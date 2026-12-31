"""Check only after main/hosted-soak.sh succeeds. It owns exit status and raw log review."""

import argparse
import json
import os
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from soak import validate as gate
from soak.validate import require


class Steps:
    """Follow the observer's actual order, including the restart boundary."""
    def __init__(self, text):
        # READY can be consumed between client callbacks. Exit markers, in contrast,
        # are mandatory and must fall between the relevant cleanup and reopen/end.
        optional = {"BA_SOAK_PHASE " + name for name in
                    ("TITLE", "LOADING", "READY", "ACTIVE", "RESULT", "DONE")}
        self.lines = iter(line for line in text.splitlines()
                          if line not in optional
                          and not re.fullmatch(r"BA_SOAK_LIVE match=\d+ tick=\d+", line))

    def expect(self, marker):
        require(next(self.lines, None) == "BA_SOAK_" + marker, "missing or unexpected " + marker.split()[0])

    def close_save(self, reopen):
        self.expect("PHASE PAUSE")
        self.expect("PHASE RETURN_CLICK")
        # The client can first observe QUIT before, during or after the server callbacks.
        events = [next(self.lines, None) for _ in range(3)]
        quit_event = "BA_SOAK_PHASE QUIT"
        require(events.count(quit_event) == 1 and [e for e in events if e != quit_event] ==
                ["BA_SOAK_PHASE SERVER_STOPPING", "BA_SOAK_PHASE SERVER_STOPPED"], "server shutdown sequence")
        self.expect("PHASE SAVE_CLOSED")
        if reopen:
            self.expect("PHASE REOPEN")
            self.expect("PHASE OPEN_SAVE")

    def audit(self, event, match, keys):
        prefix = "BA_SOAK_LIVE audit=" + event + " "
        line = next(self.lines, "")
        where = f"match {match} {event}"
        require(line.startswith(prefix), where + " out of order")
        fields = gate.unique_object([part.split("=", 1) for part in line[len(prefix):].split()])
        gate.fields(fields, keys + " match", where)
        require(fields.pop("match") == str(match), where + " stale match")
        for key, value in fields.items():
            if key not in ("role", "winner"):
                require(re.fullmatch("[0-9]+", value), where + " invalid " + key)
                fields[key] = int(value)
        return fields


def play(steps, match, ticks):
    sector, tickets, seconds, points = 1, 100, 90, 0
    peak = orders = deaths = provider = spent = 0
    for tick in range(20, ticks, 20):  # The final post tick is a result, never a live read.
        row = steps.audit("play", match, "tick sector tickets seconds points live orders deaths provider")
        where = f"match {match} tick {tick}"
        require(row["tick"] == tick and row["live"] <= 16 and row["orders"] >= orders
                and row["deaths"] >= deaths and row["provider"] >= provider, where + " roster or activity")
        peak = max(peak, row["live"])
        orders, deaths, provider = row["orders"], row["deaths"], row["provider"]
        delta = row["sector"] - sector
        require(delta in (0, 1) and row["sector"] <= 6, where + " sector")
        if delta:
            require(points >= 9 and row["points"] == 0 and row["seconds"] == 90
                    and row["live"] == 0, where + " front transfer")
        else:
            require(row["seconds"] == seconds - 1 and 0 < row["seconds"]
                    and -1 <= row["points"] - points <= 3 and row["points"] < 12, where + " scoring")
        cost = tickets + 5 * delta - row["tickets"]
        require(cost >= 0 and row["tickets"] > 0, where + " ticket increase or exhaustion")
        spent += cost
        sector, tickets, seconds, points = (row[k] for k in ("sector", "tickets", "seconds", "points"))
    require(peak > 0 and orders > 0 and deaths > 0, f"match {match} missing live combat")
    return sector, points, spent, deaths, provider, peak


def check_walk(steps, match, ticks):
    row = steps.audit("walk", match, "start release serverHeld tail clientSouth serverSouth "
                      "forward blocked callbacks clientCm serverCm steps settled samples batches")
    require(10 < row["start"] < 200 and 0 <= row["release"] - row["start"] == row["serverHeld"] <= 60
            and 1 <= row["tail"] <= 20 and row["release"] + row["tail"] < ticks, "walk window")
    require(990 <= row["clientSouth"] <= 1000 and 990 <= row["serverSouth"] <= 1000
            and 16 <= row["callbacks"] <= 60 and 2 <= row["forward"] <= row["callbacks"]
            and row["blocked"] <= row["callbacks"], "walk input")
    require(2 <= row["steps"] <= row["serverHeld"] + row["tail"] and row["settled"] == 1
            and min(row["clientCm"], row["serverCm"]) >= 40
            and abs(row["serverCm"] - row["clientCm"]) <= 15, "walk displacement")
    require(row["callbacks"] < row["samples"] <= 120 and row["batches"] <= row["steps"],
            "walk sample counts")
    previous, cursor, impulses = row["start"], 0, 0
    for _ in range(row["batches"]):
        batch = steps.audit("batch", match, "tick observed from to impulses maxMm deltaMm matched")
        span = batch["to"] - batch["from"]
        impulses += batch["impulses"]
        require(previous < batch["tick"] <= row["release"] + row["tail"]
                and cursor <= batch["from"] and batch["to"] <= min(row["samples"], batch["observed"] + 1)
                and batch["observed"] <= row["samples"] and 2 <= batch["impulses"] <= span
                and impulses <= row["forward"] and batch["matched"] == 1
                and 0 < batch["maxMm"] < 1000 and 1000 <= batch["deltaMm"] <= span * (batch["maxMm"] + 1) + 200,
                "uncorroborated server displacement")
        previous, cursor = batch["tick"], batch["to"]
    return row


def check(mode, out, records, env):
    gate.hosted(env)
    short = mode == "preflight"
    require(mode in ("preflight", "full") and env.get("START_SCALE", "full") == "full"
            and env.get("BA_SCALE", "full") == "full", "wrong mode or scale")
    require(not (out / ("trace.json" if short else "partial.json")).exists(), "mixed traces")
    trace = gate.read_json(out / ("partial.json" if short else "trace.json"))
    gate.check_identity(trace, env)
    gate.fields(trace, "GITHUB_SHA GITHUB_RUN_ID GITHUB_RUN_ATTEMPT packaged launch minecraft neoforge "
                "java variant scale botsPerSide tickets secondsPerSector rounds end errors "
                "soldierFallbacks targetingFailures", "trace")
    jars = gate.expected_jars(records, env, "combined")
    require(trace["packaged"] == jars and trace["launch"] == "packaged-singleplayer"
            and trace["minecraft"] == "1.21.1" and trace["neoforge"] == "21.1.262"
            and gate.integer(trace, "java") == 21 and trace["variant"] == "combined"
            and trace["scale"] == "full" and gate.integer(trace, "botsPerSide") == 8
            and gate.integer(trace, "tickets") == 100 and gate.integer(trace, "secondsPerSector") == 90,
            "wrong loaded files or workload")
    require(trace["end"] == ("partial" if short else "complete")
            and all(gate.integer(trace, k) == 0 for k in ("errors", "soldierFallbacks", "targetingFailures")),
            "unclean run")
    rounds = trace["rounds"]
    require(isinstance(rounds, list) and (len(rounds) == 2 if short else len(rounds) >= 4), "round count")
    validation = out / "validation.log"
    if short:
        require(not validation.exists(), "unexpected endurance verdict")
    else:
        # The launcher already ran the unmodified validator with the real process exit.
        verdict = gate.read_json(validation)
        gate.check_identity(verdict, env)
        metrics = gate.measure(rounds, 8)
        require(verdict["passed"] is True and verdict["classification"] == "full"
                and all(verdict[k] == trace[k] for k in ("variant", "scale", "botsPerSide", "packaged"))
                and all(verdict[k] == v for k, v in metrics.items()), "unmatched validator verdict")

    steps = Steps((out / "steps.log").read_text(encoding="utf-8"))
    files = ", ".join(f"{k}={v}" for k, v in sorted(jars.items()))
    steps.expect("LOADED variant=combined scale=full files={" + files + "}")
    previous = active = combat = spent = advances = shots = provider = observations = 0
    max_gap = exits = 0
    last = None
    for index, row in enumerate(rounds, 1):
        match = gate.check_round(row, index, 8)
        require(last is None or match == last + 1, "nonconsecutive match")
        last = match
        role = "NATO" if index == 1 or (index > 3 and combat == 0) else "EDC" if index == 2 else "SPECTATE"
        require(row["role"] == ("spectator" if role == "SPECTATE" else role.lower()), "role order")
        require(steps.audit("start", match, "role sectors tickets seconds live") ==
                dict(role=role, sectors=6, tickets=100, seconds=90, live=0), "dirty opening")
        steps.expect(f"START match={match} role={role}")
        ticks = 0
        for i, sample in enumerate(row["samples"]):
            start, end = gate.check_window(sample, f"match {match} sample {i}")
            limit = gate.MAX_RESTART_MS if index > 1 and i == 0 else 0
            require(0 <= start - previous <= limit, "discontinuous play")
            max_gap = max(max_gap, start - previous)
            active += end - start
            previous = end
            ticks += sample["ticks"]
        sector, points, cost, deaths, targets, peak = play(steps, match, ticks)
        observations += (ticks - 1) // 20
        winner = row["winner"].upper()
        result = steps.audit("result", match, "ticks winner shots arrows combat roster")
        require(result["winner"] == winner and result["ticks"] == ticks and result["shots"] > 0
                and result["arrows"] == result["roster"] == 0 and result["combat"] <= row["playerDeaths"],
                f"match {match} weapon, result or cleanup mismatch")
        require(winner != "NATO" or (sector == 6 and points >= 9 and ticks % 20 == 0),
                "attacker win without final capture")
        require(cost <= deaths + (row["playerDeaths"] if role == "NATO" else 0), "unexplained ticket loss")
        combat += result["combat"]
        shots += result["shots"]
        provider += targets
        spent += cost
        advances += sector - 1
        steps.expect(f"RESULT match={match} winner={winner} activeMs={active} combatDeaths={combat}")
        if index == 1:
            motion = check_walk(steps, match, ticks)
        clean = steps.audit("clean", match, "held moving cm pending keys")
        require(clean["pending"] == clean["keys"] == 0, "stale input")
        if index == 1:
            require(clean["held"] == motion["callbacks"] and clean["moving"] == motion["steps"]
                    and clean["cm"] == motion["serverCm"], "walk cleanup mismatch")
            walk = clean["cm"]
        else:
            require(clean["held"] == clean["moving"] == clean["cm"] == 0, "replayed movement")
        reopen = index == (1 if short else 3)
        require(row["reopenedAfter"] is reopen, "wrong reopen boundary")
        if reopen or index == len(rounds):
            steps.close_save(reopen)
            exits += 1
        if reopen:
            steps.expect(f"REOPEN match={match}")
        print(f"BA_PLAY match={match} role={role} ticks={ticks} peakLive={peak} lastSector={sector} "
              f"observedSpend={cost} deathsBeforeResult={deaths} shots={result['shots']} clean=true")
    end = "PREFLIGHT" if short else "COMPLETE"
    steps.expect(f"{end} rounds={len(rounds)} activeMs={active} combatDeaths={combat}")
    require(next(steps.lines, None) is None, "extra records after shutdown")
    require(spent > 0 and advances > 0 and provider > 0, "missing ticket spend, advance or provider activity")
    require(short or combat > 0, "no attributed combat death")
    return dict(mode=mode, endurance=not short, rounds=len(rounds), restarts=len(rounds)-1,
                verifiedSaveClosures=exits, maxRestartGapMs=max_gap,
                activeMs=active, liveReads=observations, walkCm=walk, observedTicketSpend=spent,
                advances=advances, shots=shots, observedProviderTargets=provider, combatDeaths=combat,
                **{k: trace[k] for k in gate.IDENTITY})


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("preflight", "full"))
    parser.add_argument("out", type=Path)
    parser.add_argument("records", type=Path)
    args = parser.parse_args()
    try:
        print("BA_PLAY_PASS", json.dumps(check(args.mode, args.out, args.records, os.environ), sort_keys=True))
    except (OSError, KeyError, ValueError, TypeError, OverflowError, RecursionError) as error:
        sys.exit(f"BA_PLAY_INVALID {error}")
