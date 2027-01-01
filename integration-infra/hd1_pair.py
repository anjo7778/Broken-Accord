"""Reconcile Main's hosted TaCZ-only 1v1 captures. Run from the checkout root with PYTHONPATH=."""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import struct
from uuid import UUID
import zlib

from integration.hd1_distance import SIDES, choose, hold_geometry, point
from integration.verify import PINS, hosted, require
from performance.ci.hd_timing import HOLDS, compare_holds, integer

ROOT = Path("evidence")
SEED = 2026123101
OPTIONS = b"""version:3955
onboardAccessibility:false
pauseOnLostFocus:false
renderDistance:5
simulationDistance:5
guiScale:2
maxFps:30
enableVsync:false
tutorialStep:none
fov:0.0
"""
IDENTITY = ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB")


def unique(items):
    result = {}
    for key, value in items:
        require(key not in result, f"duplicate JSON key {key}")
        result[key] = value
    return result


def load(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique)


def finite(value):
    return type(value) in (int, float) and math.isfinite(value)


def close(left, right):
    return finite(left) and finite(right) and abs(left - right) < 1e-6


def same(a, b):
    return math.dist(point(a), point(b)) ** 2 < 1e-9


def png(data, name):
    # Check the native frame envelope. Interpretation remains a visual task.
    require(data.startswith(b"\x89PNG\r\n\x1a\n"), name)
    at, payload = 8, 0
    while at + 12 <= len(data):
        size, kind = struct.unpack_from(">I4s", data, at)
        end = at + 8 + size
        require(end + 4 <= len(data) and zlib.crc32(data[at+4:end]) ==
                struct.unpack_from(">I", data, end)[0], f"damaged PNG {name}")
        if at == 8:
            require(kind == b"IHDR" and size == 13 and
                    struct.unpack_from(">II", data, at+8) == (1280, 720), f"wrong resolution {name}")
        if kind == b"IDAT":
            payload += size
        if kind == b"IEND":
            require(size == 0 and payload > 0 and end + 4 == len(data), name)
            return
        at = end + 4
    raise ValueError(f"incomplete PNG {name}")


def inventory(folder):
    files = {}
    for entry in folder.iterdir():
        require(entry.is_file() and not entry.is_symlink(), f"unexpected entry {entry}")
        if entry.name == "SHA256SUMS":
            continue
        data = entry.read_bytes()
        if entry.suffix == ".png":
            png(data, entry.name)
        files[entry.name] = hashlib.sha256(data).hexdigest()
    lines = (folder / "SHA256SUMS").read_text().splitlines()
    require(sorted(lines) == sorted(f"{digest}  {name}" for name, digest in files.items()),
            f"bad manifest {folder}")
    require((folder / "compat.sha256").read_text() == PINS["tacz.jar"] + "  tacz.jar\n"
            and (folder / "options.sha256").read_text() == hashlib.sha256(OPTIONS).hexdigest() + "  -\n",
            "expected pinned TaCZ only and fixed display options")
    return files


class Scene:
    def __init__(self, arm):
        self.hd = arm == "hd1"
        self.actors = {}
        self.serial = 0
        self.nanos = None
        self.ticks = {}
        self.previous = dict.fromkeys(SIDES)
        self.edges = {side: [] for side in SIDES}

    def frame(self, pair, camera, origins=None, band=None):
        walking = origins is None
        first, second = pair
        serial, now = first["serial"], first["nanos"]
        require(integer(serial, self.serial + 1) and type(now) is int
                and (self.nanos is None or now > self.nanos), "out-of-order observation")
        if walking:
            require(serial == self.serial + 1, "gap in walking frames")
        for side, row in zip(SIDES, pair, strict=True):
            require(row["side"] == side and integer(row["serial"], 1) and row["serial"] == serial
                    and type(row["nanos"]) is int and row["nanos"] == now
                    and integer(row["tick"], self.ticks.get(side, 0)) and integer(row["repeats"])
                    and all(finite(row[k]) for k in ("left", "right", "bodyY")), "unpaired draw")
            self.ticks[side] = row["tick"]
            uuid = UUID(row["uuid"])
            who = (row["id"], row["uuid"], row["match"], row["generation"])
            require(str(uuid) == row["uuid"] and uuid.int and integer(who[0], 1) and integer(who[2], 1)
                    and integer(who[3]) and self.actors.setdefault(side, who) == who,
                    f"changed actor {side}")
            atlas = ("hd1/" if self.hd else "") + side.lower() + ".png"
            require(row["texture"] == "brokenaccord:textures/entity/brokenaccord_soldiers/" + atlas,
                    f"unexpected atlas {side}")
            pos, eye = point(row["actor"]), point(row["camera"])
            d2 = sum((x-y)**2 for x, y in zip(eye, pos))
            require(same(eye, camera) and close(row["squared"], d2), f"bad camera or distance {side}")
            previous = self.previous[side]
            detail = choose(d2, previous)
            edge = walking and previous != detail
            require(row["nearBand"] is (detail == "near")
                    and row["detail"] == (detail.upper() if self.hd else "CONTROL")
                    and row["threshold"] is edge and row["rendererSwap"] is (edge and self.hd)
                    and type(row["moving"]) is bool, f"detail mismatch {serial} {side}")
            if walking:
                if edge:
                    require(row["moving"], f"stationary crossing {serial} {side}")
                    self.edges[side].append((serial, detail))
            else:
                require(detail == band and not row["moving"] and same(pos, origins[side]),
                        f"bad settled pose {side}")
            self.previous[side] = detail
        n, e = self.actors.values()
        require(n[0] != e[0] and n[1] != e[1] and n[2:] == e[2:], "inconsistent roster")
        self.serial, self.nanos = serial, now


def crossings(scene, rows, eye, originals):
    require(isinstance(rows, list) and 0 < len(rows) <= 3600 and len(rows) % 2 == 0, "walk length")
    start = scene.serial + 1
    turn = None
    for index in range(0, len(rows), 2):
        pair = rows[index:index+2]
        scene.frame(pair, eye)
        if turn is None and all(row["squared"] < 484 for row in pair):
            turn = scene.serial
    expected = set()
    for side, edges in scene.edges.items():
        require([band for _, band in edges] == ["near", "far"], f"incomplete walk {side}")
        # HostedDetail can request RETREAT in the frame of the later inward edge.
        require(turn is not None and edges[0][0] <= turn < edges[1][0], "missing shared turn")
        for serial, _ in edges:
            require(start <= serial - 3 and serial + 3 < scene.serial, f"short crossing {side}")
            expected.update(range(serial - 3, serial + 4))
    require(isinstance(originals, list) and all(integer(i, 1) for i in originals)
            and originals == sorted(expected), "missing or unexpected crossing originals")
    return turn, {f"hd1-walk-{serial}.png" for serial in expected}


def log_rows(folder):
    lines = (folder / "steps.log").read_text(encoding="utf-8").splitlines()
    require([line for line in lines if line.startswith("BA_DETAIL_LAUNCH")] == ["BA_DETAIL_LAUNCH oom=0"]
            and lines[-1] == "BA_DETAIL_LAUNCH oom=0" and not any(
                re.match(r"BA_CLIENT (FAIL|GAIT|DEATH|CROSS|COMBAT_OBS|CONTROL|CAPACITY|SQUAD)\b", line)
                for line in lines), "launcher failure or wrong observer")
    detail = [line.removeprefix("BA_CLIENT DETAIL ") for line in lines if line.startswith("BA_CLIENT DETAIL ")]
    require(len(detail) == 10, "expected start, five holds, two postures, pass and closed")
    return detail


def check_line(line, prefix, pair, sinks=()):
    rest = line.removeprefix(prefix).split()
    fields = ("natoD2", "edcD2") + (("natoSink", "edcSink") if sinks else ())
    require(line.startswith(prefix) and len(rest) == len(fields), "wrong detail log row")
    for token, key, value in zip(rest, fields, [r["squared"] for r in pair] + list(sinks), strict=True):
        require(token.startswith(key + "=") and close(float(token.split("=")[1]), value), key)


def check_arm(arm, identity):
    folder = ROOT / f"hd1-{arm}"
    files = inventory(folder)
    log = log_rows(folder)
    data, poses = load(folder / "hd1.json"), load(folder / "postures.json")
    require(all(data[k] == v for k, v in identity.items()) and poses["sha"] == identity["GITHUB_SHA"]
            and poses["run"] == identity["GITHUB_RUN_ID"] and poses["attempt"] == identity["GITHUB_RUN_ATTEMPT"]
            and all(d["arm"] == arm and integer(d["seed"]) and d["seed"] == SEED for d in (data, poses)),
            f"stale or mismatched {arm} evidence")
    bakes = data["modelBakes"]
    require(all(integer(i) for i in bakes) and bakes[0] > 0
            and bakes[1:] == ([0, 2, 2] if arm == "hd1" else [2, 0, 0]), "wrong bake set")
    require(data["complete"] is True and integer(data["orders"], 2) and integer(data["tickets"])
            and data["tickets"] == 30 and integer(data["retainedBeforeDisconnect"])
            and data["retainedBeforeDisconnect"] == 0
            and log[-2:] == [f"PASS arm={arm} holds=5 actors=2 reset=true retained=0", f"CLOSED arm={arm}"],
            "missing reset or closure")
    scene = Scene(arm)
    geometry, settled = data["geometry"], data["settled"]
    require(len(settled) == 10 and len(geometry) == len(data["holds"]) == 5, "fixed pose count")
    floor = point(geometry[0][2]["NATO"])[1]
    require(floor == int(floor), "nonintegral floor")
    for i, (name, distance, band) in enumerate(zip(HOLDS, (40, 28, 12, 28, 40),
                                                   ("far", "far", "near", "near", "far"), strict=True)):
        label, eye, origins = geometry[i]
        require(label == name and same(eye, (.5, floor + 1.62, .5-distance))
                and same(origins["NATO"], (-1.5, floor, .5)) and same(origins["EDC"], (2.5, floor, .5)),
                f"incorrect placement {name}")
        pair = settled[2*i:2*i+2]
        scene.frame(pair, eye, origins, band)
        hold = data["holds"][i]
        require(integer(hold["anchorSerial"], scene.serial+1)
                and integer(hold["endSerial"], hold["anchorSerial"]+1), "capture inside timing window")
        scene.serial = hold["endSerial"]
        check_line(log[i+1], f"HOLD arm={arm} name={name} frames={len(hold['frameNanos'])} "
                   f"ticks={len(hold['tickNanos'])} ", pair)
    n, e = scene.actors.values()
    require(log[0] == f"START arm={arm} seed={SEED} match={n[2]} nato={n[1]} edc={e[1]} noon=true",
            "wrong launch roster or seed")
    turn, expected = crossings(scene, data["motion"], geometry[-1][1], data["originals"])
    standing = {}
    for i, (pose, row) in enumerate(zip(("stand", "crouch"), poses["rows"], strict=True)):
        name = f"posture-{pose}.png"
        sinks = row["natoSink"], row["edcSink"]
        require(row["file"] == name and row["pose"] == pose
                and all(finite(v) and abs(v - i*3) < .001 for v in sinks), "posture mismatch")
        pair = row["nato"], row["edc"]
        scene.frame(pair, geometry[2][1], geometry[2][2], "near")
        for actor, sink in zip(pair, sinks, strict=True):
            side = actor["side"]
            if pose == "stand":
                standing[side] = actor["bodyY"], sink
            else:
                body, baseline = standing[side]
                require(abs((actor["bodyY"] - body) - (sink - baseline)) < .001,
                        f"body shift disagrees with sink {side}")
        check_line(log[6+i], f"POSTURE arm={arm} pose={pose} serial={scene.serial} ", pair, sinks)
        expected.add(name)
    expected.update(f"hd1-{name}.png" for name in HOLDS)
    expected.update(("steps.log", "hd1.json", "postures.json", "compat.sha256", "options.sha256"))
    require(set(files) == expected, "missing or extra evidence")
    require(files["posture-stand.png"] != files["posture-crouch.png"], "identical posture captures")
    return data, dict(actors=scene.actors, crossings=scene.edges, turnSerial=turn,
                      modelBakes=bakes, sha256=files)


def review(identity):
    assets = load(Path("main-receipt/hd1-assets.json"))
    require(all(assets[key] == identity[key] for key in IDENTITY[:3])
            and re.fullmatch("[0-9a-f]{64}", assets["jar"])
            and assets["shapeCases"] == {
                "org.brokenaccord.client.soldiers.SoldierShapeTest": 10,
                "org.brokenaccord.client.soldiers.hd1.SoldierShapeTest": 18},
            "missing paired assets from this Main attempt")
    control, left = check_arm("control", identity)
    hd, right = check_arm("hd1", identity)
    require({x[1] for x in left["actors"].values()}.isdisjoint(x[1] for x in right["actors"].values()),
            "reused launch identities")
    distances = hold_geometry(control["geometry"], hd["geometry"])
    timing = compare_holds(control["holds"], hd["holds"], duration_ns=10_000_000_000, actors=2)
    return dict(**identity, mainAssets=assets, seed=SEED, control=left, hd1=right, squaredDistances=distances,
                timing=timing, visualReview="pending", scope="TaCZ-only 1v1 appearance diagnostic")


if __name__ == "__main__":
    hosted()
    identity = {key: os.environ[key] for key in IDENTITY}
    require(re.fullmatch("[0-9a-f]{40}", identity["GITHUB_SHA"])
            and all(re.fullmatch("[1-9][0-9]*", identity[key]) for key in IDENTITY[1:3])
            and identity["GITHUB_JOB"] == "hd1-pair", "wrong hosted identity")
    result = review(identity)
    with (ROOT / "hd1-pair.json").open("x", encoding="utf-8") as out:
        json.dump(result, out, indent=2, allow_nan=False)
        out.write("\n")
    print("BA_HD1_PAIR_RECONCILED", *identity.values(), "visualReview=pending")
