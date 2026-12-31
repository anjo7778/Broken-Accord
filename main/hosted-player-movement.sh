#!/usr/bin/env bash
# One isolated integrated client. Lead prepares compat before invoking this script.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
profile=${BA_PLAYER_MOVEMENT:?expected base or movement}
[[ "$profile" == base || "$profile" == movement ]]
compat="${RUNNER_TEMP:?}/compat"
[[ -d "$compat" && ! -L "$compat" ]]
expected=(tacz.jar gore.jar)
if [[ "$profile" == movement ]]; then expected+=(movement.jar playeranimator.jar); fi
shopt -s nullglob dotglob
jars=("$compat"/*.jar)
[[ ${#jars[@]} == ${#expected[@]} ]]
for name in "${expected[@]}"; do
  [[ -f "$compat/$name" && -s "$compat/$name" && ! -L "$compat/$name" ]]
done

export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CROSSING_RESPAWN BA_GAIT BA_GAIT_LOADOUT BA_CAPACITY \
  BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY BA_DEADLINE_MODE
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/player-movement-$profile"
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
  END {printf "BA_MOVEMENT_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?

# Keep original observations even on a failed input, rejected deployment or timeout.
for frame in "$BA_CLIENT_HOME"/frames/*.png; do
  [[ -f "$frame" && ! -L "$frame" ]]
  cp -- "$frame" "$out/frames/"
done
printf 'BA_MOVEMENT_EXIT profile=%s code=%d\n' "$profile" "$rc" | tee -a "$out/steps.log"
if (( rc != 0 )) || grep -Eq '^BA_CLIENT (FAIL|DEATH|GAIT|CONTROL|CROSS|CAPACITY|SQUAD|COMBAT_OBS|ISOLATED) ' "$out/steps.log"; then
  echo "::error::Movement launch or client failed ($profile, exit $rc)"
  exit 1
fi
grep -Fxq 'BA_MOVEMENT_LAUNCH oom=0' "$out/steps.log"
# Lead's separate reader binds every original PNG to the same job and OBSERVED count.
awk -v p="$profile" '
  /^BA_CLIENT MOVEMENT ACTIVE / {
    if ($0 != "BA_CLIENT MOVEMENT ACTIVE profile=" p " role=NATO slots=2 bots=1 tickets=30 seconds=120 survival=true") bad=1
    a=NR; active++
  }
  /^BA_CLIENT MOVEMENT ISSUE / {
    if ($0 !~ / match=1 role=NATO survival=true bots=1 gun=tacz:m4a1 slot=[0-9]+ rounds=30 reserve=30$/) bad=1
    issue=NR; issues++
  }
  /^BA_CLIENT MOVEMENT BULLET / {bullet=NR; shots++}
  /^BA_CLIENT MOVEMENT FRAME / {if (!a || b) bad=1; frames++}
  /^BA_CLIENT MOVEMENT OBSERVED / {
    if ($0 != "BA_CLIENT MOVEMENT OBSERVED profile=" p " frames=" frames " walk=true sprint=true crouch=true aim=true bullets=1 rounds=29 reserve=30 released=true restored=true visual=REVIEW_REQUIRED") bad=1
    b=NR; observed++
  }
  /^BA_CLIENT SUMMARY / {c=NR; summaries++}
  /^BA_CLIENT MOVEMENT END / {
    if ($0 != "BA_CLIENT MOVEMENT END profile=" p " cleaned=true") bad=1
    d=NR; ended++
  }
  /^BA_CLIENT MOVEMENT SERVER_STOPPED / {
    if ($0 != "BA_CLIENT MOVEMENT SERVER_STOPPED profile=" p " playerDeath=false") bad=1
    e=NR; stopped++
  }
  END {exit !(!bad && frames>0 && active==1 && observed==1 && summaries==1 && ended==1 && stopped==1 &&
               issues==1 && shots==1 && a<issue && issue<bullet && bullet<b && b<c && c<d && d<e)}
' "$out/steps.log"
