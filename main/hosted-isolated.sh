#!/usr/bin/env bash
# Optional independent first-casualty observation. Never reuse a regular smoke home or evidence path.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_CLIENT_HOME BA_ISOLATED_SCENE=true LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
output="$PWD/evidence/client-isolated"
mkdir -p "$PWD/evidence"
mkdir "$output" "$BA_CLIENT_HOME/frames"
log="$output/steps.log"
: > "$log"
bash ci/mods.sh
cat > "$BA_CLIENT_HOME/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
pauseOnLostFocus:false
renderDistance:5
simulationDistance:5
guiScale:2
fov:-0.45
maxFps:30
enableVsync:false
tutorialStep:none
OPTIONS

rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --max-workers=2 -PbaClientSmoke "-PcompatDir=$RUNNER_TEMP/compat" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '/BA_CLIENT / { print; fflush() }' | tee "$log" || rc=$?
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$output/"; fi
late=("$BA_CLIENT_HOME"/frames/late/*.png)
if (( ${#late[@]} )); then
  mkdir "$output/late"
  cp "${late[@]}" "$output/late/"
fi
if (( rc != 0 )) || grep -Fq 'BA_CLIENT FAIL ' "$log" ||
   [[ $(grep -Fc 'BA_CLIENT ISOLATED END ' "$log") != 1 || $(grep -Fc 'BA_CLIENT SUMMARY ' "$log") != 1 ]]; then
  awk '/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
       match($0, /[[:alnum:]_]+\.java:[0-9]+: error:/) {print substr($0, RSTART, RLENGTH)}
       END {printf "BA_ISOLATED_LAUNCH oom=%d\n", oom}' "$BA_CLIENT_HOME/launch.log" | tail -24
  echo "::error::Isolated observer failed or did not stop cleanly (exit $rc)"
  exit 1
fi
if grep -Fq 'BA_CLIENT ISOLATED END captured=false cleaned=true' "$log"; then
  [[ $(grep -Fc 'BA_CLIENT ISOLATED INCONCLUSIVE reason=' "$log") == 1 ]] || exit 1
  if grep -Fq 'BA_CLIENT ISOLATED CAPTURE ' "$log"; then exit 1; fi
  echo "Isolated 1v1 inconclusive. See steps.log for the observation limit." >> "$GITHUB_STEP_SUMMARY"
  echo "::warning::No isolated visual evidence accepted"
  exit 3
fi
[[ ${#frames[@]} == 9 && $(grep -Fc 'BA_CLIENT ISOLATED END captured=true cleaned=true' "$log") == 1 ]] || exit 1
review="$BA_CLIENT_HOME/review.log"
# The archived IsolatedReview expects the subject row to end at preHurt.
# Validate the added readback timings, then give only that reviewer the old row format.
early="$BA_CLIENT_HOME/early-review"
mkdir "$early"
cp "${frames[@]}" "$early/"
python3 - "$log" "$early/steps.log" <<'PY'
from pathlib import Path
import re
import sys

trace = Path(sys.argv[1]).read_text(encoding="utf-8")
timing = re.compile(
    r"(?P<row>BA_CLIENT RAGDOLL subject=(?P<id>[a-f0-9-]{36}) [^\n]*? preHurt=(?:true|false))"
    r" confirmUs=\d+ selectedUs=\d+ latestPreUs=-\d+ preGapUs=\d+ selectionGapUs=\d+"
    r" attempts=[1-9]\d* lastRenderUs=-?\d+ lastGapUs=\d+ liveWaits=\d+ lastLiveUs=-?\d+"
    r" spacingWaits=\d+ lastSpacingUs=-?\d+ firstNonLiveUs=\d+ firstState=(?:dead|absent)"
    r" readStartUs=(?P<start>\d+) readEndUs=(?P<end>\d+)[ \t]*$", re.MULTILINE)
rows = list(timing.finditer(trace))
if len(rows) != 1 or trace.count("BA_CLIENT RAGDOLL subject=") != 1:
    sys.exit("Expected one timed casualty")
row = rows[0]
transition = re.findall(r"BA_CLIENT RAGDOLL frame=2 subject=([a-f0-9-]{36}) dtUs=(\d+) ", trace)
if transition != [(row["id"], row["end"])] or int(row["start"]) > int(row["end"]):
    sys.exit("Readback timing does not match the first post-death frame")
Path(sys.argv[2]).write_text(timing.sub(r"\g<row>", trace), encoding="utf-8")
PY
java -Djava.awt.headless=true isolated-scene/src/clientSmoke/java/org/brokenaccord/smoke/isolated/IsolatedReview.java \
  "$early" | tee "$review"
java -Djava.awt.headless=true ragdoll-checks/src/clientSmoke/java/org/brokenaccord/smoke/ragdoll/RagdollReview.java \
  "$output" | tee -a "$review"
[[ $(grep -c '^BA_ISOLATED_BEFORE isolated-before.png ' "$review") == 1 &&
   $(grep -c '^BA_RAGDOLL ' "$review") == 8 && $(grep -c '^BA_RAGDOLL_CONTEXT ' "$review") == 8 ]] || exit 1
subject=$(sed -nE 's/^BA_ISOLATED_SEQUENCE frames=9 subject=([a-f0-9-]+) preHurt=(true|false) review=pending$/\1/p' "$review")
[[ "$subject" =~ ^[a-f0-9-]{36}$ ]] || exit 1
grep -Fxq "BA_RAGDOLL_SEQUENCE frames=8 subject=$subject review=pending" "$review"
if [[ ${BA_LATE_OBSERVATION:-false} == true ]]; then
  if grep -Fq 'BA_CLIENT LATE INCONCLUSIVE ' "$log"; then
    echo "::warning::Late observation inconclusive. See steps.log for the observation limit."
    exit 3
  fi
  java -Djava.awt.headless=true late-observation/src/clientSmoke/java/org/brokenaccord/smoke/late/LateReview.java \
    "$output" | tee -a "$review"
  [[ ${#late[@]} == 4 &&
     $(grep -c '^BA_LATE_SEQUENCE ' "$review") == 1 &&
     $(grep -Fxc "BA_LATE_SEQUENCE frames=4 subject=$subject review=pending" "$review") == 1 &&
     $(grep -c '^BA_LATE_DETAIL ' "$review") == 4 &&
     $(grep -c '^BA_LATE_CONTEXT ' "$review") == 4 ]] || exit 1
  echo "Isolated 1v1 captured nine early and four late frames for the same casualty. Visual review pending." >> "$GITHUB_STEP_SUMMARY"
else
  echo "Isolated 1v1 captured nine verified frames. Visual review pending." >> "$GITHUB_STEP_SUMMARY"
fi
