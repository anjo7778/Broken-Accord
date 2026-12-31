"""Index original hosted client frames. Motion quality still needs human review."""

import hashlib
import json
import math
import os
from pathlib import Path
import re
import sys
from uuid import UUID

PHASES = ("WALK", "SPRINT", "CROUCH", "FIRE", "DEATH", "VANILLA")
POSE_PHASES = ("NATO", "REDUCED", *PHASES)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def review_pose(records, frames, rifles, subject="EDC"):
    """Join each sampled draw to its original image. Skipped and death draws stay visible."""
    views = iter(records.get("RIFLE_VIEW", []))
    checks = records.get("RIFLE_CHECK", [])
    require([c["phase"] for c in checks] == list(POSE_PHASES), "missing or reordered weapon checks")
    render = total = 0
    for phase, check in zip(POSE_PHASES, checks, strict=True):
        live = phase not in ("DEATH", "VANILLA")
        opponent = "EDC" if subject == "NATO" else "NATO"
        side = opponent if phase in ("NATO", "REDUCED") else "NONE" if phase == "VANILLA" else subject
        expected = ("tacz:m4a1" if side == "NATO" else "tacz:ak47") if rifles else "minecraft:bow"
        paired = armed = unrelated = death_holds = 0
        for frame in frames[phase]:
            view = next(views, None)
            require(view and view["phase"] == phase and view["file"] == frame["file"]
                    and view["uuid"] == frame["uuid"] and view["side"] == side
                    and int(view["age"]) == frame["age"] and int(view["render"]) > render,
                    "unmatched weapon view " + phase)
            render = int(view["render"])
            total += 1
            draws, skipped, vanilla = (int(view[k]) for k in ("draws", "bypassed", "vanilla"))
            require(view["bad"] == "0" and view["held"] in ("true", "false")
                    and view["reduced"] == str(phase == "REDUCED").lower()
                    and frame["same"] in ("true", "false") and skipped >= 0
                    and draws in (0, 1) and vanilla in (0, 1)
                    and ((phase != "VANILLA" and not vanilla) or draws == skipped == 0)
                    and (not vanilla or phase in ("VANILLA", "DEATH")),
                    "invalid weapon draw " + phase)
            present = frame["same"] == "true"
            alive = view["clientAlive"] == "true"
            require(view["livePhase"] == str(live).lower() and view["clientAlive"] in ("true", "false")
                    and (not alive or present), "invalid life state " + phase)
            pair = draws == 1 and skipped == 0 and present
            held = view["held"] == "true"
            if vanilla and phase == "DEATH":
                # The roster can release the same dead actor before its client model disappears.
                # This is neither a rifle pose nor a sample of the separate vanilla control.
                require(present and not alive and view["item"] != "unobserved",
                        "invalid post-roster death draw")
            require(view["paired"] == str(pair).lower() and (not held or rifles and draws == 1 and alive),
                    "incorrect weapon pairing " + phase)
            if draws and rifles:
                require(0 <= float(view["progress"]) <= 1, "invalid aiming progress")
            else:
                require(view["progress"] == "na", "unexpected aiming progress")
            if not draws and not vanilla:
                require(view["item"] == "unobserved", "unbound item")
            if live and pair:
                require(alive and view["item"] == expected, "wrong equipped item or dead actor " + phase)
                paired += 1
                armed += held
            if phase == "DEATH":
                death_holds += held
            unrelated += int(phase == "VANILLA" and present and vanilla == 1)
            frame["weapon"] = view
        require(check == dict(phase=phase, paired=str(paired), armed=str(armed),
                              unrelated=str(unrelated), bad="0"), "weapon totals " + phase)
        if live:
            minimum = 2 if phase == "FIRE" else 6
            require(paired >= minimum, "too few completed draws " + phase)
            if rifles and phase in ("NATO", "REDUCED", "WALK", "FIRE"):
                require(armed >= minimum, "too few verified holds " + phase)
        elif phase == "VANILLA":
            require(unrelated > 0, "missing vanilla weapon control")
        print(f"BA_GAIT_WEAPON phase={phase} paired={paired} armed={armed} unrelated={unrelated} deathHolds={death_holds}")
    require(next(views, None) is None and records.get("RIFLE_PASS") == [dict(frames=str(total), restored="true")],
            "unmatched weapon totals or preference restoration")


def review_routes(lines):
    """Join the transition callbacks even when later casualty checks fail."""
    events = iter(line for line in lines if line.startswith((
        "BA_CLIENT RIFLE_HAND ", "BA_CLIENT RIFLE_ROUTE ", "BA_CLIENT RIFLE_CALL ")))
    identity = ("file", "render", "phase", "age", "fired", "uuid", "calls")
    rows = []
    images = set()
    unknown = 0

    def parse(line, tag):
        require(line.startswith("BA_CLIENT RIFLE_" + tag + " "), "missing or reordered " + tag)
        fields = line.split()[2:]
        row = dict(field.split("=", 1) for field in fields)
        require(len(row) == len(fields), "duplicate field in " + tag)
        return row

    for line in events:
        hand = parse(line, "HAND")
        phase, age = hand["phase"], int(hand["age"])
        if not (phase == "CROUCH" and age >= 55 or phase == "FIRE" and 0 <= age <= 30):
            continue
        route = parse(next(events, ""), "ROUTE")
        require(all(route[k] == hand[k] for k in (*identity, "draws", "bypassed")), "route mismatch")
        pre, post, canceled, calls = (int(route[k]) for k in ("pre", "post", "canceled", "calls"))
        require(0 <= calls <= 2 and 0 <= canceled <= pre and 0 <= post <= pre, "invalid route counts")
        if rows:
            prior = rows[-1]
            require(int(route["render"]) == int(prior["render"]) + 1 and route["uuid"] == prior["uuid"]
                    and int(route["fired"]) >= int(prior["fired"])
                    and (phase == prior["phase"] and age >= int(prior["age"])
                         or prior["phase"] == "CROUCH" and phase == "FIRE"), "broken render sequence")
        if phase == "FIRE" and len(images) < 65:
            require(re.fullmatch(r"gait-\d+-FIRE-" + str(age), route["file"]), "missing FIRE image")
            require(route["file"] not in images, "duplicate FIRE image")
            images.add(route["file"])
        else:
            require(route["file"] == "none", "unexpected transition file")
        attachments = []
        for i in range(1, calls + 1):
            call = parse(next(events, ""), "CALL")
            require(all(call[k] == hand[k] for k in identity) and int(call["ordinal"]) == i,
                    "misattributed attachment")
            if i == 1:
                require(all(call[k] == hand[k] for k in ("step", "tickAge", "pose", "hand", "matrix")),
                        "first call disagrees with summary")
            basis = json.loads(call["matrix"])
            arms = [arm.split(",") for arm in call["hand"].split("/")]
            require(isinstance(basis, list) and len(basis) == 16
                    and all(type(x) in (int, float) and math.isfinite(x) for x in basis)
                    and len(arms) == 2 and all(len(a) == 3 and all(math.isfinite(float(v)) for v in a) for a in arms)
                    and 0 <= int(call["step"]) <= 5 and int(call["tickAge"]) >= 0
                    and re.fullmatch("[A-Z_]+", call["pose"]) and call["held"] in ("true", "false"),
                    "invalid hand call")
            if call["callers"] == "unknown":
                unknown += 1
            else:
                stack = call["callers"].split(",")
                require(1 <= len(stack) <= 6 and all(re.fullmatch(
                    r"[A-Za-z0-9_.$]{1,96}#[A-Za-z0-9_.$]{1,96}", caller) for caller in stack),
                    "invalid caller context")
            attachments.append(call)
        rows.append({**route, "attachments": attachments})
    require(rows and rows[0]["phase"] == "CROUCH" and rows[0]["fired"] == "0"
            and images and int(rows[-1]["fired"]) > 0, "incomplete shot transition")
    print(f"BA_GAIT_ROUTE renders={len(rows)} images={len(images)} unknown={unknown} "
          f"duplicates={sum(r['calls'] == '2' for r in rows)}")
    require(not unknown, "inconclusive caller context")
    return rows


def review_hands(lines, frames):
    """Keep hand attachment observations separate from the eventual item transform."""
    images = iter(image for group in frames.values() for image in group)
    previous = fired = compared = changed = 0
    last = (-1, -1)
    extra = []
    actor = frames["WALK"][0]["uuid"]
    for line in lines:
        if not line.startswith("BA_CLIENT RIFLE_HAND "):
            continue
        fields = line.split()[2:]
        row = dict(t.split("=", 1) for t in fields)
        render, age, calls, step = (int(row[k]) for k in ("render", "age", "calls", "step"))
        require(len(row) == len(fields) and render > previous and age >= 0 and calls >= 0, "invalid hand trace")
        previous = render
        phase = row["phase"]
        order = POSE_PHASES.index(phase), age
        require(order >= last and row["held"] in ("true", "false") and int(row["draws"]) >= 0
                and int(row["bypassed"]) >= 0, "incorrect hand sequence")
        last = order
        if phase == "FIRE":
            require(int(row["fired"]) >= fired, "shot count reversed")
            fired = int(row["fired"])
        else:
            require(row["fired"] == "0", "unbound shot count")
        if row["file"] == "none":
            require(row["uuid"] == actor and (phase == "FIRE" and age <= 30 or phase == "CROUCH" and age >= 55),
                    "unexpected extra hand sample")
            extra.append(row)
        else:
            frame = next(images, None)
            require(frame and all(row[k] == frame["weapon"][k] for k in
                    ("file", "render", "phase", "age", "uuid", "held", "draws", "bypassed")), "unmatched hand")
            frame["hand"] = row
        for name in ("original", "draw", "hand"):
            if row[name] != "na":
                arms = [arm.split(",") for arm in row[name].split("/")]
                require(len(arms) == 2 and all(len(a) == 3 and all(math.isfinite(float(v)) for v in a)
                                             for a in arms), "invalid arm rotation")
        if calls:
            basis = json.loads(row["matrix"])
            require(isinstance(basis, list) and len(basis) == 16 and all(type(x) in (int, float) and math.isfinite(x) for x in basis)
                    and row["hand"] != "na" and int(row["tickAge"]) >= 0 and row["pose"] != "unobserved",
                    "invalid attachment")
        else:
            require(step == -1 and row["matrix"] == row["hand"] == "na" and row["pose"] == "unobserved"
                    and row["tickAge"] == "-1", "unexpected attachment")
        observed = calls == 1 and step == 4 and row["draw"] != "na"
        if observed:
            require(row["original"] != "na" and int(row["draws"]) == 1 and int(row["bypassed"]) == 0,
                    "missing attachment draw")
        same = observed and row["draw"] == row["hand"]
        require(row["observed"] == str(observed).lower() and row["sameRot"] == str(same).lower(),
                "inconsistent hand comparison")
        if phase == "FIRE" and observed:
            compared += 1
            changed += not same
    require(next(images, None) is None, "missing hand observations")
    print(f"BA_GAIT_HAND extra={len(extra)} fireCompared={compared} fireChanged={changed} lastFired={fired}")
    return extra


def review_provider(lines, frames, subject):
    """Match both actor identities and the uninterrupted render sequence to the same casualty."""
    def records(prefix):
        for line in lines:
            if line.startswith(prefix):
                fields = line[len(prefix):].split()
                data = dict(field.split("=", 1) for field in fields)
                require(len(data) == len(fields), "duplicate provider field")
                yield data

    start, = records("BA_CLIENT PROVIDER START ")
    end, = records("BA_CLIENT PROVIDER END ")
    source, = records("BA_CLIENT GAIT SOURCE ")
    match = start["match"]
    opponent = "EDC" if subject == "NATO" else "NATO"
    require(int(match) > 0 and start == dict(profile="ragdollified", tacz="true", gore="false",
            trauma="false", performance="false", subject=subject, opponent=opponent, match=match, tickets="30"),
            "provider isolation or subject mismatch")
    stop = int(end["tick"])
    require(end == dict(match=match, subject=subject, events="1", owned="true", kills="1", otherKills="0",
            deaths="1", tickets="29" if subject == "NATO" else "30", replacements="0", tick=str(stop)),
            "wrong provider accounting")
    require(source["count"] == "1" and source["attacker"] == source["projectileOwner"] == "true"
            and source["direct"] == "EntityKineticBullet" and source["canceled"] == "false",
            "uncredited provider casualty")
    captures = records("BA_CLIENT PROVIDER FRAME ")
    prior, ids, total = None, {}, 0
    for phase, group in frames.items():
        for frame in group:
            row = next(captures, None)
            view = frame["weapon"]
            require(row and row["match"] == match and row["same"] == frame["same"]
                    and row["alive"] == view["clientAlive"]
                    and all(row[k] == view[k] for k in ("file", "render", "side", "uuid")),
                    "provider frame identity mismatch")
            actor = int(row["id"])
            require(actor > 0 and ids.setdefault(row["uuid"], actor) == actor
                    and all(math.isfinite(float(row[k])) for k in ("x", "y", "z", "camX", "camY", "camZ")),
                    "invalid provider actor or camera")
            require(0 < int(row["tick"]) <= stop and int(row["clientTime"]) >= 0, "invalid provider clock")
            if prior:
                require(int(row["ns"]) > int(prior["ns"]) and int(row["tick"]) >= int(prior["tick"]),
                        "reversed capture")
                if phase in ("DEATH", "VANILLA") or (phase == "FIRE" and frame is not group[0]):
                    require(int(row["render"]) == int(prior["render"]) + 1, "missing provider render")
            frame["provider"] = prior = row
            total += 1
    require(next(captures, None) is None and total <= 850 and len(set(ids.values())) == len(ids) == 3,
            "invalid provider frame inventory")
    print(f"BA_GAIT_PROVIDER subject={subject} match={match} captures={total} owned=true visuals=pending")


def review(folder, *, pose=False):
    records = {}
    sequence = []
    phases = POSE_PHASES if pose else PHASES
    moving = phases[:-3]
    weapon_order = []
    lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
    for line in lines:
        if line.startswith(("BA_CLIENT RIFLE_VIEW ", "BA_CLIENT RIFLE_CHECK ")):
            require(pose, "weapon evidence requires pose review")
            _, event, *tokens = line.split()
            if event == "RIFLE_CHECK" and tokens[:1] == ["PASS"]:
                event, tokens = "RIFLE_PASS", tokens[1:]
            fields = dict(token.split("=", 1) for token in tokens)
            require(len(fields) == len(tokens), "duplicate weapon field")
            records.setdefault(event, []).append(fields)
            weapon_order.append(event)
        if line.startswith("BA_CLIENT GAIT "):
            _, _, event, *tokens = line.split()
            if event in ("FRAME", "PASS"):
                weapon_order.append(event)
            if event in ("CONFIG", "START", "STOP", "PASS"):
                sequence.append(event)
            if event in ("START", "STOP", "RESULT", "TRACE", "FRAME", "TRAVEL", "PASS", "CONFIG"):
                fields = dict(token.split("=", 1) for token in tokens)
                require(len(fields) == len(tokens), "duplicate field in " + event)
                records.setdefault(event, []).append(fields)

    start, = records["START"]
    stop, = records["STOP"]
    passed, = records["PASS"]
    # The fresh diagnostic keeps the combined mod set and changes one preference.
    profiles = {"gait-standalone": ("false", "false"), "gait-rifle": ("true", "false"),
                "gait-mods": ("true", "true"), "gait-fresh": ("true", "true")}
    providers = {"gait-ragdollified-edc": "EDC", "gait-ragdollified-nato": "NATO"}
    subject = providers.get(folder.name, "EDC")
    if folder.name in providers:
        require(pose, "provider requires pose observations")
        profiles[folder.name] = ("true", "false")
    else:
        require(not any(line.startswith("BA_CLIENT PROVIDER ") for line in lines), "unexpected provider on control")
    require(folder.name in profiles, "unknown variant")
    if folder.name == "gait-fresh":
        require(sequence == ["CONFIG", "START", "STOP", "CONFIG", "PASS"],
                "missing or reordered fresh configuration")
        expected = [dict(phase=phase, variant="fresh", stored="always", enabled="true",
                         physics="true", pillager="true") for phase in ("start", "stop")]
        require(records["CONFIG"] == expected, "unexpected fresh configuration")
    else:
        require("CONFIG" not in records, "unexpected configuration on control")
    for marker in (start, passed):
        require((marker.get("mods"), marker.get("ragdoll")) == profiles[folder.name],
                "wrong or incomplete loaded mod set for " + folder.name)
    require(start["side"] == subject and stop["kills"] == "1" and stop["cleaned"] == passed["cleaned"] == "true",
            "missing casualty or cleanup")
    actor, ally, control = UUID(start["uuid"]), UUID(start["ally"]), UUID(stop["control"])
    require(len({actor, ally, control}) == 3, "reused actor")
    for event, expected in (("RESULT", phases), ("TRACE", phases), ("TRAVEL", moving)):
        require([row["phase"] for row in records[event]] == list(expected), "missing or reordered " + event)
    require(all(float(row["blocks"]) > 3 and row["shots"] == row["arrows"] == "0"
                for row in records["TRAVEL"]), "unverified travel")

    frames = {phase: [] for phase in phases}
    names = set()
    previous = 0
    for index, row in enumerate(records["FRAME"], 1000):
        match = re.fullmatch(r"gait-(\d+)-([A-Z]+)-(\d+)", row["file"])
        require(match and int(match[1]) == index and match[2] in phases, "invalid sequence")
        phase, age = match[2], int(match[3])
        require(phases.index(phase) >= previous, "phase went backwards")
        previous = phases.index(phase)
        expected_actor = control if phase == "VANILLA" else ally if phase in ("NATO", "REDUCED") else actor
        require(UUID(row["uuid"]) == expected_actor, "wrong actor in " + phase)
        name = row["file"] + ".png"
        path = folder / name
        require(path.is_file() and not path.is_symlink(), "missing original " + name)
        with path.open("rb") as source:
            require(source.read(24) == bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"),
                    "expected 1280x720 PNG " + name)
            source.seek(0)
            digest = hashlib.file_digest(source, "sha256").hexdigest()
        elapsed = int(row["elapsedMs"])
        group = frames[phase]
        require((elapsed >= int(group[-1]["elapsedMs"]) and age >= group[-1]["age"]) if group else elapsed == 0,
                "frame clock mismatch " + phase)
        names.add(name)
        group.append({**row, "age": age, "sha256": digest})
    require(names == {p.name for p in folder.glob("gait-*.png")}, "extra originals")

    for result, trace in zip(records["RESULT"], records["TRACE"], strict=True):
        phase = result["phase"]
        group = frames[phase]
        require(len(group) == int(result["frames"]) > 0 and group[-1]["elapsedMs"] == result["spanMs"],
                "frame total or duration mismatch " + phase)
        present = sum(row["same"] == "true" for row in group)
        require(present == int(trace["present"]), "identity count mismatch " + phase)
        require(result["bad"] == "0" and result["restored"] == result["applied"], "pose mismatch " + phase)
        if phase in moving:
            require(present >= 6 and int(trace["movingApplied"]) >= 3 and int(trace["post"]) >= 6,
                    "missing moving actor " + phase)
            if pose:
                require(int(trace["pre"]) >= 6 and int(result["applied"]) >= 6 and int(result["changed"]) >= 3
                        and float(result["travel"]) > 2 and all(12 <= f["age"] <= 46 for f in group),
                        "incomplete motion " + phase)
                if phase == "SPRINT":
                    require(int(result["sprint"]) >= 3, "missing sprint")
                if phase == "CROUCH":
                    require(int(result["crouch"]) >= 3 and float(result["sink"]) > 2, "missing crouch")
        if phase == "VANILLA":
            require(present > 0 and result["applied"] == "0" and int(result["vanilla"]) > 0,
                    "missing unrelated control")
        print(f"BA_GAIT_INDEX phase={phase} frames={len(group)} present={present} spanMs={result['spanMs']}")
    if pose:
        require(weapon_order == ["RIFLE_VIEW", "FRAME"] * len(names)
                + ["RIFLE_CHECK"] * len(phases) + ["RIFLE_PASS", "PASS"], "wrong weapon event order")
        review_pose(records, frames, start["mods"] == "true", subject)
        if folder.name in providers:
            review_provider(lines, frames, subject)
    return frames


if __name__ == "__main__":
    require(os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and os.environ.get("RUNNER_OS") == "Linux",
            "hosted Linux only")
    folder = Path(sys.argv[1])
    report = {k: os.environ[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    mode = sys.argv[2:]
    if mode == ["--routes"]:
        lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
        report.update(variant=folder.name, diagnosticOnly=True, transitions=review_routes(lines))
        for route in report["transitions"]:
            if route["file"] != "none":
                image = folder / (route["file"] + ".png")
                require(image.is_file() and not image.is_symlink(), "missing attachment image")
                with image.open("rb") as stream:
                    require(stream.read(24) == bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"),
                            "unexpected attachment image size")
                    stream.seek(0)
                    route["sha256"] = hashlib.file_digest(stream, "sha256").hexdigest()
        (folder / "routes.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        sys.exit(0)
    require(mode in ([], ["--pose"], ["--pose", "--hand"]), "unexpected review mode")
    report.update(variant=folder.name, frames=review(folder, pose="--pose" in mode), visualReview="pending")
    if "--hand" in mode:
        lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
        report["additionalHands"] = review_hands(lines, report["frames"])
    (folder / "frames.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
