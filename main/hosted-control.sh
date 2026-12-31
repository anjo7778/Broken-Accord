#!/usr/bin/env bash
# One matched pair in a fresh disposable demo. Never run the regular duel or replay in this job.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=true BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
output="$PWD/evidence/client-control"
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
if ((rc != 0)) || grep -Eq 'BA_CLIENT (FAIL|ISOLATED|RAGDOLL|LATE) ' "$log" ||
   [[ $(grep -Fc 'BA_CLIENT SUMMARY ' "$log") != 1 || $(grep -Fc 'BA_CLIENT CONTROL END ' "$log") != 1 ]]; then
  awk '/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
       match($0, /[[:alnum:]_]+\.java:[0-9]+: error:/) {print substr($0, RSTART, RLENGTH)}
       END {printf "BA_CONTROL_LAUNCH oom=%d\n", oom}' "$BA_CLIENT_HOME/launch.log" | tail -24
  echo "::error::Control observer failed or did not stop cleanly (exit $rc)"
  exit 1
fi
if grep -Fq 'BA_CLIENT CONTROL INCONCLUSIVE ' "$log"; then
  echo "::warning::Pair inconclusive. See steps.log for the observation limit."
  exit 3
fi
[[ ${#frames[@]} == 8 &&
   $(grep -Fc 'BA_CLIENT CONTROL CAPTURE frames=8 review=pending' "$log") == 1 &&
   $(grep -Fc 'BA_CLIENT CONTROL END captured=true cleaned=true' "$log") == 1 ]]
review="$BA_CLIENT_HOME/review.log"
java -Djava.awt.headless=true ragdoll-control/src/clientSmoke/java/org/brokenaccord/smoke/control/ControlReview.java \
  "$output" | tee "$review"
[[ $(grep -Fxc 'BA_CONTROL_SEQUENCE frames=8 review=pending' "$review") == 1 &&
   $(grep -c '^BA_CONTROL_COMPARE ' "$review") == 1 &&
   $(grep -c '^BA_CONTROL_WINDOW ' "$review") == 8 ]]
for view in VANILLA SOLDIER CONTEXT; do
  [[ $(grep -c "^BA_CONTROL_$view " "$review") == 8 ]]
done
echo "Matched pair captured eight verified frames. Visual review pending." >> "$GITHUB_STEP_SUMMARY"
