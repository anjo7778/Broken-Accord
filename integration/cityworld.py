"""Check hosted discovery identities and planned camera records. No gameplay inference."""

import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import sys
import zlib

PHASES = ("FIRST", "RECOVERY", "CONTROL")
DIRECTIONS = {"north": (0, -1), "south": (0, 1), "east": (1, 0), "west": (-1, 0)}
PASS = "BA_CLIENT CITYWORLD PASS identities=3 recovered=true cleaned=true"
IDENTITY = re.compile(
    r"BA_CLIENT CITYWORLD phase=(?P<phase>FIRST|RECOVERY|CONTROL) preset=cityworld:city seed=2026123101 "
    r"folder=BA-City-(?P<folder>first|control) export=ba-(?P<export>first|recovery|control) "
    r"generator=me\.daddychurchill\.CityWorld\.worldgen\.CityWorldChunkGenerator "
    r"style=(?i:modern) settings=cityworld:modern language=(?P<language>[A-Za-z0-9_-]{1,48}) "
    r"stamped=(?P<stamped>[A-Za-z0-9_-]{1,48}) spawn=(?P<spawn>-?\d+,-?\d+,-?\d+) "
    r"feet=(?P<feet>-?\d+,-?\d+,-?\d+) digest=(?P<digest>[a-f0-9]{64})"
)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def export_digest(root):
    """Match HostedCityWorld.digest over Linux relative paths and original JSON bytes."""
    require(root.is_dir() and root.resolve() == root.absolute(), "invalid settings root")
    digest = hashlib.sha256()
    files = 0
    size = 0
    for path in sorted(root.rglob("*"), key=lambda p: p.relative_to(root).as_posix()):
        require(not path.is_symlink(), "linked export entry")
        if path.is_dir():
            continue
        name = path.relative_to(root).as_posix()
        require(path.is_file() and re.fullmatch(r"[a-zA-Z0-9_.\-/]+\.json", name)
                and all(not part.startswith(".") for part in path.relative_to(root).parts)
                and 0 < path.stat().st_size <= 4_194_304, "unexpected settings entry")
        data = path.read_bytes()
        size += len(data)
        require(size <= 32 * 1024 * 1024 and files < 1024, "oversized settings export")
        parsed = json.loads(data.decode("utf-8"))
        require(not re.search(r"/(?:home|root|tmp|opt|usr|var|mnt|github)/|[a-z]:[\\/]Users[\\/]|"
                              r"-----BEGIN [^\"\\]*PRIVATE KEY|gh[pousr]_[a-zA-Z0-9]{28,}",
                              json.dumps(parsed), re.I), "unexpected settings content")
        digest.update(name.encode("utf-8") + b"\0" + data + b"\0")
        files += 1
    require(files, "empty settings export")
    return digest.hexdigest()


def collect_settings(home, folder):
    """Stage JSON files under original relative names for comparison with the server digest."""
    for phase in PHASES:
        source = home / "config/cityworld/exports" / ("ba-" + phase.lower())
        if not source.is_dir():
            continue
        require(source.resolve() == source.absolute(), "linked settings source")
        target = folder / "settings" / phase.lower()
        target.mkdir()
        for path in source.rglob("*.json"):
            require(path.is_file() and path.resolve() == path.absolute()
                    and 0 < path.stat().st_size <= 4_194_304, "unusable settings source")
            copy = target / path.relative_to(source)
            copy.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, copy)


def preserve_exports(folder, lines):
    """Keep only validated settings tied to a server identity, even when later cameras fail."""
    exports = folder / "exports"
    exports.mkdir()
    for line in lines:
        match = IDENTITY.fullmatch(line)
        if not match:
            continue
        phase = match["phase"].lower()
        source = folder / "settings" / phase
        require(match["export"] == phase and export_digest(source) == match["digest"],
                "unverified settings export")
        shutil.copytree(source, exports / phase)
        print(f"BA_CITY_EXPORT phase={phase} digest={match['digest']}")


BACKUP_SEQUENCE = (
    "backupReady phase=RECOVERY detached=true prior=0",
    "BackupConfirmScreen phase=RECOVERY stage=LOADING",
    "warningButton phase=RECOVERY index=1 key=selectWorld.backupJoinConfirmButton active=true visible=true",
    "warningButton phase=RECOVERY index=2 key=selectWorld.backupJoinSkipButton active=true visible=true",
    "warningButton phase=RECOVERY index=3 key=gui.cancel active=true visible=true",
    "warningTitle phase=RECOVERY key=selectWorld.backupQuestion.experimental buttons=3 decision=pending",
    "backupConfirm phase=RECOVERY attempt=1 experimental=true skip=false",
    "backupVerified phase=RECOVERY archives=1 levelDat=matched crc=true",
)


def identities(folder, *, replica=False):
    rows = []
    active = finished = False
    backup_step = 0
    for line in (folder / "steps.log").read_text(encoding="utf-8").splitlines():
        require(not line.startswith(("BA_CLIENT FAIL", "BA_CLIENT DEATH", "BA_CLIENT CITYWORLD abort=")),
                "failed discovery")
        if not line.startswith("BA_CLIENT CITYWORLD "):
            continue
        require(not finished, "late discovery event")
        if line == PASS:
            require(len(rows) == 3 and not active, "premature discovery pass")
            finished = True
        elif line.startswith("BA_CLIENT CITYWORLD stopped="):
            require(active and line == f"BA_CLIENT CITYWORLD stopped={rows[-1]['phase']} detached=true",
                    "missing or incorrect server stop")
            active = False
        elif line.startswith("BA_CLIENT CITYWORLD ui="):
            ui = line.removeprefix("BA_CLIENT CITYWORLD ui=")
            if ui.lower().startswith(("backup", "warning")):
                require(replica and len(rows) == 1 and not active and backup_step < len(BACKUP_SEQUENCE)
                        and ui == BACKUP_SEQUENCE[backup_step], "unexpected backup or warning event")
                backup_step += 1
            elif replica and len(rows) == 1 and not active and backup_step:
                require(backup_step in (1, 7) and re.fullmatch(
                    r"(none|GenericMessageScreen|ProgressScreen|LevelLoadingScreen|ReceivingLevelScreen) "
                    r"phase=RECOVERY stage=LOADING", ui), "unexpected screen during recovery")
        else:
            match = IDENTITY.fullmatch(line)
            require(match and not active and len(rows) < 3, "invalid or overlapping world identities")
            row = match.groupdict()
            phase = PHASES[len(rows)]
            if replica and phase == "RECOVERY":
                require(backup_step == len(BACKUP_SEQUENCE), "missing verified backup before recovery")
            require(row["phase"] == phase and row["export"] == phase.lower()
                    and row["folder"] == ("control" if phase == "CONTROL" else "first"),
                    "wrong discovery pass or folder")
            require(export_digest(folder / "settings" / row["export"]) == row["digest"],
                    "settings differ from server export")
            if rows:
                for field in ("language", "stamped", "spawn", "digest"):
                    require(row[field] == rows[0][field], f"{phase} changed {field}")
            rows.append(row)
            active = True
    require(finished, "missing discovery pass")
    return rows


def xyz(value, parse=int):
    point = tuple(map(parse, value.split(",")))
    require(len(point) == 3 and all(math.isfinite(v) for v in point), "invalid coordinates")
    return point


def records(lines):
    """Group only measurements made between identity and the corresponding detach."""
    passes = {phase: {} for phase in PHASES}
    active = None
    for line in lines:
        if match := IDENTITY.fullmatch(line):
            active = match["phase"]
        elif line.startswith("BA_CLIENT CITYWORLD stopped="):
            active = None
        elif line.startswith(("BA_CLIENT CITY_", "BA_CLIENT CITYWORLD ui=camera")):
            _, key, *tokens = line.split()
            require(all("=" in token for token in tokens), "malformed city record")
            fields = dict(token.split("=", 1) for token in tokens)
            require(active and fields.get("phase") == active and len(fields) == len(tokens),
                    "unbound or duplicate city fields")
            group = passes[active]
            if key == "CITYWORLD":
                key = fields["ui"]
                require(key in ("cameraEntered", "cameraRestored") and key not in group,
                        "duplicate or unexpected camera marker")
            require("cameraRestored" not in group, "late camera event")
            if key in ("CITY_FRAME", "cameraRestored"):
                require("cameraEntered" in group, "missing camera start")
            else:
                require("cameraEntered" not in group, "late survey event")
            group.setdefault(key, []).append(fields)
    return passes


def check_scan(identity, group):
    scans = group.get("CITY_SCAN", [])
    require(len(scans) == 1, "expected one scan")
    scan = scans[0]
    require(scan["seed"] == "2026123101" and scan["spawn"] == identity["spawn"]
            and scan["owner"] == identity["feet"] and 0 <= int(scan["ms"]) <= 120000,
            "scan identity or time mismatch")
    x, _, z = xyz(scan["spawn"])
    cx, cz = x // 16, z // 16
    require(scan["bounds"] == f"{cx-4},{cz-4},{cx+4},{cz+4}", "wrong survey bounds")
    chunks = group.get("CITY_CHUNK", [])
    expected = {f"{x},{z}" for x in range(cx-4, cx+5) for z in range(cz-4, cz+5)}
    require(len(chunks) == 81 and {c["at"] for c in chunks} == expected
            and all(c["loaded"] in ("true", "false") for c in chunks), "missing or duplicate chunk")
    missing = sum(c["loaded"] == "false" for c in chunks)
    require(int(scan["unknown"]) == missing and int(scan["loaded"]) == 81 - missing,
            "inconsistent server chunk count")
    if scan["status"] == "NO_ROUTE":
        require(not missing and scan["route"] == scan["digest"] == "none"
                and not group.keys() - {"CITY_FRAME", "CITY_SCAN", "CITY_CHUNK", "cameraEntered", "cameraRestored"},
                "unexpected route evidence")
    else:
        require(scan["status"] in ("EXPOSED", "CANDIDATE") and scan["route"] == "modern-01"
                and re.fullmatch(r"[0-9a-f]{64}", scan["digest"]), "unresolved survey")
    return scan


def expand_path(turns, span):
    require(2 <= len(turns) <= (span + 5) * 17, "invalid turn count")
    start, goal = turns[0], turns[-1]
    dx, dz = goal[0] - start[0], goal[2] - start[2]
    require(start[1] == goal[1] and sorted((abs(dx), abs(dz))) == [0, span], "wrong route span")
    cells = [start]
    seen = {start}
    for a, b in zip(turns, turns[1:]):
        x, z = b[0] - a[0], b[2] - a[2]
        n = abs(x) + abs(z)
        require(a[1] == b[1] and x * z == 0 and 0 < n <= span + 4, "noncardinal or unbounded segment")
        for i in range(1, n + 1):
            p = a[0] + i * (x // n), a[1], a[2] + i * (z // n)
            u, v = p[0] - start[0], p[2] - start[2]
            require(-2 * span <= u * dx + v * dz <= (span + 2) * span
                    and abs(u * dz - v * dx) <= 8 * span and p not in seen, "escaped or looping route")
            cells.append(p)
            seen.add(p)
    return cells


def separate(first, second):
    require(first != second and first[0] == second[0] and first[-1] == second[-1], "duplicated or shifted approach")
    banned = {(x + dx, z + dz) for x, _, z in first for dx in (-1, 0, 1) for dz in (-1, 0, 1)}
    for p in second:
        if math.dist(p, first[0]) > 2 and math.dist(p, first[-1]) > 6:
            require((p[0], p[2]) not in banned, "approaches overlap or run adjacent")


def views(scan, group):
    spawn = xyz(scan["spawn"])
    sectors = group.get("CITY_SECTOR", [])
    points = group.get("CITY_POINT", [])
    middle = spawn
    if scan["route"] != "none":
        require([s["sector"] for s in sectors] == ["1", "2"], "wrong sector sequence")
        a, b = (xyz(s["center"]) for s in sectors)
        forward = sectors[0]["facing"].lower()
        require(forward in DIRECTIONS and sectors[1]["facing"].lower() == forward, "wrong sector facing")
        fx, fz = DIRECTIONS[forward]
        require(b == (a[0] + 32 * fx, a[1], a[2] + 32 * fz), "unexpected sector displacement")
        middle = tuple((i + j + 1) // 2 for i, j in zip(a, b))
    yield "spawn", spawn, 0
    yield "overhead", middle, 180
    cursor = 0
    for sector in sectors:
        number = sector["sector"]
        center = xyz(sector["center"])
        require(sector["route"] == scan["route"] and sector["radius"] == "6", "wrong sector")
        for side in ("NATO", "EDC"):
            offset = -13 if side == "NATO" else 13
            owner = (center[0] + offset * fx, center[1], center[2] + offset * fz)
            for approach in ("1", "2"):
                path = []
                while cursor < len(points):
                    row = points[cursor]
                    if (row["sector"], row["side"], row["approach"]) != (number, side, approach):
                        break
                    require(row["mode"] == "PLANNED" and row["route"] == scan["route"]
                            and row["ordinal"] == str(len(path)), "invalid approach point")
                    path.append(xyz(row["feet"]))
                    cursor += 1
                require(2 <= len(path) <= 7 and path[0] == owner and path[-1] == center,
                        "wrong owner start or incomplete approach")
                cells = expand_path(path, 13)
                if approach == "1":
                    primary = cells
                else:
                    separate(primary, cells)
                for i, (at, nxt) in enumerate(zip(path, path[1:])):
                    dx, dz = at[0] - nxt[0], nxt[2] - at[2]
                    require(dx or dz, "duplicate waypoint")
                    yield f"s{number}-{side}-{approach}-{i}", at, math.degrees(math.atan2(dx, dz))
        facing = {"north": 180, "south": 0, "west": 90, "east": -90}.get(sector["facing"].lower())
        require(facing is not None, "invalid sector direction")
        yield f"s{number}-objective", center, facing
    require(cursor == len(points), "unmatched approach points")


def camera(row, phase, route, view):
    label, feet, yaw = view
    overhead = label == "overhead"
    parts = label.split("-")
    sector = parts[0][1:] if len(parts) > 1 else "none"
    path = parts[1:] if len(parts) == 4 else ["none", "0", "0"]
    require(row["phase"] == phase and row["route"] == route and row["seed"] == "2026123101"
            and row["file"] == f"city-{phase}-{label}.png" and row["mode"] == "PLANNED"
            and row["sector"] == sector and [row[k] for k in ("faction", "approach", "ordinal")] == path,
            "incorrect camera association")
    x, y, z = feet
    eye = (x + 0.5, y + (60 if overhead else 1.62), z + 0.5)
    require(xyz(row["feet"]) == feet and math.dist(eye, xyz(row["camera"], float)) <= 0.01
            and abs((float(row["yaw"]) - yaw + 180) % 360 - 180) <= 0.1
            and abs(float(row["pitch"]) - (90 if overhead else 0)) <= 0.1
            and 30 <= int(row["fov"]) <= 110, "unexpected camera position or direction")
    cx, cz = x // 16, z // 16
    require(row["chunks"] == f"{cx-2},{cz-2},{cx+2},{cz+2}" and 0 <= int(row["unknown"]) <= 25,
            "invalid camera chunk bounds")


def layout(scan, group):
    if scan["route"] == "none":
        return ()
    expected = [(s, faction, str(i)) for s in ("1", "2") for faction in ("NATO", "EDC") for i in range(-1, 8)]
    cells, sights = group.get("CITY_CELL", []), group.get("CITY_SIGHT", [])
    for rows in (cells, sights):
        require([(r["sector"], r["side"], r["slot"]) for r in rows] == expected
                and all(r["route"] == scan["route"] for r in rows), "missing, repeated or unordered slot")
    frozen, exposed = [], False
    used = {"1": set(), "2": set()}
    for key, cell, sight in zip(expected, cells, sights):
        proposed, planned = xyz(cell["proposed"]), xyz(cell["planned"])
        require(cell["mode"] == "PLANNED" and cell["plannedHeadroom"] == "true"
                and cell["plannedDrop"] == "false" and planned not in used[key[0]]
                and all(cell[k] in ("true", "false") for k in
                        ("proposedOccupied", "plannedOccupied", "proposedDuplicate", "proposedDrop")),
                "invalid planned cell")
        require(cell["proposedDuplicate"] == str(proposed in used[key[0]]).lower(),
                "inconsistent prior reservation")
        used[key[0]].add(planned)
        if key[2] == "-1":
            starts = [p["feet"] for p in group["CITY_POINT"] if p["sector"] == key[0]
                      and p["side"] == key[1] and p["ordinal"] == "0"]
            require(proposed == planned and starts == [cell["planned"]] * 2, "approach owner mismatch")
        rays = (sight["objective"], sight["oppositeOwner"], *sight["oppositeBots"].split("_"))
        require(len(rays) == 10 and sight["eye"] == "1.62", "missing eye-height checks")
        for value in rays:
            if value != "open":
                xyz(value)
        require(sight["exposed"] == str("open" in rays).lower(), "incorrect sight classification")
        exposed |= "open" in rays
        # Occupancy varies between sessions. Keep it in the trace but outside the stable layout.
        sector = group["CITY_SECTOR"][int(key[0]) - 1]
        center = xyz(sector["center"])
        fx, fz = DIRECTIONS[sector["facing"].lower()]
        dx, dz = planned[0] - center[0], planned[2] - center[2]
        require(abs(dx * fx + dz * fz) <= 19 and abs(dz * fx - dx * fz) <= 8,
                "planned pad outside surveyed search area")
        # HostedCitySurvey.site assigns the owner the same proposal as slot 2.
        slot = 2 if key[2] == "-1" else int(key[2])
        along = (-1 if key[1] == "NATO" else 1) * (13 + 2 * (slot // 5))
        across = (slot % 5 - 2) * 2
        require(proposed == (center[0] + along * fx - across * fz, center[1],
                             center[2] + along * fz + across * fx), "incorrect proposed pad")
        require(max(abs(a - b) for a, b in zip(planned, proposed)) <= 4,
                "planned pad outside relocation search")
        steps = int(cell["objectiveSteps"])
        distance = abs(dx) + abs(dz)
        require(center[1] == planned[1] and 0 < steps < 39 * 17 and steps >= distance and (steps - distance) % 2 == 0,
                "impossible level-ground route length")
        frozen.append((key, proposed, planned, cell["plannedSupport"], steps, rays))
    require(exposed == (scan["status"] == "EXPOSED"), "inconsistent static exposure")
    transfer = group.get("CITY_TRANSFER", [])
    require(len(transfer) >= 2 and all(p["ordinal"] == str(i) and p["mode"] == "PLANNED"
            and p["route"] == scan["route"] for i, p in enumerate(transfer)), "invalid transfer")
    require([transfer[0]["feet"], transfer[-1]["feet"]] == [s["center"] for s in group["CITY_SECTOR"]],
            "transfer endpoints differ from objectives")
    return frozen, expand_path([xyz(p["feet"]) for p in transfer], 32)


def png_digest(path):
    """Validate dimensions, CRCs and the noninterlaced RGB(A) scanlines."""
    require(57 <= path.stat().st_size <= 8_388_608, "invalid city image size")
    data = path.read_bytes()
    require(data.startswith(b"\x89PNG\r\n\x1a\n"), "invalid PNG signature")
    cursor, stride = 8, 0
    payload = bytearray()
    while cursor + 12 <= len(data):
        size = int.from_bytes(data[cursor:cursor + 4], "big")
        kind = data[cursor + 4:cursor + 8]
        end = cursor + 8 + size
        require(end + 4 <= len(data) and zlib.crc32(data[cursor + 4:end]) == int.from_bytes(data[end:end + 4], "big"),
                "corrupt PNG chunk")
        chunk = data[cursor + 8:end]
        if kind == b"IHDR":
            require(cursor == 8 and size == 13 and chunk[:9] == bytes.fromhex("00000500000002d008")
                    and chunk[9] in (2, 6) and chunk[10:] == bytes(3), "expected 1280x720 RGB or RGBA")
            stride = 1 + 1280 * (3 if chunk[9] == 2 else 4)
        elif kind == b"IDAT":
            require(stride, "missing IHDR")
            payload.extend(chunk)
        elif kind == b"IEND":
            require(payload and size == 0 and end + 4 == len(data), "incomplete PNG")
            break
        cursor = end + 4
    else:
        raise ValueError("missing PNG end")
    stream = zlib.decompressobj()
    pixels = stream.decompress(payload, stride * 720 + 1)
    require(stream.eof and not stream.unused_data and len(pixels) == stride * 720
            and max(pixels[::stride]) <= 4, "invalid PNG scanlines")
    return hashlib.sha256(data).hexdigest()


def occupancy(group):
    changes = {}
    for event in group.get("CITY_OCCUPANCY", []):
        key = (event["sector"], event["side"], event["slot"])
        require(key not in changes, "duplicate occupancy event")
        changes[key] = event
    original, occupied = [], []
    for cell in group.get("CITY_CELL", []):
        key = (cell["sector"], cell["side"], cell["slot"])
        event = changes.pop(key, None)
        start = cell["proposedOccupied"]
        if event:
            start = event["initialProposed"]
            require(start in ("true", "false") and event["proposed"] == cell["proposed"]
                    and event["planned"] == cell["planned"] and event["plannedNow"] == cell["plannedOccupied"]
                    and event["proposedNow"] == cell["proposedOccupied"]
                    and (start != event["proposedNow"] or event["plannedNow"] == "true"),
                    "contradictory occupancy evidence")
        original.append(start)
        if cell["plannedOccupied"] == "true":
            require(event, "occupied planned pad lacks evidence")
            occupied.append(key)
    require(not changes, "orphan occupancy event")
    return original, occupied


def review(folder, *, replica=False):
    sessions = identities(folder, replica=replica)
    groups = records((folder / "steps.log").read_text(encoding="utf-8").splitlines())
    originals = folder / "frames"
    require(originals.is_dir() and originals.resolve() == originals.absolute(), "invalid frame directory")
    images = {}
    occupied = {}
    baseline = None
    incomplete = False
    for identity in sessions:
        phase = identity["phase"]
        group = groups[phase]
        scan = check_scan(identity, group)
        incomplete |= int(scan["unknown"]) > 0
        planned = list(views(scan, group))
        frames = group.get("CITY_FRAME", [])
        require(len(planned) == len(frames), "missing or extra city frames")
        entered, = group.get("cameraEntered", [])
        restored, = group.get("cameraRestored", [])
        require(entered["planned"] == restored["captured"] == str(len(frames))
                and entered["fov"] == frames[0]["fov"] and entered["hudHidden"] == "false"
                and restored["restored"] == "true"
                and int(restored["partial"]) == sum(int(r["unknown"]) > 0 for r in frames),
                "unverified camera entry or restoration")
        initial, occupied[phase] = occupancy(group)
        reference = (scan["status"], scan["route"], scan["digest"], planned, layout(scan, group), initial, frames[0]["fov"])
        if baseline is None:
            baseline = reference
        require(reference == baseline, "route, exposures, camera plan or FOV changed")
        previous = -1
        for row, view in zip(frames, planned):
            camera(row, phase, scan["route"], view)
            require(int(row["tick"]) > previous and int(row["renders"]) >= 8 and row["fov"] == baseline[-1],
                    "stale view or changed FOV")
            previous = int(row["tick"])
            incomplete |= int(row["unknown"]) > 0
            name = row["file"]
            path = originals / name
            require(name not in images and path.is_file() and not path.is_symlink(), "missing or repeated city PNG")
            images[name] = png_digest(path)
    require({p.name for p in originals.iterdir()} == images.keys(), "unindexed captures")
    suspect = [p for p in PHASES if images[f"city-{p}-spawn.png"] == images[f"city-{p}-overhead.png"]]
    return {"identities": sessions, "images": images, "staticStatus": baseline[0],
            "identicalSpawnOverhead": suspect,
            "occupiedPads": occupied, "missingChunks": incomplete, "visualReview": "pending", "gameplayVerified": False}


if __name__ == "__main__":
    from verify import PINS, hosted
    hosted()
    require(os.environ.get("BA_CITYWORLD") == "true", "dedicated job only")
    folder = Path("evidence/cityworld")
    pins = {**PINS, "cityworld.jar": "68f8e159f7b4fa458d61eb9d075af93780ae16295c4118685581bbe02ef58770"}
    require((folder / "pins.txt").read_text().splitlines() == [f"{v}  {k}" for k, v in pins.items()],
            "unexpected CityWorld mod set")
    lines = (folder / "steps.log").read_text().splitlines()
    if sys.argv[1:] == ["--exports"]:
        home = Path(os.environ["BA_CLIENT_HOME"])
        require(home.parent == Path(os.environ["RUNNER_TEMP"]) and home.name.startswith("ba-client-city-")
                and home.resolve() == home.absolute(), "unexpected discovery home")
        collect_settings(home, folder)
        preserve_exports(folder, lines)
        sys.exit(0)
    require(len(sys.argv) == 1, "unexpected discovery argument")
    require(lines[-2:] == ["BA_CITYWORLD_LAUNCH oom=0", "BA_CITYWORLD_EXIT code=0"], "unclean launch")
    recovery = os.environ.get("BA_CITY_RECOVERY")
    require(recovery in (None, "backup-replica"), "unexpected recovery mode")
    report = review(folder, replica=recovery == "backup-replica")
    report["backupVerified"] = recovery == "backup-replica"
    for row in report["identities"]:
        require(export_digest(folder / "exports" / row["export"]) == row["digest"], "missing archive export")
    report.update({key: os.environ[key] for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB")})
    (folder / "index.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"BA_CITYWORLD_INDEX status={report['staticStatus']} frames={len(report['images'])} "
          f"unknown={report['missingChunks']} identicalSpawnOverhead={','.join(report['identicalSpawnOverhead']) or 'none'} "
          "review=pending gameplayVerified=false")
