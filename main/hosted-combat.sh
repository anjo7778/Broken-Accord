#!/usr/bin/env bash
# One actor per fresh GitHub-hosted private demo. Run vanilla first.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_RAGDOLL_COMBAT=${1:?expected vanilla, soldier or roster}
[[ "$BA_RAGDOLL_COMBAT" == vanilla || "$BA_RAGDOLL_COMBAT" == soldier || "$BA_RAGDOLL_COMBAT" == roster ]]
export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
output="$PWD/evidence/client-combat-$BA_RAGDOLL_COMBAT"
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
if ((rc != 0)) || grep -Eq 'BA_CLIENT (FAIL|DEATH|ISOLATED|RAGDOLL|CONTROL|LATE) ' "$log" ||
   [[ $(grep -Fc 'BA_CLIENT SUMMARY ' "$log") != 1 || $(grep -Fc 'BA_CLIENT COMBAT_OBS END ' "$log") != 1 ]]; then
  awk '/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
       match($0, /[[:alnum:]_]+\.java:[0-9]+: error:/) {print substr($0, RSTART, RLENGTH)}
       END {printf "BA_COMBAT_LAUNCH oom=%d\n", oom}' "$BA_CLIENT_HOME/launch.log" | tail -24
  echo "::error::Combat observation failed or did not stop cleanly (exit $rc)"
  exit 1
fi
[[ ${#frames[@]} == 9 &&
   $(grep -Fc 'BA_CLIENT COMBAT_OBS CAPTURE frames=9 review=pending' "$log") == 1 &&
   $(grep -Fc 'BA_CLIENT COMBAT_OBS END captured=true cleaned=true' "$log") == 1 &&
   $(grep -Fc "BA_CLIENT COMBAT_SCENE placed actor=$BA_RAGDOLL_COMBAT " "$log") == 1 &&
   $(grep -Fc 'BA_CLIENT COMBAT_SCENE death ' "$log") == 1 &&
   $(grep -Fc 'BA_CLIENT COMBAT_INPUT phase=verify firing=false attack=false shoot=false bindings=1 ' "$log") == 1 &&
   $(grep -Fc 'BA_CLIENT COMBAT_CLEAN mode=verify phase=done confirmed=true natural=true discarded=false absent=true restored=true stopped=true owner=true fixed=true' "$log") == 1 ]]
grep -Fq 'BA_CLIENT GUNPLAY PASS weapon=tacz item=tacz:m4a1 role=NATO ' "$log"
if [[ "$BA_RAGDOLL_COMBAT" == roster ]]; then
  [[ $(grep -Fc 'BA_CLIENT COMBAT_ROSTER subject=' "$log") == 1 &&
     $(grep -Ec 'BA_CLIENT COMBAT_PAIR id=[0-9]+ shots=1 orders=[1-9][0-9]* deaths=1 pending=1 allyRemoved=true fallbacks=0' "$log") == 1 ]]
fi
review="$BA_CLIENT_HOME/review.log"
java -Djava.awt.headless=true ragdoll-control/src/clientSmoke/java/org/brokenaccord/smoke/control/CombatReview.java \
  "$output" | tee "$review"
[[ $(grep -Fxc 'BA_COMBAT_SEQUENCE frames=9 review=pending' "$review") == 1 &&
   $(grep -c '^BA_COMBAT_TRACE ' "$review") == 1 &&
   $(grep -c '^BA_COMBAT_WINDOW ' "$review") == 9 ]]
for view in DETAIL CONTEXT; do
  [[ $(grep -c "^BA_COMBAT_$view " "$review") == 9 ]]
done
echo "Captured nine verified combat frames for $BA_RAGDOLL_COMBAT. Visual review pending." >> "$GITHUB_STEP_SUMMARY"
