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


NATIVE_FIELDS = ("order result binding key glfw start settled moved end renders held mapped presses releases "
                 "lowTicks standingTicks walkLowTicks serverTravel clientTravel released").split()


def native_trial(fields, captures, index, profile):
    require(list(fields) == NATIVE_FIELDS and index < 2, "invalid native C record")
    order, anchor = (("first", "STOP"), ("second", "RECOVERED"))[index]
    require(fields["order"] == order and len(captures) == PHASES.index(anchor) + 1,
            "misplaced native C trial")
    require(fields["binding"] == "key.tacz.crawl.desc" and fields["key"] == "key.keyboard.c"
            and fields["glfw"] == fields["released"] == "true"
            and fields["presses"] == fields["releases"] == "1", "unverified C delivery")
    require(all(re.fullmatch(r"[0-9]+", fields[k]) for k in NATIVE_FIELDS[5:17]), "invalid C counts")
    start, settled, moved, end, renders, held, mapped, _, _, low, standing, walking = (
        int(fields[k]) for k in NATIVE_FIELDS[5:17])
    require(start < settled < moved < end and renders >= 3 and held >= 30 and 0 <= mapped <= held
            and low + standing <= end - start and 0 <= walking <= low, "invalid C sampling window")
    for k in ("serverTravel", "clientTravel"):
        travel = float(fields[k])
        require(math.isfinite(travel) and travel > 0.12, "insufficient C travel")
    if index == 0:
        require(fields["start"] == captures[-1].get("tick"), "C before STOP")
    else:
        for key, phase in zip(("start", "settled", "moved", "end"),
                              ("UP_AGAIN", "TACZ", "TACZ_WALK", "RECOVERED")):
            require(fields[key] == captures[PHASES.index(phase)].get("tick"), "C tick mismatch")
        walk = captures[PHASES.index("TACZ_WALK")]
        require(all(fields[k] == walk.get(k) for k in ("serverTravel", "clientTravel")),
                "C travel differs from captured walk")
    if fields["result"] == "observed":
        require(low >= 14 and walking == moved - settled, "partial low C walk")
    else:
        require(profile == "movement" and fields["result"] == "unsupported"
                and low == walking == 0 and standing == end - start, "ambiguous C response")


def review(folder, profile):
    require(profile in ("base", "movement") and folder.name == "player-movement-" + profile,
            "unexpected movement profile")
    names = []
    seen = set()
    observed = ended = False
    actions = None
    defaults = bound = unsupported = False
    trials = []
    captures = []
    for line in (folder / "steps.log").read_text(encoding="utf-8").splitlines():
        require(not line.startswith(("BA_CLIENT FAIL ", "BA_CLIENT DEATH ")), "failed or dead player")
        if not line.startswith("BA_CLIENT MOVEMENT "):
            continue
        _, _, kind, *tokens = line.split()
        require(kind != "INCONCLUSIVE", "inconclusive native C")
        if kind not in ("FRAME", "ACTIONS", "C_BINDINGS", "C_EFFECTIVE", "NATIVE_C", "UNSUPPORTED", "OBSERVED", "END"):
            continue
        pairs = [token.split("=", 1) for token in tokens if "=" in token]
        fields = dict(pairs)
        require(len(fields) == len(pairs), "duplicate movement field")
        if kind == "C_BINDINGS":
            require(not defaults and not captures and tokens == ["keys=[key.saveToolbarActivator,", "key.tacz.crawl.desc]"],
                    "unexpected default C bindings")
            defaults = True
        elif kind == "C_EFFECTIVE":
            require(defaults and not bound and not captures and tokens == ["keys=[key.tacz.crawl.desc]"],
                    "missing, ambiguous or late effective C mapping")
            bound = True
        elif kind == "NATIVE_C":
            require(bound and len(fields) == len(tokens), "unbound or malformed native C")
            native_trial(fields, captures, len(trials), profile)
            trials.append(fields)
        elif kind == "FRAME":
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
            require(len(trials) == 2 and trials[0]["result"] == trials[1]["result"]
                    and int(trials[0]["end"]) < int(captures[PHASES.index("DUCK")].get("tick", "-1")),
                    "missing, mixed or overlapping C trials")
            require(fields.get("cLow") == fields.get("cTravel") == str(trials[0]["result"] == "observed").lower(),
                    "inconsistent native C actions")
            actions = fields
        elif kind == "UNSUPPORTED":
            if profile == "base" and not captures and fields.get("reason") == "absent" and fields.get("binding") in {
                    "key.tacz_lean_crawl." + key for key in ("lean_left", "lean_right", "prone")}:
                continue
            require(actions is not None and not observed and not unsupported and actions["cLow"] == "false"
                    and tokens == ["binding=key.tacz.crawl.desc", "low=false", "travel=false", "trials=2"],
                    "unexpected unsupported C diagnostic")
            unsupported = True
        elif kind == "OBSERVED":
            require(not observed and actions is not None and fields.get("profile") == profile
                    and fields.get("frames") == str(len(names)), "missing or inconsistent observation")
            require(unsupported == (trials[0]["result"] == "unsupported"),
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
    return frames, actions, trials[0]["result"]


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
    if native == "unsupported":
        print("::warning::C stayed upright in both trials on this profile. Retain frames for owner review.")
