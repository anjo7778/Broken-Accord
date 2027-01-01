"""Bind server equipment and client renderer callbacks to the original field index."""
import json
import math
import os
from pathlib import Path
import sys

from verify import hosted, require


PILLAGER = "net.minecraft.client.renderer.entity.PillagerRenderer"


def join(lines, report, *, vanilla=False):
    deaths, samples = [], []
    for line in lines:
        if not line.startswith("BA_CLIENT GEAR "):
            continue
        _, _, kind, *parts = line.split()
        row = dict(token.split("=", 1) for token in parts)
        require(kind in ("DEATH", "FRAME") and len(row) == len(parts), "invalid gear event")
        (deaths if kind == "DEATH" else samples).append(row)
    events = report["events"]
    lane, death = events["LANE"], events["DEATH"]
    require(len(deaths) == 1, "missing or repeated death equipment")
    server = deaths[0]
    require(server["tick"] == death["tick"] and server["match"] == death["match"]
            and server["uuid"] == death["victim"] and server["id"] == lane["id"]
            and server["weapon"] == lane["item"] and server["head"] != "absent", "wrong death equipment")
    window = [f for f in report["frames"] if int(f["dead"]) <= 35]
    require(len(samples) == len(window), "gear sample gap")
    seen, changes = set(), []
    for row, frame in zip(samples, window, strict=True):
        require(all(row[k] == frame[k] for k in ("file", "tick", "match", "uuid", "id", "present", "live")),
                "wrong gear frame")
        keys = "pre canceled post vanilla setup posed restored hands".split()
        counts = {k: int(row[k]) for k in keys}
        require(min(counts.values()) >= 0 and counts["canceled"] + counts["post"] <= counts["pre"]
                and (row["renderer"] != "none") == bool(counts["pre"]), "inconsistent render callbacks")
        if vanilla:
            require(row["renderer"] == (PILLAGER if counts["pre"] else "none")
                    and not any(counts[k] for k in ("vanilla", "setup", "posed", "restored", "hands")),
                    "unexpected custom renderer in vanilla control")
        angles = [float(row[k]) for k in ("headY", "torsoY", "headPitch", "torsoPitch")]
        require(all(math.isfinite(v) for v in angles) if counts["setup"] + counts["vanilla"]
                else all(math.isnan(v) for v in angles), "invalid model sample")
        if row["present"] == "false":
            require(row["head"] == row["weapon"] == "absent" and row["deathTime"] == "-1",
                    "equipment after removal")
            seen.add("absent")
        else:
            require(int(row["deathTime"]) >= 0 and "absent" not in (row["head"], row["weapon"]),
                    "missing actor equipment")
            if row["live"] == "false":
                seen.add("dead")
            elif counts["pre"] and counts["post"] and row["weapon"] == lane["item"]:
                seen.add("armed")
        state = tuple(row[k] for k in ("present", "live", "head", "weapon", "renderer", *keys))
        if not changes or changes[-1]["state"] != state:
            changes.append(dict(file=row["file"], dead=frame["dead"], state=state))
    require(seen == {"absent", "dead", "armed"}, "missing equipment transition")
    return dict(server=server, observations=samples, changes=changes, vanillaControl=vanilla,
                providerPose="unobserved", visualReview="pending")


if __name__ == "__main__":
    hosted()
    viewer, = sys.argv[1:]
    require(viewer in ("NATO", "EDC") and os.environ["BA_FIELD_GEAR"] == "observe", "wrong gear profile")
    folder = Path("evidence/field-" + viewer)
    report = json.loads((folder / "review.json").read_text())
    identity = {k: os.environ[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    require(all(report[k] == v for k, v in identity.items()) and report["events"]["START"]["viewer"] == viewer,
            "gear report identity mismatch")
    mode = os.environ.get("BA_FIELD_RENDERER")
    require(mode in (None, "vanilla"), "unknown field renderer")
    result = join((folder / "steps.log").read_text().splitlines(), report, vanilla=mode == "vanilla")
    (folder / "gear.json").write_text(json.dumps({**identity, **result}, indent=2) + "\n")
    print("BA_FIELD_GEAR", viewer, result["server"], len(result["observations"]),
          "vanillaControl=" + str(result["vanillaControl"]), "visualReview=pending")
