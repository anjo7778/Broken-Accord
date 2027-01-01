"""Stage or recheck a fresh packaged Quick Demo. Only digests leave the hosted runner."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys

from integration.player_demo import index_series
from soak.validate import IDENTITY, MAIN, expected_jars, hosted, require

PROVIDER = "ragdollified.jar"
SHA512 = ("0b9ac416822eb4e6386f07220d94f69357168555813249b487dea995668bbb0d"
          "3af940c21d168bd6e65f6b2e433f5c9bbf2817d0d08819cc5e27c854b6066608")
SIZE = 9469360


def digest(path, algorithm="sha256"):
    require(path.is_file() and not path.is_symlink(), "Expected an ordinary file")
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def inventory(folder, *, inputs=False):
    require(folder.is_dir() and not folder.is_symlink(), "Missing real provider directory")
    required = {PROVIDER, "tacz.jar"}
    required.update(("version.json", "provider.toml") if inputs else (MAIN,))
    entries = list(folder.iterdir())
    require({p.name for p in entries} == required and all(
        p.is_file() and not p.is_symlink() for p in entries), "Unrecognized packaged input")


def inspect(stage, expected):
    inventory(stage)
    files = {name: digest(stage / name) for name in sorted((*expected, PROVIDER))}
    require(all(files[key] == value for key, value in expected.items()), "Unexpected Main or TaCZ bytes")
    path = stage / PROVIDER
    require(path.stat().st_size == SIZE and digest(path, "sha512") == SHA512, "Wrong Ragdollified pin")
    return files


def match_loaded(lines, files):
    observed = [row for row in lines if row.startswith("BA_SOAK_LOADED ")]
    ordered = ", ".join(f"{name}={value}" for name, value in sorted(files.items()))
    require(observed == ["BA_SOAK_LOADED variant=ragdollified scale=full files={" + ordered + "}"],
            "Packaged observer did not load the inspected jars exactly once")
    require(not any(row.startswith(("BA_PLAYER_COMMAND ", "BA_PLAYER_EFFECTS ")) for row in lines),
            "Unexpected command or control effects in provider trial")


def provider_stages(lines):
    expected = ("BA_SOAK_LOADED BA_PLAYER_PROVIDER BA_PLAYER_START BA_PLAYER_PROVIDER BA_PLAYER_CAMERA "
                "BA_PLAYER_RESULT BA_PLAYER_PROVIDER BA_PLAYER_SERIES BA_PLAYER_SHUTDOWN BA_PLAYER_COMPLETE").split()
    sequence = [row.partition(" ")[0] for row in lines if row.partition(" ")[0] in expected]
    require(sequence == expected, "Incomplete or unordered provider observations")
    observed = [row for row in lines if row.startswith("BA_PLAYER_PROVIDER ")]
    suffix = "ragdollified=true tacz=true gore=false trauma=false performance=false"
    require(observed == [f"BA_PLAYER_PROVIDER stage={stage} {suffix}" for stage in ("before", "live", "end")],
            "Changed provider identity")
    return observed


def battle_result(lines, start):
    """Reconcile the packaged observer's final server summary with this launch."""
    for marker in ("BA_PLAYER_CAMERA firstPerson=true hud=true gun=tacz:m4a1",
                   "BA_PLAYER_SHUTDOWN saved=true stopped=true hud=true captured=true",
                   "BA_PLAYER_COMPLETE saved=true stopped=true visualReview=pending"):
        require(lines.count(marker) == 1, "Incomplete player view or shutdown")
    require(not any(row.startswith("BA_PLAYER_FAILED ") for row in lines), "Player observer failed")
    # provider_stages already enforces a single result between camera and teardown.
    result = next(row for row in lines if row.startswith("BA_PLAYER_RESULT "))
    match = re.fullmatch(
        r"BA_PLAYER_RESULT tick=(?P<tick>[1-9]\d*) orders=(?P<orders>[1-9]\d*) "
        r"casualties=(?P<casualties>[1-9]\d*) bulletDeaths=(?P<bullets>[1-9]\d*) "
        r"summary=RoundSummary\[matchId=(?P<match>[1-9]\d*), winner=(?P<winner>NONE|NATO|EDC), "
        r"natoDeployed=8, edcDeployed=8, playerDeaths=(?P<deaths>\d+), playerCombatDeaths=(?P<combat>\d+), "
        r"remainingSoldiers=0, remainingArrows=0, soldierFallbacks=0, arrowsFired=0, "
        r"rifleShots=(?P<shots>[1-9]\d*), targetingFailures=0, natoPlayerSeconds=(?P<seconds>[1-9]\d*), "
        r"edcPlayerSeconds=0, spectatorSeconds=0, watcherSeconds=0\]", result)
    require(match and start.startswith(f"BA_PLAYER_START match={match['match']} ")
            and int(match["combat"]) <= int(match["deaths"]), "Inconsistent packaged battle summary")
    deaths = [(i, re.match(r"BA_PLAYER_DEATH tick=(\d+) ", line))
              for i, line in enumerate(lines) if line.startswith("BA_PLAYER_DEATH ")]
    end = lines.index(result)
    require(len(deaths) == int(match["bullets"])
            and all(i < end and event and int(event[1]) <= int(match["tick"]) for i, event in deaths),
            "Inconsistent packaged bullet deaths")
    return result


def selected_tracks(lines, series):
    """Keep interrupted selections visible, but only removed tracks qualify as complete."""
    after_ms = (0, 90, 190, 310, 500, 760, 1100, 1550, 2150, 3100)
    tracks = {}
    first_frame = next(i for i, line in enumerate(lines) if line.startswith("BA_PLAYER_FRAME "))
    end = next(i for i, line in enumerate(lines) if line.startswith("BA_PLAYER_SERIES "))
    require(first_frame < end and not any(line.startswith("BA_PLAYER_FRAME ") for line in lines[end:])
            and not any(line.startswith("BA_PLAYER_TRACK ") for line in lines[first_frame:]),
            "Out-of-order packaged track or frame")
    for line in lines:
        if not line.startswith("BA_PLAYER_TRACK "):
            continue
        fields = line.split()[1:]
        track = dict(field.split("=", 1) for field in fields)
        require(set(track) == {"id", "uuid", "event", "frames", "x", "depth", "clearance", "quality", "complete"},
                "Incomplete packaged track")
        key = track["id"], track["uuid"]
        require(len(fields) == len(track) and key not in tracks, "Duplicate packaged track")
        tracks[key] = track
    for group, item in series.items():
        death, frames = item["death"], item["frames"]
        track = tracks.get((death["id"], death["uuid"]))
        require(track and int(track["frames"]) == len(frames)
                and track["complete"] == str(item["complete"]).lower()
                and (track["event"] == "removed") == item["complete"], "Unmatched packaged track")
        x, y = frames[0]["file"].removesuffix(".png").split("-")[-2:]
        require(track["x"] == x and 35 <= int(x) <= 1245 and 35 <= int(y) <= 685
                and 1 <= int(track["depth"]) <= 30, "Invalid track projection")
        for order, row in enumerate(frames):
            require(row["file"] == f"body{group}-{order:02d}-{x}-{y}.png" and row["depth"] == track["depth"],
                    "Changed track projection")
            require(int(row["ms"]) < 0 if order == 0 else int(row["ms"]) >= after_ms[order - 1],
                    "Premature packaged sample")
        item["track"] = track


def home_for(env):
    hosted(env)
    require(env.get("GITHUB_REPOSITORY") == "anjo7778/Broken-Accord"
            and env.get("GITHUB_REF") == "refs/heads/integration/next"
            and env.get("GITHUB_EVENT_NAME") == "push" and env.get("BA_SCALE") == "full"
            and env.get("BA_PLAYER_DEMO") == "1" and env.get("BA_RAGDOLLIFIED") == "true"
            and env.get("BA_SOAK_VARIANT") == "ragdollified" and env.get("BA_SOAK_PREFLIGHT", "0") == "0",
            "Expected full packaged provider candidate")
    root = Path(env["RUNNER_TEMP"]).resolve(strict=True)
    home = Path(env["BA_SOAK_HOME"])
    require(home.parent == root and re.fullmatch(r"ba-soak-[A-Za-z0-9]{8}", home.name)
            and home.resolve(strict=True) == home and home.is_dir(), "Unexpected packaged home")
    return home


def review(folder, lines, files, env):
    match_loaded(lines, files)
    starts = [row for row in lines if row.startswith("BA_PLAYER_START ")]
    require(len(starts) == 1 and re.fullmatch(
        r"BA_PLAYER_START match=[1-9][0-9]* quickDemo=true survival=true role=NATO gun=tacz:m4a1 "
        r"natoM4=8 edcAK=8 ai=true tickets=30 seconds=120 sectors=2 provider=ragdollified", starts[0]),
        "Expected private 8v8 provider demo")
    stages = provider_stages(lines)
    result = battle_result(lines, starts[0])
    series = index_series(lines)
    selected_tracks(lines, series)
    names = {"setup.png", "deploy.png", "hud.png"}
    names.update(frame["file"] for group in series.values() for frame in group["frames"])
    originals = folder / "frames"
    require(not originals.is_symlink() and {p.name for p in originals.iterdir()} == names,
            "Incomplete provider originals")
    hashes = {}
    for name in sorted(names):
        path = originals / name
        require(path.is_file() and not path.is_symlink(), "Invalid provider frame")
        with path.open("rb") as stream:
            require(stream.read(24) == bytes.fromhex("89504e470d0a1a0a0000000d4948445200000500000002d0"),
                    "Expected 1280x720 frame")
            stream.seek(-12, 2)
            require(stream.read() == bytes.fromhex("0000000049454e44ae426082"), "Truncated provider frame")
        hashes[name] = digest(path)
    return {**{key: env[key] for key in IDENTITY}, "loaded": files, "start": starts[0], "series": series,
            "providerStages": stages, "result": result, "sha256": hashes,
            "visualReview": "pending", "effectsReview": "pending"}


def main(args):
    home = home_for(os.environ)
    expected = expected_jars(Path("records"), os.environ, "rifle")
    stage = home / "stage"
    if len(args) == 2 and args[0] == "stage":
        provider = Path(args[1])
        require(provider.parent == home.parent and re.fullmatch(r"ba-ragdollified\.[A-Za-z0-9]{8}", provider.name)
                and not (home / "saves").exists() and not (home / "mods").exists(), "Not fresh provider inputs")
        inventory(provider, inputs=True)
        stage.mkdir()
        for name in (*expected, PROVIDER):
            source = (home.parent / "packaged-jars" if name == MAIN else provider) / name
            require(source.resolve(strict=True) == source and source.is_file(), "Unexpected input origin")
            with source.open("rb") as src, (stage / name).open("xb") as dst:
                shutil.copyfileobj(src, dst)
        files = inspect(stage, expected)
        print("BA_PROVIDER_STAGED", files)
    elif args == ["loaded"]:
        files = inspect(stage, expected)
        folder = Path("evidence/provider-package")
        lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
        report = review(folder, lines, files, os.environ)
        (folder / "review.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print("BA_PROVIDER_LOADED", os.environ["GITHUB_SHA"], files, "visualReview=pending")
    else:
        raise SystemExit("Expected stage <pinned directory> or loaded")


if __name__ == "__main__":
    main(sys.argv[1:])
