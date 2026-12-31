#!/usr/bin/env bash
# Invoke once per faction/profile from repository root. Lead runs ci/mods.sh first for mods only.
set -euo pipefail
[[ $# == 1 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
role=${BA_MATCH_PAUSE:?expected NATO or EDC}
[[ "$role" == NATO || "$role" == EDC ]]
profile=$1
[[ "$profile" == standalone || "$profile" == mods ]]
export BA_MATCH_PAUSE_PROFILE="$profile"
shopt -s nullglob dotglob
args=(-PbaClientSmoke)
if [[ "$profile" == mods ]]; then
  compat="${RUNNER_TEMP:?}/compat"
  [[ -d "$compat" && ! -L "$compat" ]]
  jars=("$compat"/*.jar)
  [[ ${#jars[@]} == 2 ]]
  for name in tacz.jar gore.jar; do
    [[ -f "$compat/$name" && -s "$compat/$name" && ! -L "$compat/$name" ]]
  done
  args+=("-PcompatDir=$compat")
fi

export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CROSSING_RESPAWN BA_GAIT BA_GAIT_LOADOUT BA_CAPACITY \
  BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY BA_DEADLINE_MODE BA_PLAYER_MOVEMENT BA_PLAYER_PACING
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/match-pause-$profile-$role"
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

rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --console=plain --max-workers=2 "${args[@]}" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {print substr($0, index($0, "BA_CLIENT ")); fflush()}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_MATCH_PAUSE_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?

# Preserve partial evidence. Never collect the demo, settings, or raw launch log.
frames=()
for tag in ACTIVE PAUSED RESUMED; do
  name="$role-$tag.png"
  frames+=("$out/frames/$name")
  if [[ -f "$BA_CLIENT_HOME/frames/$name" && ! -L "$BA_CLIENT_HOME/frames/$name" ]]; then
    cp -- "$BA_CLIENT_HOME/frames/$name" "$out/frames/"
  fi
done
printf 'BA_MATCH_PAUSE_EXIT profile=%s role=%s code=%d\n' "$profile" "$role" "$rc" | tee -a "$out/steps.log"
if (( rc != 0 )) || grep -Eq '^BA_CLIENT (FAIL|DEATH|PACING|GAIT|CONTROL|CROSS|CAPACITY|SQUAD|MOVEMENT|COMBAT_OBS|ISOLATED) ' "$out/steps.log"; then
  echo "::error::Match pause client failed ($profile $role, exit $rc)"
  exit 1
fi
grep -Fxq 'BA_MATCH_PAUSE_LAUNCH oom=0' "$out/steps.log"
all=("$BA_CLIENT_HOME"/frames/*.png)
[[ ${#all[@]} == 3 ]]
for frame in "${frames[@]}"; do [[ -s "$frame" ]]; done
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --deployment "${frames[@]}"

# The observer and Lead's independent reader check the full trace and timing.
awk -v role="$role" '
  BEGIN {split("ACTIVE PAUSED RESUMED", tags)}
  /^BA_CLIENT MATCH_PAUSE / {
    if ($4 != "role=" role) bad=1
    if ($3 == "START") {start=NR; starts++}
    if ($3 == "HUD") {hud=NR; hudtag=$5; huds++}
    if ($3 == "FRAME") {
      tag=tags[++frames]
      paused=(tag=="PAUSED" ? "true" : "false")
      screen=(tag=="PAUSED" ? "PauseScreen" : "world")
      if (frames>3 || !(prev<hud && hud<NR) || hudtag!="tag=" tag ||
          $0!="BA_CLIENT MATCH_PAUSE FRAME role=" role " tag=" tag " file=" role "-" tag ".png screen=" screen " paused=" paused " serverPaused=" paused) bad=1
      if (frames==1) first=hud
      prev=NR
    }
    if ($3 == "STOP") {
      if ($0!="BA_CLIENT MATCH_PAUSE STOP role=" role " stage=SETUP match=1") bad=1
      stop=NR; stops++
    }
    if ($3 == "END") {
      if (!/ complete=true( |$)/ || !/ cleaned=true( |$)/ || !/ summaryMatches=true( |$)/) bad=1
      ended=NR; ends++
    }
    if ($3 == "CLOSED") {
      if ($0!="BA_CLIENT MATCH_PAUSE CLOSED role=" role " frames=3 inputsReleased=true") bad=1
      closeAt=NR; closes++
    }
    if ($3 == "SERVER_STOPPED") {shutdown=NR; shutdowns++}
  }
  END {exit !(!bad && starts==1 && huds==3 && frames==3 && stops==1 && ends==1 && closes==1 && shutdowns==1 &&
       start<first && prev<stop && stop<ended && ended<closeAt && closeAt<shutdown)}
' "$out/steps.log"
