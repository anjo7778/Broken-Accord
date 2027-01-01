#!/usr/bin/env bash
# Proposed private packaged run. Requires Main's separate Ragdollified observer variant.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${GITHUB_REPOSITORY:-} == anjo7778/Broken-Accord && ${GITHUB_REF:-} == refs/heads/integration/next ]]
[[ ${GITHUB_EVENT_NAME:-} == push && ${BA_SOAK_PREFLIGHT:-0} == 0 && $# == 0 ]]
[[ ${BA_RAGDOLLIFIED:-} == true && ${BA_SCALE:-} == full && ${BA_SOAK_VARIANT:-} == ragdollified ]]
[[ ${BA_PLAYER_DEMO:-} == 1 && -z ${BA_SOLDIER_SKINS:-} && -z ${BA_GAIT:-} ]]
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
export BA_SOAK_HOME
BA_SOAK_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-soak-XXXXXXXX")
out="$PWD/evidence/provider-package"
mkdir -p "$PWD/evidence"
mkdir "$out" "$out/frames" "$BA_SOAK_HOME/frames"
compat=$(bash provider-trial/fetch.sh)
python3 -B -m integration.provider_package stage "$compat"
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
# Only the selected evidence rows and originals leave the disposable home.
log="$BA_SOAK_HOME/launch.log"
rc=0
timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash main/gradlew -p main/packaged \
    --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3G -PbaPlayerDemo runClient 2>&1 | tee "$log" | \
    awk 'match($0, /BA_(SOAK_LOADED|PLAYER_(PHASE|CLICK|COMMAND|EFFECTS|PROVIDER|START|CAMERA|DEATH|RESULT|TRACK|FRAME|SERIES|SHUTDOWN|FAILED|SITE|COMPLETE)) /) {
      print substr($0, RSTART); fflush()
    }' | tee "$out/steps.log" || rc=$?
find "$BA_SOAK_HOME/frames" -maxdepth 1 -type f -name '*.png' -exec cp -- {} "$out/frames/" \;
python3 -B - "$out" "$rc" <<'PY' | tee "$out/exit.log"
import os, re, sys
from pathlib import Path

folder, status = Path(sys.argv[1]), int(sys.argv[2])
oom = False
errors = 0
with (Path(os.environ["BA_SOAK_HOME"]) / "launch.log").open(errors="replace") as stream:
    for row in stream:
        oom |= any(token in row for token in ("OutOfMemoryError", "Cannot allocate memory", "GC overhead limit"))
        errors += int(bool(re.search(r"/(ERROR|FATAL)\]", row)) or "BA_PLAYER_FAILED " in row)
        bad = re.search(r"(PackagedPlayer|PlayerFrames|PackagedEvidence)\.java:(\d+): error:", row)
        if bad:
            print("BA_PLAYER_COMPILE", *bad.groups())
lines = (folder / "steps.log").read_text().splitlines()
for marker in ("BA_SOAK_LOADED ", "BA_PLAYER_START ", "BA_PLAYER_CAMERA ", "BA_PLAYER_RESULT ",
               "BA_PLAYER_SERIES ", "BA_PLAYER_SHUTDOWN ", "BA_PLAYER_COMPLETE "):
    errors += int(sum(line.startswith(marker) for line in lines) != 1)
for marker in ("BA_PLAYER_CAMERA firstPerson=true hud=true gun=tacz:m4a1",
               "BA_PLAYER_SHUTDOWN saved=true stopped=true hud=true captured=true",
               "BA_PLAYER_COMPLETE saved=true stopped=true visualReview=pending"):
    errors += int(lines.count(marker) != 1)
errors += int(any(line.startswith("BA_PLAYER_COMMAND ") for line in lines))
print(f"BA_PROVIDER_EXIT status={status} errors={errors} oom={oom} visualReview=pending")
if errors or oom or status:
    raise SystemExit(1)
PY
python3 -B -m integration.provider_package loaded
java -Djava.awt.headless=true main/packaged/review/PlayerReview.java "$out/frames"
