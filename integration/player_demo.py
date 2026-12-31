"""Tie packaged Quick demo frames to the loaded jars and real AI deaths. Visual review stays open."""

import hashlib
import json
import os
from pathlib import Path
import re
import sys
from uuid import UUID

from soak.validate import IDENTITY, expected_jars, hosted, require


def index_series(lines):
    deaths, series = {}, {}
    for line in lines:
        if not line.startswith(("BA_PLAYER_DEATH ", "BA_PLAYER_FRAME ")):
            continue
        event, *fields = line.split()
        row = dict(token.split("=", 1) for token in fields)
        require(len(row) == len(fields), "duplicate field")
        key = int(row["id"]), UUID(row["uuid"])
        if event == "BA_PLAYER_DEATH":
            require(key not in deaths and int(row["shooter"]) != key[0]
                    and {row["side"], row["from"]} == {"NATO", "EDC"}
                    and row["source"] in ("tacz:bullet", "tacz:bullet_ignore_armor"), "invalid rifle death")
            deaths[key] = row
            continue

        match = re.fullmatch(r"body([123])-(\d\d)-(\d{1,4})-(\d{1,3})\.png", row["file"])
        require(match and key in deaths and row["deathTick"] == deaths[key]["tick"], "unmatched casualty")
        group, order = int(match[1]), int(match[2])
        item = series.setdefault(group, {"death": deaths[key], "frames": []})
        frames = item["frames"]
        require(item["death"] == deaths[key] and len(frames) == order <= 10, "mixed or reordered series")
        ms = int(row["ms"])
        require(row["present"] in ("true", "false"), "missing actor state")
        if not frames:
            require(-450 <= ms <= 0 and row["present"] == "true", "missing live reference")
        else:
            last = frames[-1]
            require(ms >= 0 and ms > int(last["ms"]) and int(row["tick"]) >= int(last["tick"]),
                    "invalid frame clock")
            require(last["present"] == "true" or row["present"] == "false", "removed actor reappeared")
        frames.append(row)

    selected = len(series)
    require(selected and sorted(series) == list(range(1, selected + 1))
            and len({s["death"]["uuid"] for s in series.values()}) == selected, "missing or repeated actor")
    complete = 0
    for item in series.values():
        frames = item["frames"]
        item["complete"] = len(frames) == 11 and frames[-1]["present"] == "false"
        if item["complete"]:
            require(int(frames[-1]["ms"]) >= 3100, "short post-death window")
            complete += 1
    require(complete and lines.count(f"BA_PLAYER_SERIES selected={selected} complete={complete}") == 1,
            "no verified removal or mismatched totals")
    return series


def review(folder, records, env):
    jars = expected_jars(records, env, "mods")
    files = ", ".join(f"{k}={v}" for k, v in sorted(jars.items()))
    lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
    loaded = [line for line in lines if line.startswith("BA_SOAK_LOADED ")]
    require(loaded == ["BA_SOAK_LOADED variant=mods scale=full files={" + files + "}"], "loaded jar mismatch")
    effects = [line for line in lines if line.startswith("BA_PLAYER_EFFECTS ")]
    require([line.split()[1] for line in effects] == ["stage=before", "stage=live", "stage=end"],
            "missing effects observations")
    series = index_series(lines)
    names = {"setup.png", "deploy.png", "hud.png"}
    names.update(row["file"] for item in series.values() for row in item["frames"])
    root = folder / "frames"
    require(names == {p.name for p in root.iterdir()}, "unexpected or missing originals")
    hashes = {}
    for name in sorted(names):
        path = root / name
        require(path.is_file() and not path.is_symlink(), "invalid original")
        with path.open("rb") as image:
            hashes[name] = hashlib.file_digest(image, "sha256").hexdigest()
    return {**{k: env[k] for k in IDENTITY}, "loaded": jars, "effects": effects, "series": series,
            "sha256": hashes, "visualReview": "pending", "effectsReview": "pending"}


if __name__ == "__main__":
    hosted(os.environ)
    folder, records = map(Path, sys.argv[1:])
    report = review(folder, records, os.environ)
    (folder / "review.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for group, item in report["series"].items():
        print(f"BA_PLAYER_INDEX body={group} uuid={item['death']['uuid']} frames={len(item['frames'])}"
              f" complete={item['complete']} visualReview=pending effectsReview=pending")
