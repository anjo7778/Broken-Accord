#!/usr/bin/env bash
# One GitHub-hosted job, two separate client processes and fresh disposable saves.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${GITHUB_SHA:-} =~ ^[0-9a-f]{40}$ && ${GITHUB_RUN_ID:-} =~ ^[0-9]+$ && ${GITHUB_RUN_ATTEMPT:-} =~ ^[0-9]+$ ]]
[[ $# == 0 && -n ${RUNNER_TEMP:-} && -n ${GITHUB_JOB:-} ]]
export BA_CLIENT_HOME BA_SOLDIER_DETAIL BA_GAIT=true BA_GAIT_LOADOUT=rifle BA_SOLDIER_SKINS=with-gait
export BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CAPACITY BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY BA_RAGDOLLIFIED
unset BA_ENEMY_LABELS BA_QUICK_TRIAL BA_LOADOUT_BOW BA_GAIT_SUBJECT BA_PROVIDER_VIEWER
for selector in BA_FIELD_GEAR BA_FIELD_RENDERER BA_TRAUMA_CASE BA_TRAUMA_TRACE BA_MATCH_PAUSE BA_LOADOUT_RIFLE; do
  [[ -z ${!selector+x} ]] || exit 2
done
bash ci/mods.sh
mkdir -p "$PWD/evidence"
for arm in control hd1; do
  export BA_SOLDIER_DETAIL="$arm"
  BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
  out="$PWD/evidence/hd1-$arm"
  mkdir "$out" "$BA_CLIENT_HOME/frames"
  (
    mkdir "$BA_CLIENT_HOME/only-tacz"
    cp "$RUNNER_TEMP/compat/tacz.jar" "$BA_CLIENT_HOME/only-tacz/"
    cd "$BA_CLIENT_HOME/only-tacz"
    sha256sum tacz.jar
  ) > "$out/compat.sha256"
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
fov:0.0
OPTIONS
  sha256sum < "$BA_CLIENT_HOME/options.txt" > "$out/options.sha256"
  rc=0
  (
    cd main
    timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
      --console=plain --max-workers=2 -PbaClientSmoke "-PcompatDir=$BA_CLIENT_HOME/only-tacz" runClient
  ) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
    /BA_CLIENT / {print substr($0, index($0, "BA_CLIENT ")); fflush()}
    /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
    match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
    END {printf "BA_DETAIL_LAUNCH oom=%d\n", oom}
  ' | tee "$out/steps.log" || rc=$?
  shopt -s nullglob
  frames=("$BA_CLIENT_HOME"/frames/hd1-*.png "$BA_CLIENT_HOME"/frames/posture-*.png)
  if [[ -f "$BA_CLIENT_HOME/frames/postures.json" ]]; then cp "$BA_CLIENT_HOME/frames/postures.json" "$out/"; fi
  if (( ${#frames[@]} )); then cp "${frames[@]}" "$out/"; fi
  if [[ -f "$BA_CLIENT_HOME/frames/hd1.json" ]]; then cp "$BA_CLIENT_HOME/frames/hd1.json" "$out/"; fi
  if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|GAIT|DEATH|CROSS|COMBAT_OBS|CONTROL|CAPACITY|SQUAD) ' "$out/steps.log"; then
    echo "::error::Appearance arm $arm failed (exit $rc)"
    exit 1
  fi
  grep -Fxq 'BA_DETAIL_LAUNCH oom=0' "$out/steps.log"
  grep -Fxq "BA_CLIENT DETAIL PASS arm=$arm holds=5 actors=2 reset=true retained=0" "$out/steps.log"
  grep -Fxq "BA_CLIENT DETAIL CLOSED arm=$arm" "$out/steps.log"
  for name in FAR GAP_APPROACH NEAR GAP_RETREAT FAR_RETURN; do [[ -s "$out/hd1-$name.png" ]]; done
  [[ -s "$out/hd1.json" && -s "$out/postures.json" ]]
  for pose in stand crouch; do
    [[ -s "$out/posture-$pose.png" && $(grep -Fc "BA_CLIENT DETAIL POSTURE arm=$arm pose=$pose " "$out/steps.log") == 1 ]]
  done
  (cd "$out" && sha256sum hd1.json hd1-*.png postures.json posture-*.png steps.log compat.sha256 options.sha256 > SHA256SUMS)
done
cmp evidence/hd1-{control,hd1}/compat.sha256
cmp evidence/hd1-{control,hd1}/options.sha256
# The Lead reader and visual review remain separate. This launcher does not issue acceptance.
