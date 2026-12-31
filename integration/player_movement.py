"""Bind movement screenshots to one hosted client session. Visual review remains manual."""

import hashlib
import json
import math
import os
from pathlib import Path
import re
import sys

# Held actions get distinct frames. Optional two-tick toggle presses are inputs only.
PHASES = ("STAND BODY WALK SPRINT RUN STOP DUCK DUCK_VIEW RISE UPRIGHT ADS LEAN_L LEFT_BODY L_RELEASE L_CENTER "
          "LEAN_R RIGHT_BODY R_RELEASE R_CENTER SHOT RECOVER REST DOWN DOWN_BODY LOW_WALK UP UP_AGAIN "
          "TACZ TACZ_WALK C_RELEASE RECOVERED FINAL").split()
THIRD_PERSON = set("BODY WALK SPRINT DUCK LEFT_BODY RIGHT_BODY DOWN_BODY LOW_WALK TACZ_WALK RECOVERED".split())


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def review(folder, profile):
    require(profile in ("base", "movement") and folder.name == "player-movement-" + profile,
            "unexpected movement profile")
    names = []
    seen = set()
    observed = ended = False
    actions = None
    inconclusive = False
    captures = []
    for line in (folder / "steps.log").read_text(encoding="utf-8").splitlines():
        require(not line.startswith(("BA_CLIENT FAIL ", "BA_CLIENT DEATH ")), "failed or dead player")
        if not line.startswith("BA_CLIENT MOVEMENT "):
            continue
        _, _, kind, *tokens = line.split()
        if kind not in ("FRAME", "ACTIONS", "INCONCLUSIVE", "OBSERVED", "END"):
            continue
        pairs = [token.split("=", 1) for token in tokens if "=" in token]
        fields = dict(pairs)
        require(len(fields) == len(pairs), "duplicate movement field")
        if kind == "FRAME":
            name = fields.get("file", "")
            require(actions is None and re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*\.png", name)
                    and name not in seen, "late, duplicate or invalid frame")
            require(fields.get("profile", profile) == profile, "wrong frame profile")
            names.append(name)
            seen.add(name)
            captures.append(fields)
        elif kind == "ACTIONS":
            require(actions is None and len(captures) == len(PHASES)
                    and fields.get("visual") == "REVIEW_REQUIRED", "missing frames or repeated actions")
            left, right = (float(fields.get(k, "nan")) for k in ("leftDelta", "rightDelta"))
            require(math.isfinite(left) and math.isfinite(right), "missing roll measurement")
            opposing = abs(left) > 1 and abs(right) > 1 and left * right < 0
            expected = profile == "movement"
            require(opposing == expected and all(fields.get(k) == str(expected).lower()
                    for k in ("opposingRoll", "ctrlLow", "ctrlTravel")), "profile action mismatch")
            require(all(fields.get(k) in ("true", "false") for k in ("cLow", "cTravel")),
                    "missing native crawl observations")
            actions = fields
        elif kind == "INCONCLUSIVE":
            require(actions is not None and not observed and not inconclusive
                    and fields.get("binding") == "key.tacz.crawl.desc"
                    and (fields.get("low"), fields.get("travel")) == (actions["cLow"], actions["cTravel"]),
                    "inconsistent native crawl diagnostic")
            inconclusive = True
        elif kind == "OBSERVED":
            require(not observed and actions is not None and fields.get("profile") == profile
                    and fields.get("frames") == str(len(names)), "missing or inconsistent observation")
            require(inconclusive == ("false" in (actions["cLow"], actions["cTravel"])),
                    "missing or spurious native crawl diagnostic")
            require(all(fields.get(k) == "true" for k in ("walk", "sprint", "crouch", "aim", "released", "restored"))
                    and (fields.get("bullets"), fields.get("rounds"), fields.get("reserve")) == ("1", "29", "30"),
                    "missing movement, shot or recovery proof")
            observed = True
        else:
            require(observed and not ended and fields.get("profile") == profile
                    and fields.get("cleaned") == "true", "invalid movement cleanup")
            ended = True
    require(ended, "missing movement end")
    require([c.get("phase") for c in captures] == PHASES, "incomplete or reordered movement phases")
    originals = folder / "frames"
    require(originals.is_dir() and not originals.is_symlink(), "missing original frame directory")
    require({p.name for p in originals.iterdir()} == seen, "frame list differs from originals")
    frames = []
    tick = render = 0
    for name, capture in zip(names, captures):
        phase = capture["phase"]
        require(name == f"move-{len(frames) + 1:02d}-{phase.lower()}.png", "wrong phase filename")
        camera = "THIRD_PERSON_BACK" if phase in THIRD_PERSON else "FIRST_PERSON"
        require(capture.get("view") == camera, "unexpected camera for " + phase)
        new_tick, new_render = int(capture.get("tick", "-1")), int(capture.get("render", "-1"))
        require(new_tick > tick and new_render > render, "stale movement frame")
        tick, render = new_tick, new_render
        spent = int(len(frames) >= PHASES.index("SHOT"))
        require(capture.get("bullets") == str(spent) and capture.get("rounds") == str(30 - spent),
                "shot or magazine mismatch in " + phase)
        path = originals / name
        require(path.is_file() and not path.is_symlink(), "unexpected frame source")
        with path.open("rb") as stream:
            require(stream.read(24) == bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"),
                    "expected 1280x720 PNG")
            stream.seek(0)
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        frames.append({"file": name, "sha256": digest, "phase": phase, "view": camera,
                       "tick": tick, "render": render})
    return frames, actions, "inconclusive" if inconclusive else "observed"


if __name__ == "__main__":
    require((os.environ.get("GITHUB_ACTIONS"), os.environ.get("RUNNER_ENVIRONMENT"),
             os.environ.get("RUNNER_OS")) == ("true", "github-hosted", "Linux"), "hosted Linux only")
    profile = os.environ["BA_PLAYER_MOVEMENT"]
    folder = Path(sys.argv[1])
    frames, actions, native = review(folder, profile)
    record = {key: os.environ[key] for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB")}
    record.update(profile=profile, frames=frames, actions=actions, nativeCrawl=native, visualReview="pending")
    (folder / "frames.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    print(f"BA_MOVEMENT_INDEX profile={profile} frames={len(frames)} nativeCrawl={native} visualReview=pending")
    if native == "inconclusive":
        print("::warning::Native C crawl remains open. Retain the original frames for owner review.")
