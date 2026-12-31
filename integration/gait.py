"""Index original hosted client frames. Motion quality still needs human review."""

import hashlib
import json
import os
from pathlib import Path
import re
import sys
from uuid import UUID

PHASES = ("WALK", "SPRINT", "CROUCH", "FIRE", "DEATH", "VANILLA")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def review(folder):
    records = {}
    sequence = []
    for line in (folder / "steps.log").read_text(encoding="utf-8").splitlines():
        if line.startswith("BA_CLIENT GAIT "):
            _, _, event, *tokens = line.split()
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
    require(start["side"] == "EDC" and stop["kills"] == "1" and stop["cleaned"] == passed["cleaned"] == "true",
            "missing casualty or cleanup")
    actor, ally, control = UUID(start["uuid"]), UUID(start["ally"]), UUID(stop["control"])
    require(len({actor, ally, control}) == 3, "reused actor")
    for event, phases in (("RESULT", PHASES), ("TRACE", PHASES), ("TRAVEL", PHASES[:3])):
        require([row["phase"] for row in records[event]] == list(phases), "missing or reordered " + event)
    require(all(float(row["blocks"]) > 3 and row["shots"] == row["arrows"] == "0"
                for row in records["TRAVEL"]), "unverified travel")

    frames = {phase: [] for phase in PHASES}
    names = set()
    previous = 0
    for index, row in enumerate(records["FRAME"], 1000):
        match = re.fullmatch(r"gait-(\d+)-([A-Z]+)-(\d+)", row["file"])
        require(match and int(match[1]) == index and match[2] in PHASES, "invalid sequence")
        phase, age = match[2], int(match[3])
        require(PHASES.index(phase) >= previous, "phase went backwards")
        previous = PHASES.index(phase)
        require(UUID(row["uuid"]) == (control if phase == "VANILLA" else actor), "wrong actor in " + phase)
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
        if phase in PHASES[:3]:
            require(present >= 6 and int(trace["movingApplied"]) >= 3 and int(trace["post"]) >= 6,
                    "missing moving actor " + phase)
        if phase == "VANILLA":
            require(present > 0 and result["applied"] == "0" and int(result["vanilla"]) > 0,
                    "missing unrelated control")
        print(f"BA_GAIT_INDEX phase={phase} frames={len(group)} present={present} spanMs={result['spanMs']}")
    return frames


if __name__ == "__main__":
    require(os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and os.environ.get("RUNNER_OS") == "Linux",
            "hosted Linux only")
    folder = Path(sys.argv[1])
    report = {k: os.environ[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    report.update(variant=folder.name, frames=review(folder), visualReview="pending")
    (folder / "frames.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
