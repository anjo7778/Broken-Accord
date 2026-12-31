#!/usr/bin/env bash
# One fresh single-player client per loadout on GitHub Actions.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected standalone or mods}
[[ "$variant" == standalone || "$variant" == mods ]]
export BA_CLIENT_HOME BA_GAIT=true BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CAPACITY BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/gait-$variant"
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames"
args=(-PbaClientSmoke)
mods=false
if [[ "$variant" == mods ]]; then
  mods=true
  bash ci/mods.sh
  args+=("-PcompatDir=$RUNNER_TEMP/compat")
fi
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
    --console=plain --max-workers=2 "${args[@]}" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {print substr($0, index($0, "BA_CLIENT ")); fflush()}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_GAIT_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/gait-*.png)
if (( ${#frames[@]} )); then
  cp "${frames[@]}" "$out/"
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/GaitReview.java "$out"/gait-*.png
fi
if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|DEATH|CROSS|COMBAT_OBS|CONTROL|ISOLATED|CAPACITY|SQUAD) ' "$out/steps.log"; then
  echo "::error::Side-view soldier gait failed ($variant, exit $rc)"
  exit 1
fi
grep -Fqx 'BA_GAIT_LAUNCH oom=0' "$out/steps.log"
for marker in "START mods=$mods " 'OUTGOING age=' 'STOP shots=' "PASS mods=$mods cleaned=true"; do
  [[ $(grep -Fc "BA_CLIENT GAIT $marker" "$out/steps.log") == 1 ]]
done
for phase in WALK SPRINT CROUCH FIRE DEATH VANILLA; do
  [[ $(grep -Fc "BA_CLIENT GAIT RESULT phase=$phase " "$out/steps.log") == 1 ]]
done
[[ ${#frames[@]} -eq $(grep -c '^BA_CLIENT GAIT FRAME ' "$out/steps.log") ]]
