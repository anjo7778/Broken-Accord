"""Index the real first-person provider comparison. Visual expiry is never inferred."""
import hashlib
import json
import math
import os
from pathlib import Path
import sys
from uuid import UUID

from verify import hosted, require


def read(lines, viewer):
    return _read_profile(lines, viewer, trauma=False)


def read_trauma(lines, viewer):
    return _read_profile(lines, viewer, trauma=True)


def _read_profile(lines, viewer, *, trauma):
    require(viewer in ("NATO", "EDC"), "invalid viewer")
    kits = {"NATO": "tacz:m4a1", "EDC": "tacz:ak47"}
    victim = "EDC" if viewer == "NATO" else "NATO"
    frames, events = [], {}
    for line in lines:
        if not line.startswith("BA_CLIENT FIELD "):
            continue
        _, _, name, *parts = line.split()
        row = dict(p.split("=", 1) for p in parts)
        require(len(row) == len(parts), "duplicate field")
        if name == "FRAME":
            frames.append(row)
        else:
            require(name not in events, "duplicate field event")
            events[name] = row
    require(list(events) == "START LANE OUTGOING DEATH CREDIT RETURN STOP PASS".split(), "field order")
    start, lane, shot, death, credit, fresh, stop, passed = events.values()
    match = start["match"]
    require(int(match) > 0 and all(r["match"] == match for r in (death, credit, fresh, stop))
            and start["viewer"] == passed["viewer"] == viewer and start["victim"] == fresh["side"] == victim
            and start["tickets"] == "30" and start["tacz"] == start["ragdollified"] == "true"
            and start["gore"] == start["performance"] == "false"
            and start["trauma"] == str(trauma).lower(), "wrong profile")
    require(len({UUID(x) for x in (start["owner"], lane["victim"], lane["ally"], fresh["uuid"])}) == 4
            and len({int(x) for x in (lane["id"], lane["allyId"], fresh["id"])}) == 3
            and lane["item"] == fresh["item"] == kits[victim] and lane["allyItem"] == start["kit"] == kits[viewer]
            and lane["distance"] == "15" and fresh["originalGone"] == "true", "actor or equipment mismatch")
    died, paid, returned = (int(r["tick"]) for r in (death, credit, fresh))
    delay = 140 if victim == "EDC" else 80
    require(int(lane["tick"]) <= int(shot["tick"]) <= died <= paid <= died + 5
            and shot["victim"] == lane["victim"] == death["victim"]
            and shot["target"] == lane["ally"] == death["attacker"] and death["direct"] == "EntityKineticBullet"
            and death["ownerMatch"] == death["owned"] == "true" and death["canceled"] == "false"
            and death["events"] == credit["kills"] == credit["deaths"] == "1"
            and credit["otherKills"] == "0" and int(credit["hits"]) > 0, "uncredited field casualty")
    require(credit["tickets"] == ("30" if viewer == "NATO" else "29")
            and credit["due"] == fresh["due"] == fresh["battle"] and int(fresh["battle"]) == int(credit["battle"]) + delay
            and returned == paid + delay and stop["replacements"] == "1"
            and stop["soldiers"] == stop["arrows"] == stop["playerDeaths"] == "0"
            and stop["shots"] == credit["shots"] and int(stop["shots"]) >= 2
            and int(stop["tick"]) - died == int(stop["dead"]) >= 640 and stop["reset"] == passed["cleaned"] == "true",
            "replacement or teardown mismatch")
    require(0 < len(frames) == int(passed["frames"]) <= 2100 and int(passed["armed"]) >= 12, "frame count")
    last = None
    live = absent = replacements = 0
    for index, row in enumerate(frames, 1):
        tick, age = int(row["tick"]), int(row["dead"])
        require(row["file"] == f"field-{index:04}.png" and row["viewer"] == viewer and row["kit"] == kits[viewer]
                and row["camera"] == "first" and row["hud"] == "true" and row["match"] == match
                and row["uuid"] == lane["victim"] and row["id"] == lane["id"]
                and all(math.isfinite(float(row[k])) for k in ("x", "y", "z", "yaw", "pitch", "sx", "sy", "sz")),
                "camera or victim mismatch")
        if last:
            require(int(row["render"]) == int(last["render"]) + 1 and int(row["ns"]) > int(last["ns"])
                    and tick >= int(last["tick"]) and int(row["shots"]) >= int(last["shots"]), "frame gap")
        require(age == (-1 if tick < died else tick - died) and tick <= int(stop["tick"])
                and all(row[key] in ("true", "false") for key in ("present", "live", "freshLive"))
                and (row["live"] == "false" or row["present"] == "true"), "invalid death sample")
        require((row["fresh"], row["freshId"]) == ((fresh["uuid"], fresh["id"]) if tick >= returned else ("none", "-1")),
                "unexpected replacement")
        if row["freshLive"] == "true":
            require(tick >= returned and row["freshItem"] == kits[victim] and row["present"] == "false",
                    "invalid new soldier")
            replacements += 1
        live += int(age < 0 and int(row["shots"]) > 0 and row["live"] == "true")
        absent += int(age >= 0 and row["present"] == "false")
        last = row
    require(min(live, absent, replacements) >= 2 and int(last["dead"]) >= 640 and last["freshLive"] == "true"
            and [live, absent, replacements] == [int(passed[k]) for k in ("live", "absent", "replacement")],
            "insufficient observations")
    return events, frames


def index_originals(folder, frames):
    require({p.name for p in folder.glob("*.png")} == {f["file"] for f in frames}, "original inventory")
    for frame in frames:
        path = folder / frame["file"]
        require(path.is_file() and not path.is_symlink(), "missing original")
        with path.open("rb") as stream:
            require(stream.read(24) == bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"),
                    "wrong resolution")
            stream.seek(0)
            frame["sha256"] = hashlib.file_digest(stream, "sha256").hexdigest()


if __name__ == "__main__":
    hosted()
    viewer = sys.argv[1]
    require(viewer in ("NATO", "EDC"), "invalid viewer")
    folder = Path("evidence/field-" + viewer)
    events, frames = read((folder / "steps.log").read_text().splitlines(), viewer)
    index_originals(folder, frames)
    report = {key: os.environ[key] for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    report.update(events=events, frames=frames, visualReview="pending", expiry="unverified")
    (folder / "review.json").write_text(json.dumps(report, indent=2) + "\n")
    print("BA_FIELD_INDEX", viewer, len(frames), "visualReview=pending")
