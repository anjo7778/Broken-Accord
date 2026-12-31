#!/usr/bin/env bash
# One fresh single-player client for a 256v256 NATO deployment on GitHub Actions.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected standalone or mods}
[[ "$variant" == standalone || "$variant" == mods ]]
export BA_CLIENT_HOME BA_CAPACITY=true BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_SQUAD_DEPLOY BA_GAIT
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/capacity-$variant"
if [[ -v BA_CAPACITY_SEARCH ]]; then
  [[ "$variant" == mods && ( "$BA_CAPACITY_SEARCH" == control || "$BA_CAPACITY_SEARCH" == nearest ) ]]
  export BA_CAPACITY_SEARCH
  out="$PWD/evidence/capacity-search-$BA_CAPACITY_SEARCH"
fi
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames"
args=(-PbaClientSmoke)
mods=false
if [[ "$variant" == mods ]]; then
  bash ci/mods.sh
  if [[ -v BA_CAPACITY_SEARCH ]]; then
    bash performance/ci/stage-capacity-search.sh
  fi
  args+=("-PcompatDir=$RUNNER_TEMP/compat")
  mods=true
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
  if [[ -v BA_CAPACITY_SEARCH ]]; then
    nearest=false
    if [[ "$BA_CAPACITY_SEARCH" == nearest ]]; then nearest=true; fi
    export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Xmx3840m -Dbrokenaccord.activity=true -Dbrokenaccord.localTiming=true -Dbrokenaccord.localSearch=$nearest -Dbrokenaccord.workers=2 -Dbrokenaccord.candidates=1 -Dbrokenaccord.grid=false -Dbrokenaccord.adaptive=false"
  fi
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --console=plain --max-workers=2 "${args[@]}" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {print substr($0, index($0, "BA_CLIENT ")); fflush()}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_CAPACITY_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$out/"; fi
if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|CROSS|SQUAD|COMBAT_OBS|CONTROL|ISOLATED) ' "$out/steps.log"; then
  echo "::error::256v256 deployment failed ($variant, exit $rc)"
  exit 1
fi
grep -Fqx 'BA_CAPACITY_LAUNCH oom=0' "$out/steps.log"
for marker in 'LIMIT default=8 rejected=257 ui=true server=true' \
  "START match=1 side=NATO bots=256 tickets=1000 seconds=120 sectors=2 commands=true squads=false mods=$mods" \
  'ACTIVE role=NATO slots=2 survival=true' \
  'SAMPLE tick=5 assigned=256/256 deployed=256/256 live=256/256 retries=0 failedAttempts=0/0' \
  'SAMPLE tick=240 ' 'LOSS tick=' 'RETURN tick=' 'RESET tick=' 'PASS bots=512 defaults=8 '; do
  [[ $(grep -Fc "BA_CLIENT CAPACITY $marker" "$out/steps.log") == 1 ]]
done
grep -Eq '^BA_CLIENT CAPACITY RESET tick=[0-9]+ peak=256/256 together=512 .* targetingFailures=0 .* soldiers=0 arrowsLeft=0$' "$out/steps.log"
grep -Eq '^BA_CLIENT CAPACITY PASS bots=512 defaults=8 respawns=[0-9]+ cleaned=true$' "$out/steps.log"
[[ ${#frames[@]} == 3 ]]
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
  --deployment "$out"/{limit,setup,hud}.png
if [[ -v BA_CAPACITY_SEARCH ]]; then
  [[ $(grep -Fc 'BA_CLIENT CAPACITY ROUTE seed=21010074 ' "$out/steps.log") == 1 ]]
  [[ $(grep -Fc 'BA_CLIENT CAPACITY_SEARCH RESULT ' "$out/steps.log") == 1 ]]
  [[ $(grep -Fxc "BA_CLIENT CAPACITY DRAIN arm=$BA_CAPACITY_SEARCH pending=0 queued=0" "$out/steps.log") == 1 ]]
  python3 -B performance/ci/capacity-search.py "$BA_CAPACITY_SEARCH" "$out/steps.log" | tee "$out/validation.log"
fi
