#!/usr/bin/env bash
# Run from the repository root for the isolated provider comparison, with one role per isolated hosted job.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${GITHUB_REPOSITORY:-} == anjo7778/Broken-Accord && ${GITHUB_REF:-} == refs/heads/test/client-hud-enemy-labels-cc9fe22-provider1 ]]
[[ ${GITHUB_EVENT_NAME:-} == push && ${GITHUB_SHA:-} =~ ^[0-9a-f]{40}$ ]]
role=${BA_ENEMY_LABELS:?set NATO, EDC or SPECTATE}
[[ "$role" == NATO || "$role" == EDC || "$role" == SPECTATE ]]
for selector in BA_RAGDOLL_COMBAT BA_RAGDOLLIFIED BA_SOLDIER_SKINS BA_GAIT BA_GAIT_LOADOUT BA_PLAYER_PACING \
  BA_MATCH_PAUSE BA_MATCH_PAUSE_PROFILE BA_PLAYER_MOVEMENT BA_SQUAD_DEPLOY BA_CROSSING BA_CROSSING_RESPAWN \
  BA_DEADLINE_MODE BA_CAPACITY BA_CAPACITY_SEARCH BA_QUICK_TRIAL BA_PLAYER_DEMO; do
  [[ -z ${!selector+x} ]] || { echo "::error::Unexpected $selector"; exit 1; }
done
shopt -s nullglob dotglob
[[ -d "${RUNNER_TEMP:?}" && $(realpath -e -- "$RUNNER_TEMP") == "$RUNNER_TEMP" ]]
prior=("$RUNNER_TEMP"/ba-ragdollified.*)
compat=$(bash provider-trial/fetch.sh)
[[ "${compat%/*}" == "$RUNNER_TEMP" && ${compat##*/} =~ ^ba-ragdollified\.[a-zA-Z0-9]{8}$ ]]
[[ -d "$compat" && ! -L "$compat" && $(realpath -e -- "$compat") == "$compat" ]]
for old in "${prior[@]}"; do [[ "$compat" != "$old" ]]; done
files=("$compat"/*)
[[ ${#files[@]} == 4 ]]
for name in tacz.jar ragdollified.jar version.json provider.toml; do
  [[ -f "$compat/$name" && ! -L "$compat/$name" ]]
done
(
  cd "$compat"
  echo 'b7e1ce718ae38d62fa20d50708038265128350c1f9b363c21ca084613c8d6ce1  tacz.jar' | sha256sum -c -
  echo '0b9ac416822eb4e6386f07220d94f69357168555813249b487dea995668bbb0d3af940c21d168bd6e65f6b2e433f5c9bbf2817d0d08819cc5e27c854b6066608  ragdollified.jar' | sha512sum -c -
)
export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/enemy-labels-$role"
mkdir -p "$PWD/evidence"
mkdir "$out" "$out/frames" "$BA_CLIENT_HOME/frames"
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
printf 'BA_LABEL_JOB role=%s sha=%s run=%s attempt=%s\n' "$role" "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" > "$out/steps.log"
rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --console=plain --max-workers=2 -PbaClientSmoke "-PcompatDir=$compat" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {print substr($0,index($0,"BA_CLIENT ")); fflush()}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  /\/(ERROR|FATAL)\]/ {errors++}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+: error:/) {if (count++ < 15) print substr($0,RSTART)}
  END {printf "BA_LABEL_LAUNCH oom=%d errors=%d\n", oom,errors}
' | tee -a "$out/steps.log" || rc=$?

# Keep partial originals before evaluating the client, never copy the world or raw log.
for frame in "$BA_CLIENT_HOME"/frames/*.png; do
  [[ -f "$frame" && ! -L "$frame" ]] || exit 1
  name=${frame##*/}
  if [[ "$name" == "$role"-*.png ]]; then
    cp -- "$frame" "$out/frames/"
  else
    mkdir -p "$out/navigation"
    cp -- "$frame" "$out/navigation/"
  fi
done
frames=("$out"/frames/*.png)
printf 'BA_LABEL_EXIT role=%s code=%d frames=%d\n' "$role" "$rc" "${#frames[@]}" | tee -a "$out/steps.log"
(( rc == 0 && ${#frames[@]} <= 180 ))
[[ $(grep -Ec '^BA_CLIENT LABELS START .* gait=false skins=false tacz=true activeragdoll=false ragdollified=true$' "$out/steps.log") -eq 1 ]]
grep -Fxq 'BA_LABEL_LAUNCH oom=0 errors=0' "$out/steps.log"
if grep -Eq '^BA_CLIENT (FAIL|PACING|MATCH_PAUSE|GAIT|CROSS|CONTROL|CAPACITY|SQUAD|MOVEMENT|COMBAT_OBS|ISOLATED) |^BA_CLIENT LABELS CLEANUP_FAILED' "$out/steps.log"; then
  exit 1
fi
# A real death is required only on the two playing sides. The observer records 10 images per passage.
awk -v role="$role" -v count="${#frames[@]}" '
  BEGIN {playing=role!="SPECTATE"}
  /^BA_CLIENT DEATH / {deaths++}
  /^BA_CLIENT LABELS START / {first=NR; starts++; if ($4!="role=" role) bad=1}
  /^BA_CLIENT LABELS FRAME / {
    if ($4!="role=" role || $6 !~ /^file=/ || seen[$6]++) bad=1
    frames++
    if ($7=="tag=DEATH") screens++
    if ($7 ~ /^tag=RETURN-/) returns++
    if ($7 ~ /^tag=L[12]-/) passages++
    last=NR
  }
  /^BA_CLIENT LABELS RETURN_VERIFIED / {verified++}
  /^BA_CLIENT LABELS OBSERVED / {
    if ($0!="BA_CLIENT LABELS OBSERVED role=" role " accepted=" (playing ? 12 : 6) " files=" count " visualReview=pending") bad=1
    observed=NR; summaries++
  }
  /^BA_CLIENT LABELS CLOSED / {
    if ($0!="BA_CLIENT LABELS CLOSED role=" role " verified=true complete=true") bad=1
    closed=NR; closes++
  }
  /^BA_CLIENT LABELS SERVER_STOPPED / {stopped=NR; stops++; if ($4!="role=" role) bad=1}
  END {exit !(!bad && starts==1 && summaries==1 && closes==1 && stops==1 && frames==count &&
       deaths==playing && screens==playing && verified==playing && (playing ? returns>0 : count==10) &&
       passages==(playing ? 20 : 10) && first<last && last<observed && observed<closed && closed<stopped)}
' "$out/steps.log"
# Lead independently validates every serial, actor, ray and file before visual review.
for frame in "${frames[@]}"; do
  [[ -s "$frame" && ${frame##*/} =~ ^$role-[1-9][0-9]*-[A-Z0-9-]+\.png$ ]]
  [[ $(grep -Fc " file=${frame##*/} tag=" "$out/steps.log") == 1 ]]
done
