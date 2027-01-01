"""Reconcile the dedicated hosted Escape trial. The original images still need review."""
from collections import defaultdict
import hashlib
import json
import math
from pathlib import Path
import re
import sys

TAGS = ("ACTIVE", "PAUSED", "RESUMED")
PREFIX = "BA_CLIENT MATCH_PAUSE "


def require(ok, message):
    if not ok:
        raise ValueError(message)


def client_sample(raw):
    fields = raw.split(",")
    require(len(fields) == 11, "missing client boundary")
    us, tick = map(int, fields[:2])
    x, y, z, vx, vy, vz, hp, forward, left = map(float, fields[2:])
    require(min(us, tick) >= 0 and all(math.isfinite(v) for v in (x, y, z, vx, vy, vz, hp))
            and hp > 0 and forward == left == 0, "invalid client boundary")
    return us, tick, (x, y, z), (vx, vy, vz), hp


def resumed_state(base, before, resume, keys, steps):
    expected = {**base, "tick": str(int(base["tick"]) + 1)}
    observed = dict(before)
    server_us = int(observed.pop("us"))
    order = observed.pop("order", None)
    count = observed.pop("pairs", None)
    pending = observed.pop("stepPending", None)
    require(count == str(len(steps)) and len(steps) <= 8 and
            (pending == "false" or pending == "true" and not steps and order == "EXACT"),
            "incomplete client history")
    require(order in ("EXACT", "CLIENT_FIRST"), "unknown resume ordering")
    if steps:
        require("client" in resume and keys.get("clientPre") == steps[0].get("pre")
                and keys.get("clientPost") == steps[0].get("post"), "missing client samples")
        previous = client_sample(resume["client"])
        require(previous[0] <= int(resume["pressUs"]) and
                client_sample(steps[0]["post"])[0] <= int(keys["us"]), "ambiguous first client tick")
        frozen = tuple(float(base[k]) for k in ("x", "y", "z"))
        if order == "CLIENT_FIRST":
            require(previous[2] == frozen and previous[4] == float(base["hp"]), "changed client baseline")
    for i, step in enumerate(steps, 1):
        require(set(step) == {"index", "pre", "post", "preNeutral", "postNeutral", "cutX", "cutZ"}
                and step["index"] == str(i) and step["preNeutral"] == step["postNeutral"] == "true",
                "invalid client step")
        pre, post = client_sample(step["pre"]), client_sample(step["post"])
        require((int(resume["releaseUs"]) <= pre[0] if i == 1 else previous[0] < pre[0])
                and pre[0] < post[0] < server_us and previous[1] == pre[1] == post[1] - 1,
                "client step gap")
        for axis, label in ((0, "cutX"), (2, "cutZ")):
            p, v, q = pre[2][axis], pre[3][axis], post[2][axis]
            cut = 0 < abs(v) < 0.003 and p == q and post[3][axis] == 0
            require(step[label] == str(cut).lower(), "unobserved velocity cutoff")
            if order == "CLIENT_FIRST":
                require(cut or q == p + v, "unexplained horizontal motion")
        if order == "CLIENT_FIRST":
            require(pre[1:] == previous[1:] and post[4] == pre[4] and post[2][1] == pre[2][1],
                    "discontinuous client position, health or motion")
        previous = post
    if order == "EXACT":
        require(observed == expected, "changed at exact resume")
        return
    require(steps and previous[2] != frozen and float(observed["x"]) == previous[2][0]
            and float(observed["z"]) == previous[2][2], "unexplained final client motion")
    require(observed == {**expected, "x": observed["x"], "z": observed["z"]},
            "other change before first world tick")


def trace(lines, profile, role):
    require(profile in ("standalone", "mods") and role in ("NATO", "EDC"), "invalid matrix")
    require(lines[-2:] == ["BA_MATCH_PAUSE_LAUNCH oom=0",
                           f"BA_MATCH_PAUSE_EXIT profile={profile} role={role} code=0"], "unclean exit")
    logs = defaultdict(list)
    order = []
    for line in lines:
        require(not line.startswith(("BA_CLIENT FAIL", "BA_CLIENT DEATH")), "client failure")
        if not line.startswith(PREFIX):
            continue
        marker, who, *tokens = line[len(PREFIX):].split()
        require(who == "role=" + role, "foreign role")
        if marker == "SUMMARY":
            row = {"raw": " ".join(tokens)}
        else:
            row = dict(t.split("=", 1) for t in tokens)
            require(len(row) == len(tokens) and "role" not in row, "duplicate marker fields")
        logs[marker].append(row)
        order.append(marker)
    # Server ticks and input callbacks can interleave. Reconcile their own orders and clocks.
    server = ("START ROSTER COMBAT ACTORS FROZEN ACTORS FROZEN ACTORS FROZEN".split()
              + ["STEP"] * len(logs["STEP"]) + "IN_PLACE FIRST FOLLOW SUMMARY".split())
    client = "HUD FRAME KEY KEY HUD FRAME KEY INPUT HUD FRAME STOP END CLOSED SERVER_STOPPED".split()
    require([m for m in order if m in server] == server and [m for m in order if m not in server] == client,
            "unexpected observation sequence")
    require(order[:15] == ("START ROSTER COMBAT HUD FRAME KEY ACTORS FROZEN ACTORS FROZEN KEY "
                           "ACTORS FROZEN HUD FRAME").split()
            and order[-7:] == "HUD FRAME SUMMARY STOP END CLOSED SERVER_STOPPED".split()
            and order.index("FOLLOW") < max(i for i, m in enumerate(order) if m == "HUD"),
            "missing battle boundaries")
    mods = profile == "mods"
    flag = str(mods).lower()
    start = logs["START"][0]
    seed = int(start["seed"])
    require(start == dict(match="1", bots="8", tickets="30", seconds="120", sectors="2", survival="true",
                          synthetic="true", tacz=flag, activeragdoll=flag, seed=str(seed)), "incorrect deployment")
    roster = logs["ROSTER"][0]
    combat = logs["COMBAT"][0]
    require(roster["nato"] == roster["edc"] == "8" and int(roster["tick"]) <= int(combat["tick"])
            and int(combat["battle"]) >= 20 and int(combat["shots"]) > 0 and int(combat["seconds"]) < 120,
            "missing live combat")
    for key, action in zip(logs["KEY"], ("OPEN", "FORWARD", "RESUME"), strict=True):
        require(key["action"] == action and key["synthetic"] == "true"
                and 0 <= int(key["pressUs"]) <= int(key["releaseUs"]), "invalid key")
    opened, forward, resume = logs["KEY"]
    a, b, c = logs["FROZEN"]
    clocks = [int(x["us"]) for x in (a, b, c)]
    require(int(opened["pressUs"]) <= clocks[0] < clocks[1] <= int(forward["pressUs"])
            <= int(forward["releaseUs"]) < clocks[2] <= int(resume["pressUs"])
            and clocks[2] - clocks[0] >= 3_000_000, "incorrect pause interval")
    def state(row):
        return {k: v for k, v in row.items() if k not in ("us", "sample", "spanUs", "serverPaused")}
    base = state(a)
    for item in (combat, a, *logs["FIRST"], *logs["FOLLOW"]):
        require(item["player"] == combat["player"] and item["sector"] == "1"
                and item["reserve"] == ("30" if mods else "32") and 0 < float(item["hp"]) < math.inf
                and 0 <= int(item["progress"]) <= 12 and item["state"] and -2**31 <= int(item["rosterHash"]) < 2**31
                and all(math.isfinite(float(item[k])) for k in ("x", "y", "z"))
                and 0 < int(item["seconds"]) <= 120 and 0 <= int(item["tickets"]) <= 30,
                "invalid owner, kit or objective")
        live, pending, dying, retries, spawns, deaths, replacements = (
            int(item[k]) for k in ("live", "pending", "dying", "retries", "spawns", "deaths", "replacements"))
        require(min(live, pending, dying, retries, deaths, replacements) >= 0
                and live + pending + dying + retries == 16 and spawns == 16 + replacements == live + deaths + dying,
                "unbalanced roster")
    elapsed = int(a["battle"]) - int(combat["battle"])
    require(elapsed >= 0 and all(int(a[k]) - int(combat[k]) == elapsed for k in ("world", "tick"))
            and int(a["shots"]) >= int(combat["shots"])
            and int(combat["seconds"]) - int(a["seconds"]) == int(a["battle"]) // 20 - int(combat["battle"]) // 20,
            "pre-pause discontinuity")
    teams = {"NATO": 0, "EDC": 0}
    for actor, entry in logs["ACTORS"][0].items():
        if actor == "sample":
            continue
        side, hp, x, y, z = entry.split(",")
        require(actor.isdecimal() and actor != a["player"] and side in teams and 0 < float(hp) < math.inf
                and all(math.isfinite(float(v)) for v in (x, y, z)), "invalid frozen soldier")
        teams[side] += 1
    require(max(teams.values()) <= 8 and clocks[1] - clocks[0] >= 1_500_000, "invalid sides or spacing")
    for i, (sample, actors) in enumerate(zip(logs["FROZEN"], logs["ACTORS"], strict=True), 1):
        require(sample["sample"] == actors["sample"] == str(i) and sample["serverPaused"] == "true"
                and abs(int(sample["spanUs"]) - (clocks[i-1] - clocks[0])) <= 1 and state(sample) == base,
                "unstable frozen state")
        require(len(actors) - 1 == int(base["live"]) and {**actors, "sample": "1"} == logs["ACTORS"][0],
                "roster mismatch")
    before = logs["IN_PLACE"][0]
    first = logs["FIRST"][0]
    follow = logs["FOLLOW"][0]
    resumed_state(base, before, resume, logs["INPUT"][0], logs["STEP"])
    require(first["requestUs"] == resume["pressUs"]
            and int(first["requestUs"]) <= int(before["us"]) <= int(first["us"]), "changed before resume")
    for row, n in ((first, 1), (follow, int(follow["ticks"]))):
        require(all(int(row[k]) == int(base[k]) + n for k in ("tick", "world", "battle"))
                and int(base["seconds"]) - int(row["seconds"]) == int(row["battle"]) // 20 - int(base["battle"]) // 20
                and row["player"] == base["player"] == combat["player"], "resume discontinuity")
    dt = int(follow["elapsedUs"])
    require(abs(int(follow["us"]) - int(first["us"]) - dt) <= 1 and 20 <= int(follow["ticks"]) <= 3 + dt // 50000
            and int(follow["shots"]) - int(base["shots"]) == int(follow["newShots"]) > 0
            and (int(follow["newArrows"]) == 0 if mods else int(follow["newArrows"]) > 0), "missing normal resumed fire")
    keys = logs["INPUT"][0]
    require(keys["first"] == keys["neutral"] == "true" and keys["forwardPress"] == keys["forwardRelease"] == "1",
            "input leaked")
    active, paused_hud, resumed = logs["HUD"]
    timing_keys = {"frameRequestUs", "frameReadyUs"}
    require(timing_keys <= opened.keys() and timing_keys.isdisjoint(forward)
            and timing_keys.isdisjoint(resume), "missing or misplaced ACTIVE callback")
    request, ready = int(opened["frameRequestUs"]), int(opened["frameReadyUs"])
    press = int(opened["pressUs"])
    require(0 <= int(combat["us"]) <= int(active["us"]) <= request <= ready <= press
            <= int(opened["releaseUs"]) <= clocks[0], "invalid ACTIVE capture timing")
    # The first paused sample now follows PNG encoding. It is not the pause transition itself.
    timing = dict(activeToOpenUs=press - int(active["us"]), requestToReadyUs=ready - request,
                  openToFirstSampleUs=clocks[0] - press)
    require(int(forward["releaseUs"]) <= int(paused_hud["us"])
            <= int(resume["pressUs"]) <= int(resume["releaseUs"]) <= int(keys["us"])
            and int(follow["us"]) <= int(resumed["us"]), "bad render or input timestamps")
    previous = 0
    for tag, hud, frame in zip(TAGS, logs["HUD"], logs["FRAME"], strict=True):
        paused = tag == "PAUSED"
        screen = "PauseScreen" if paused else "world"
        for row in (hud, frame):
            require(row["tag"] == tag and row["screen"] == screen and
                    row["paused"] == row["serverPaused"] == str(paused).lower(), "frame state mismatch")
        require(frame["file"] == f"{role}-{tag}.png" and int(hud["render"]) > previous, "unordered images")
        require(hud["sector"] == "1" and 0 < int(hud["seconds"]) <= 120
                and 0 <= int(hud["tickets"]) <= 30 and 0 <= float(hud["progress"]) <= 1
                and hud["hand"] == active["hand"]
                and (hud["hand"].startswith("tacz:") if mods else hud["hand"] == "minecraft:bow"), "invalid HUD")
        previous = int(hud["render"])
    raw = logs["SUMMARY"][0]["raw"]
    require(re.fullmatch(r"RoundSummary\[[^\[\]]+\]", raw), "invalid round summary")
    fields = raw[len("RoundSummary["):-1].split(", ")
    summary = dict(part.split("=", 1) for part in fields)
    weapon = "rifleShots" if mods else "arrowsFired"
    played = role.lower() + "PlayerSeconds"
    expected = dict.fromkeys(("playerDeaths playerCombatDeaths remainingSoldiers remainingArrows soldierFallbacks "
                              "arrowsFired rifleShots targetingFailures natoPlayerSeconds edcPlayerSeconds "
                              "spectatorSeconds watcherSeconds").split(), "0")
    expected.update(matchId="1", winner="NONE", natoDeployed="8", edcDeployed="8")
    expected[weapon], expected[played] = summary[weapon], summary[played]
    require(len(fields) == len(summary) and summary == expected and int(summary[played]) > 0
            and int(summary[weapon]) >= int(follow["shots"]), "mismatched round summary")
    end = logs["END"][0]
    require(logs["STOP"][0] == dict(stage="SETUP", match="1") and int(end["neutralTicks"]) >= 2
            and end["complete"] == end["cleaned"] == end["summaryMatches"] == "true"
            and logs["CLOSED"][0] == dict(frames="3", inputsReleased="true"), "incomplete cleanup")
    return dict(seed=seed, pauseUs=clocks[2] - clocks[0], timing=timing, order=before["order"],
                steps=logs["STEP"], stepPending=before["stepPending"], follow=follow, summary=summary, hud=logs["HUD"])



def review(folder, profile, role):
    result = trace((folder / "steps.log").read_text(encoding="utf-8").splitlines(), profile, role)
    originals = folder / "frames"
    require({p.name for p in originals.iterdir()} == {f"{role}-{tag}.png" for tag in TAGS}, "unexpected frames")
    digests = set()
    for row in result["hud"]:
        path = originals / f"{role}-{row['tag']}.png"
        require(path.is_file() and not path.is_symlink(), "missing original")
        data = path.read_bytes()
        require(data.startswith(bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"))
                and data.endswith(bytes.fromhex("0000000049454e44ae426082")), "invalid 1280x720 PNG")
        row.update(file=path.name, sha256=hashlib.sha256(data).hexdigest())
        digests.add(row["sha256"])
    require(len(digests) == 3, "duplicate frames")
    return dict(profile=profile, role=role, **result)


if __name__ == "__main__":
    profile, role = sys.argv[1:]
    require(profile in ("standalone", "mods") and role in ("NATO", "EDC"), "invalid matrix")
    folder = Path("evidence") / f"match-pause-{profile}-{role}"
    result = review(folder, profile, role)
    (folder / "index.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print("BA_MATCH_PAUSE_TIMING", profile, role, *(f"{k}={v}" for k, v in result["timing"].items()))
    print(f"BA_MATCH_PAUSE_INDEX profile={profile} role={role} pauseUs={result['pauseUs']} "
          f"ticks={result['follow']['ticks']} newShots={result['follow']['newShots']} frames=3")
