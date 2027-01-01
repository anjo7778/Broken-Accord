"""Index one hosted first-person arm, retaining the original field and injury traces."""
import json
import os
from pathlib import Path
import sys
import tomllib

from field import index_originals, read_trauma
from trauma_build import JAR, MAIN, check_jars
from trauma_trace import reconcile
from verify import hosted, require


def main():
    hosted()
    viewer, case, source = sys.argv[1:]
    require(viewer in ("NATO", "EDC") and case in ("off", "on"), "wrong Trauma arm")
    folder = Path(f"evidence/trauma-{viewer}-{case}")
    run = {key: os.environ[key] for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    build = json.loads(Path(source).read_text())
    jars = check_jars(MAIN, JAR)
    require(all(build[k] == v for k, v in run.items()) and build["sha256"] == jars, "wrong build identity")
    expected = ["BA_TRAUMA_RUN " + " ".join(f"{k}={v}" for k, v in run.items()) + f" viewer={viewer} case={case}"]
    expected.extend(f"BA_TRAUMA_JAR {name} {digest}" for name, digest in jars.items())
    require((folder / "profile.log").read_text().splitlines() == expected, "wrong launch provenance")
    settings = dict(enabled=case == "on", intensity=8, lifetime=12, perTick=24, perSecond=96, maxActive=96)
    for name in ("initial.toml", "final.toml"):
        config = tomllib.loads((folder / name).read_text())
        require(config == settings and all(type(config[k]) is type(v) for k, v in settings.items()),
                "wrong Trauma configuration")
    lines = (folder / "steps.log").read_text().splitlines()
    events, frames = read_trauma(lines, viewer)
    results = reconcile(lines, events, frames, case)
    index_originals(folder, frames)
    report = dict(run, viewer=viewer, case=case, settings=settings, sha256=jars, events=events, frames=frames,
                  expiry="unverified", **results)
    with (folder / "review.json").open("x") as stream:
        json.dump(report, stream, indent=2)
    print("BA_TRAUMA_FIELD", viewer, case, results["summary"], "visualReview=pending")


if __name__ == "__main__":
    main()
