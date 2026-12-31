#!/usr/bin/env bash
# Two arguments from the private packaged job, inspected jar directory and reconciled records.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${BA_SOAK_PREFLIGHT:-0} == 0 && $# == 2 ]]
jars=${1:?inspected main jar directory}
records=${2:?reconciled records}
export BA_SOAK_HOME BA_SCALE=full BA_SOAK_VARIANT=mods BA_PLAYER_DEMO=1
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_SOAK_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-soak-XXXXXXXX")
mkdir "$BA_SOAK_HOME/stage" "$BA_SOAK_HOME/frames"
bash ci/mods.sh
python3 -B - "$jars" "$records" <<'PY'
import hashlib, os, shutil, sys
from pathlib import Path
from soak.validate import PINS, expected_jars, hosted

hosted(os.environ)
jars, records = map(Path, sys.argv[1:])
stage = Path(os.environ["BA_SOAK_HOME"]) / "stage"
files = expected_jars(records, os.environ, os.environ["BA_SOAK_VARIANT"])
for name, digest in files.items():
    original = (Path(os.environ["RUNNER_TEMP"]) / "compat" if name in PINS else jars) / name
    if original.is_symlink() or not original.is_file():
        raise SystemExit("Missing staged file: " + name)
    shutil.copyfile(original, stage / name)
    with (stage / name).open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
            raise SystemExit("Wrong staged file: " + name)
print("BA_SOAK_STAGED", sorted(files))
PY
out="$PWD/evidence/player-demo"
mkdir -p "$PWD/evidence"
mkdir "$out"
cat > "$BA_SOAK_HOME/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
pauseOnLostFocus:false
renderDistance:5
simulationDistance:5
guiScale:2
maxFps:30
enableVsync:false
tutorialStep:none
OPTIONS
log="$BA_SOAK_HOME/launch.log"
rc=0
timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash main/gradlew -p main/packaged \
    --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3G -PbaPlayerDemo runClient 2>&1 | tee "$log" | \
    awk 'match($0, /BA_(SOAK_LOADED|PLAYER_(PHASE|CLICK|COMMAND|EFFECTS|START|CAMERA|DEATH|RESULT|TRACK|FRAME|SERIES|SHUTDOWN|FAILED|SITE|COMPLETE)) /) {
      print substr($0, RSTART); fflush()
    }' | tee "$out/steps.log" || rc=$?
mkdir "$out/frames"
find "$BA_SOAK_HOME/frames" -maxdepth 1 -type f -name '*.png' -exec cp -- {} "$out/frames/" \;
python3 -B - "$out" "$rc" <<'PY' | tee "$out/exit.log" || rc=1
import json, os, re, sys
from pathlib import Path
out, rc = Path(sys.argv[1]), int(sys.argv[2])
home = Path(os.environ["BA_SOAK_HOME"])
errors, oom, categories, exceptions = int(rc != 0), False, {}, []
gore_off = False
with (home / "launch.log").open(errors="replace") as stream:
    for line in stream:
        memory = any(t in line for t in ("OutOfMemoryError", "Cannot allocate memory", "GC overhead limit"))
        oom |= memory
        # Only emit a boolean for the scoped command response. Do not export chat.
        gore_off |= "Gore off, intensity" in line and "(0 droplets live)" in line
        severity = re.search(r"/(ERROR|FATAL)\](?: \[([A-Za-z0-9_.$-]{1,100})/\])?", line)
        if severity:
            name = severity[2] or "other"
            if len(categories) >= 12 and name not in categories:
                name = "other"
            categories[name] = categories.get(name, 0) + 1
        if len(exceptions) < 8:
            problem = re.search(r"\b([A-Za-z_$][A-Za-z0-9_.$]{0,150}(?:Exception|Error))(?=:|$)", line)
            if problem and problem[1] not in exceptions:
                exceptions.append(problem[1])
        compile_error = re.search(r"(PackagedPlayer|PlayerFrames|PackagedEvidence)\.java:(\d+): error: ([\w ,()<>.]{1,120})", line)
        if compile_error:
            print("BA_PLAYER_COMPILE", *compile_error.groups())
        errors += int(memory or bool(severity) or "BA_PLAYER_FAILED " in line)
steps = (out / "steps.log").read_text()
for marker in ("BA_SOAK_LOADED variant=mods scale=full", "BA_PLAYER_COMMAND requested=gore-off",
               "BA_PLAYER_START ", "BA_PLAYER_CAMERA ", "BA_PLAYER_RESULT ", "BA_PLAYER_SERIES ",
               "BA_PLAYER_SHUTDOWN saved=true stopped=true hud=true captured=true",
               "BA_PLAYER_COMPLETE saved=true stopped=true visualReview=pending"):
    errors += int(steps.count(marker) != 1)
errors += int(not re.search(r"BA_PLAYER_SERIES selected=[1-3] complete=[1-3]\b", steps))
frames = {frame.name for frame in (out / "frames").iterdir()}
expected = set(re.findall(r"BA_PLAYER_FRAME file=(\S+[.]png) ", steps))
errors += int(len(expected) < 11 or frames != expected | {"setup.png", "deploy.png", "hud.png"})
print(f"BA_PLAYER_FEEDBACK goreOffZeroDropletsSeen={gore_off}")
print(f"BA_PLAYER_EXIT status={rc} errors={errors} oom={oom} frames={len(frames)} visualReview=pending")
if errors:
    print("BA_PLAYER_DIAGNOSTICS", json.dumps({"errorLoggers": categories, "exceptionTypesSeen": exceptions}))
    raise SystemExit(1)
PY
java -Djava.awt.headless=true main/packaged/review/PlayerReview.java "$out/frames"
exit "$rc"
