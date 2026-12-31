#!/usr/bin/env bash
# One fresh single-player client for the NATO squad deployment on GitHub Actions.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_CLIENT_HOME BA_SQUAD_DEPLOY=true BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CAPACITY
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/squad-deploy"
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames"
bash ci/mods.sh
args=(-PbaClientSmoke "-PcompatDir=$RUNNER_TEMP/compat")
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
  END {printf "BA_SQUAD_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$out/"; fi
if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|CROSS|CAPACITY|COMBAT_OBS|CONTROL|ISOLATED) ' "$out/steps.log"; then
  echo "::error::NATO squad deployment failed (exit $rc)"
  exit 1
fi
for marker in 'START match=1 side=NATO bots=8 tickets=30 seconds=35 sectors=2' 'ACTIVE role=NATO slots=2 survival=true' 'OBSERVED orders=' 'PASS winner='; do
  [[ $(grep -Fc "BA_CLIENT SQUAD $marker" "$out/steps.log") == 1 ]]
done
grep -Fqx 'BA_SQUAD_LAUNCH oom=0' "$out/steps.log"
grep -Eq '^BA_CLIENT SQUAD SCORE tick=[1-9][0-9]* sector=[12] nato=[1-9][0-9]* edc=0 points=[1-9][0-9]*$' "$out/steps.log"
grep -Eq '^BA_CLIENT SQUAD PASS winner=(NATO|EDC) respawns=[0-9]+ cleaned=true$' "$out/steps.log"
[[ ${#frames[@]} == 3 ]]
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
  --deployment "$out"/{setup,hud,result}.png
