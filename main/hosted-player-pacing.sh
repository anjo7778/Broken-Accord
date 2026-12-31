#!/usr/bin/env bash
# One isolated integrated client. Lead prepares compat before invoking this script.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
role=${BA_PLAYER_PACING:?expected NATO or EDC}
[[ "$role" == NATO || "$role" == EDC ]]
compat="${RUNNER_TEMP:?}/compat"
[[ -d "$compat" && ! -L "$compat" ]]
expected=(tacz.jar gore.jar)
shopt -s nullglob dotglob
jars=("$compat"/*.jar)
[[ ${#jars[@]} == ${#expected[@]} ]]
for name in "${expected[@]}"; do
  [[ -f "$compat/$name" && -s "$compat/$name" && ! -L "$compat/$name" ]]
done

export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CROSSING_RESPAWN BA_GAIT BA_GAIT_LOADOUT BA_CAPACITY \
  BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY BA_DEADLINE_MODE BA_PLAYER_MOVEMENT
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/player-pacing-$role"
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
    --console=plain --max-workers=2 -PbaClientSmoke "-PcompatDir=$compat" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {print substr($0, index($0, "BA_CLIENT ")); fflush()}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_PACING_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?

# Keep original observations even on a failed input, rejected deployment or timeout.
for frame in "$BA_CLIENT_HOME"/frames/*.png; do
  [[ -f "$frame" && ! -L "$frame" ]]
  cp -- "$frame" "$out/frames/"
done
printf 'BA_PACING_EXIT role=%s code=%d\n' "$role" "$rc" | tee -a "$out/steps.log"
frames=("$out/frames/$role-INITIAL.png" "$out/frames/$role-DEATH.png" "$out/frames/$role-CONTROL.png")
guidance="$out/frames/$role-GUIDANCE.png"
if [[ -s "$guidance" && -s ${frames[0]} && -s ${frames[1]} && -s ${frames[2]} ]]; then
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --pacing "${frames[@]}" "$guidance"
elif [[ -s ${frames[0]} && -s ${frames[1]} && -s ${frames[2]} ]]; then
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --deployment "${frames[@]}"
fi
if (( rc != 0 )) || grep -Eq '^BA_CLIENT (FAIL|GAIT|CONTROL|CROSS|CAPACITY|SQUAD|MOVEMENT|COMBAT_OBS|ISOLATED) ' "$out/steps.log"; then
  echo "::error::Player pacing client failed ($role, exit $rc)"
  exit 1
fi
grep -Fxq 'BA_PACING_LAUNCH oom=0' "$out/steps.log"
all=("$out"/frames/*.png)
[[ ${#all[@]} == 4 && -s "$guidance" ]]
for frame in "${frames[@]}"; do [[ -s "$frame" ]]; done

# Leave timing, life identity and safety checks in the connected scenario.
# Require one observed match, the real death, complete evidence and an orderly shutdown.
awk -v role="$role" '
  function ours() {return index(" " $0 " ", " role=" role " ") > 0}
  /^BA_CLIENT PACING START / {if (!ours()) bad=1; a=NR; starts++}
  /^BA_CLIENT PACING EVENT / {events++}
  /^BA_CLIENT DEATH / {deaths++}
  /^BA_CLIENT PACING HUD_RENDER / {
    if (!ours() || $5 !~ /^control=[1-9][0-9]*$/ || $6 !~ /^guidance=[1-9][0-9]*$/ || $7 != "sameBody=true") bad=1
    if (substr($5,9)+0 >= substr($6,10)+0) bad=1
    render=NR; renders++
  }
  /^BA_CLIENT PACING FRAME / {
    if (!ours()) bad=1
    if (/ tag=INITIAL /) initial=NR
    if (/ tag=DEATH /) death=NR
    if (/ tag=CONTROL /) control=NR
    if (/ tag=GUIDANCE /) {
      if ($0!="BA_CLIENT PACING FRAME role=" role " tag=GUIDANCE file=" role "-GUIDANCE.png screen=world paused=false") bad=1
      guidance=NR
    }
    frames++
  }
  /^BA_CLIENT PACING RESULT / {if (!ours()) bad=1; b=NR; results++}
  /^BA_CLIENT PACING STOP / {if (!ours()) bad=1; c=NR; stops++}
  /^BA_CLIENT PACING END / {
    if (!ours() || !/ complete=true( |$)/ || !/ cleaned=true( |$)/) bad=1
    d=NR; ends++
  }
  /^BA_CLIENT PACING CLOSED / {
    if ($0!="BA_CLIENT PACING CLOSED role=" role " frames=4 inputsReleased=true") bad=1
    e=NR; closed++
  }
  /^BA_CLIENT PACING SERVER_STOPPED / {if (!ours()) bad=1; f=NR; shutdowns++}
  END {exit !(!bad && starts==1 && events>0 && deaths>0 && frames==4 && renders==1 && results==1 && stops==1 &&
    ends==1 && closed==1 && shutdowns==1 && a<initial && initial<death && death<control && control<render &&
    render<guidance && guidance<c &&
    a<b && b<d && c<d && d<e && e<f)}
' "$out/steps.log"
