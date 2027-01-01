"""Index hosted 1v1 enemy nameplate originals. Glyph and backdrop review stays manual."""
from collections import defaultdict
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from uuid import UUID

from verify import hosted, require


PREFIX = "BA_CLIENT LABELS "
POSES = "BEFORE ENTER COVER HOLD EXIT AFTER".split()
PASSAGE = "BEFORE ENTER-EDGE1 ENTER-EDGE2 ENTER COVER HOLD EXIT-EDGE1 EXIT-EDGE2 EXIT AFTER".split()
RENDERER = "org.brokenaccord.client.RiflemanRenderer"


def tags(role, frames):
    names = [row["tag"] for row in frames]
    first = ["L1-" + tag for tag in PASSAGE]
    require(role in ("NATO", "EDC", "SPECTATE") and len(names) <= 180, "role or frame cap")
    if role == "SPECTATE":
        require(names == first, "spectator passage")
        return None
    require(names[:11] == first + ["DEATH"] and names[-10:] == ["L2-" + tag for tag in PASSAGE],
            "missing life, edge or death frame")
    middle = names[11:-10]
    returns = sum(name.startswith("RETURN-") for name in middle)
    require(returns >= 1 and middle == [
        ("RETURN-" if i <= returns else "REACQUIRE-") + str(i) for i in range(1, len(middle) + 1)],
        "missing or reordered return")
    return frames[10 + returns]["serial"], returns


def rows(lines, role):
    events = defaultdict(list)
    order, frames = [], []
    for line in lines:
        require(not line.startswith("BA_CLIENT FAIL"), "client failure")
        if not line.startswith(PREFIX):
            continue
        name, _, body = line[len(PREFIX):].partition(" ")
        meta, _, detail = body.partition({"FRAME": " sample=", "CALL": " Call[",
                                          "SUMMARY": " RoundSummary["}.get(name, "\0"))
        pairs = re.findall(r"(?:^| )(\w+)=([^ ]+)", meta)
        row = dict(pairs)
        require(len(pairs) == len(row), "duplicate marker field")
        if name in ("CALL", "PIXELS"):
            require(frames and all(frames[-1][k] == row[k] for k in ("file", "serial")), "orphan actor row")
            if name == "CALL":
                require(detail.endswith("]"), "incomplete renderer record")
                fields = re.findall(r"(?:^|, )(\w+)=([^,\]]+)", detail)
                require(len(fields) == len(dict(fields)), "duplicate call field")
                frame_call = dict(fields)
                frame_call["raw"] = detail
                frame_call["rays"] = re.findall(r"CLEAR|STONE@|OTHER@", detail.partition("rays=[")[2])
                frames[-1]["calls"].append(frame_call)
            else:
                frames[-1]["pixels"].append(row)
            continue
        require(row["role"] == role, "foreign role")
        if name == "FRAME":
            require(row["file"] == f"{role}-{row['serial']}-{row['tag']}.png"
                    and int(row["serial"]) > (int(frames[-1]["serial"]) if frames else 0)
                    and int(row["elapsedNs"]) > (int(frames[-1]["elapsedNs"]) if frames else 0),
                    "bad filename or frame order")
            row.update(sample=detail, calls=[], pixels=[])
            frames.append(row)
        elif name == "SUMMARY":
            require(detail.endswith("]"), "summary incomplete")
            fields = [entry.split("=", 1) for entry in detail[:-1].split(", ")]
            require(len(fields) == len(dict(fields)), "duplicate summary key")
            row.update(fields)
        if name == "RETURN_VERIFIED":
            require(frames and frames[-1]["serial"] == row["serial"], "late verification")
        if name not in ("FRAME", "STAGE"):
            order.append(name)
        events[name].append(row)
    required = ["START", "SETUP"]
    if role != "SPECTATE":
        required += ["DEATH", "REJOIN", "RETURN_VERIFIED"]
    required += ["RESTORE", "SUMMARY", "OBSERVED", "CLOSED", "SERVER_STOPPED"]
    require(order == required, "incomplete observer lifecycle")
    poses = POSES if role == "SPECTATE" else POSES + ["COMBAT"] + POSES
    require([(row["pose"], row["life"]) for row in events["STAGE"]] ==
            [(pose, "1" if i <= 6 else "2") for i, pose in enumerate(poses)]
            and all(row["viewer"] == events["START"][0]["owner"] for row in events["STAGE"]),
            "staged pose sequence")
    return events, frames


def actors(frame, role, owner, opponent, strict):
    calls, pixels = frame["calls"], frame["pixels"]
    require(len(calls) == len(pixels) <= 3 and len({c["uuid"] for c in calls}) == len(calls)
            and len({c["id"] for c in calls}) == len(calls), "actor inventory")
    for call, pixel in zip(calls, pixels, strict=True):
        require(call["uuid"] == pixel["uuid"] and call["viewer"] == owner
                and call["renderer"] == RENDERER and len(call["rays"]) == 7
                and 0 <= int(pixel["contrast16"]) <= int(pixel["contrast4"]) <= 1280 * 720
                and 0 <= int(pixel["peak"]) <= 255, "misjoined actor evidence")
        require(call["outcome"] in ("DEPTH_ONLY", "SUPPRESSED", "VANILLA"), "unknown draw path")
        if call["uuid"] == opponent[0] and role != "SPECTATE":
            require(call["outcome"] != "VANILLA", "vanilla opponent draw")
        else:
            require(call["outcome"] == "VANILLA", "control name changed")
    if not strict:
        return
    sample = frame["sample"]
    pose = "RETURN" if frame["tag"].startswith("RETURN-") else frame["tag"].split("-")[1]
    life = 1 if frame["tag"].startswith("L1-") else 2
    require(frame["hud"] == "true" and sample.startswith("Sample[match=1, ")
            and f"dimension=minecraft:overworld, life={life}, pose={pose}, " in sample, "sample mismatch")
    subjects = re.findall(r"Actor\[uuid=([\da-f-]+), id=(-?\d+), side=(\w+), feet=", sample)
    require(len(subjects) == 4 and len(calls) == 3 and subjects[0][0] == owner
            and subjects[0][2] == role and subjects[1] == opponent and subjects[3][2] == "NONE"
            and {subjects[1][2], subjects[2][2]} == {"NATO", "EDC"}
            and len({a[0] for a in subjects}) == len({a[1] for a in subjects}) == 4,
            "invalid roster")
    for call in calls:
        require((call["viewer"], call["viewerId"], call["viewing"]) == subjects[0]
                and (call["uuid"], call["id"], call["subject"]) in subjects[1:]
                and call["text"] == (opponent[2] if call["subject"] == "NONE" else call["subject"])
                and 0 < int(call["x0"]) < int(call["x1"]) < 1280
                and 0 < int(call["y0"]) < int(call["y1"]) < 720, "stale actor or bounds")
        for other in calls:
            if other is call:
                continue
            require(int(call["x1"]) < int(other["x0"]) or int(other["x1"]) < int(call["x0"])
                    or int(call["y1"]) < int(other["y0"]) or int(other["y1"]) < int(call["y0"]),
                    "overlapping labels")
        if pose in ("COVER", "HOLD", "RETURN"):
            require(call["rays"] == ["STONE@"] * 7, "incomplete cover")
        if pose in ("BEFORE", "AFTER"):
            require(call["rays"] == ["CLEAR"] * 7 and call["outcome"] != "SUPPRESSED", "unclear reference")
    return subjects


def trace(lines, role, *, rifle_only=False, provider=False):
    require(not (provider and rifle_only), "mixed label profiles")
    events, frames = rows(lines, role)
    verified, count = tags(role, frames) or (None, 0)
    start, setup, restored, summary, observed, closed = (
        events[key][0] for key in ("START", "SETUP", "RESTORE", "SUMMARY", "OBSERVED", "CLOSED"))
    owner = str(UUID(start["owner"]))
    if provider:
        require(start == dict(role=role, owner=owner, gait="false", skins="false", tacz="true",
                              activeragdoll="false", ragdollified="true"), "wrong provider inventory")
    else:
        require("ragdollified" not in start, "provider flag in legacy trace")
    require(start["gait"] == start["skins"] == "false" and start["tacz"] == "true"
            and start["activeragdoll"] == ("false" if rifle_only or provider else "true")
            and setup["match"] == setup["bots"] == "1" and setup["staged"] == "true"
            and setup["wall"] == restored["cells"] == "25" and restored["controlRemoved"] == "true",
            "setup or restoration")
    deaths = int(role != "SPECTATE")
    require(int(observed["accepted"]) == 6 * (1 + deaths) and int(observed["files"]) == len(frames)
            and observed["visualReview"] == "pending" and closed["complete"] == closed["verified"] == "true",
            "incomplete observations")
    require(summary["matchId"] == summary["natoDeployed"] == summary["edcDeployed"] == "1"
            and summary["winner"] == "NONE" and summary["playerDeaths"] == summary["playerCombatDeaths"] == str(deaths)
            and all(summary[key] == "0" for key in ("remainingSoldiers", "remainingArrows", "soldierFallbacks",
                                                    "arrowsFired", "targetingFailures"))
            and (int(summary["rifleShots"]) > 0 if deaths else summary["rifleShots"] == "0"), "round summary")
    enemy = re.search(r"opponent=Actor\[uuid=([\da-f-]+), id=(-?\d+), side=(\w+),", frames[0]["sample"])
    require(enemy and enemy[3] == ("NATO" if role == "EDC" else "EDC"), "wrong opponent")
    opponent = enemy.groups()
    if deaths:
        death, rejoin, back = (events[name][0] for name in ("DEATH", "REJOIN", "RETURN_VERIFIED"))
        require(death["owner"] == rejoin["uuid"] == owner and death["shooter"] == opponent[0]
                and int(death["tick"]) <= int(rejoin["tick"]) and rejoin["sameOwner"] == rejoin["newBody"] == "true"
                and back["serial"] == verified and int(back["frames"]) == count
                and back["visualReview"] == "pending", "wrong replacement")
    roster = None
    for frame in frames:
        strict = frame["tag"].startswith(("L1-", "L2-")) or frame["serial"] == verified
        if frame["tag"] == "DEATH":
            require(frame["sample"] == "null" and frame["hud"] == "false" and not frame["calls"],
                    "unexpected live death screen")
        subjects = actors(frame, role, owner, opponent, strict)
        if not strict and frame["tag"].startswith(("RETURN-", "REACQUIRE-")):
            # The client is already on the replacement object. Its numeric ID may be reused.
            require(all(c.get("viewerId") == rejoin["id"] for c in frame["calls"]), "stale return viewer")
            # A pending replacement may lack a live side. Its visible actors still belong to this match.
            require(roster is not None and all(
                (c["uuid"], c["id"], c["subject"]) in roster and c["viewing"] in ("NONE", role)
                for c in frame["calls"]), "stale return actor")
        if strict:
            if roster is None:
                roster = subjects[1:]
            require(subjects[1:] == roster, "roster changed")
            if not frame["tag"].startswith("L1-"):
                require(subjects[0][1] == rejoin["id"], "wrong replacement viewer")
    return dict(events={k: v for k, v in events.items() if k != "FRAME"}, frames=frames,
                visualReview="pending")


def review(folder, role, env):
    lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
    header = (f"BA_LABEL_JOB role={role} sha={env['GITHUB_SHA']} run={env['GITHUB_RUN_ID']} "
              f"attempt={env['GITHUB_RUN_ATTEMPT']}")
    require(lines and lines[0] == header and sum(line.startswith("BA_LABEL_JOB ") for line in lines) == 1,
            "wrong hosted attempt")
    require(env.get("GITHUB_REF") == "refs/heads/test/client-hud-enemy-labels-cc9fe22-provider1"
            and env.get("GITHUB_EVENT_NAME") == "push"
            and env.get("GITHUB_REPOSITORY") == "anjo7778/Broken-Accord", "wrong provider push")
    report = trace(lines, role, provider=True)
    report["profile"] = "tacz-ragdollified"
    require(sum(line.startswith("BA_CLIENT DEATH ") for line in lines) == int(role != "SPECTATE"),
            "player death count")
    require(lines[-2:] == ["BA_LABEL_LAUNCH oom=0 errors=0",
                           f"BA_LABEL_EXIT role={role} code=0 frames={len(report['frames'])}"], "unclean exit")
    originals = folder / "frames"
    require(not originals.is_symlink() and {p.name for p in originals.iterdir()} ==
            {frame["file"] for frame in report["frames"]}, "unexpected or missing originals")
    for frame in report["frames"]:
        path = originals / frame["file"]
        require(path.is_file() and not path.is_symlink(), "missing original")
        with path.open("rb") as stream:
            require(stream.read(24) == bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"),
                    "wrong frame resolution")
            stream.seek(-12, 2)
            require(stream.read() == bytes.fromhex("0000000049454e44ae426082"), "incomplete PNG")
            stream.seek(0)
            frame["sha256"] = hashlib.file_digest(stream, "sha256").hexdigest()
    return report


if __name__ == "__main__":
    hosted()
    role = sys.argv[1]
    require(role in ("NATO", "EDC", "SPECTATE"), "invalid viewer")
    folder = Path("evidence") / ("enemy-labels-" + role)
    report = review(folder, role, os.environ)
    report.update({k: os.environ[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")})
    (folder / "review.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("BA_LABELS_INDEX", role, len(report["frames"]), "visualReview=pending")
