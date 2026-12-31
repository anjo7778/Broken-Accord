#!/usr/bin/env bash
# One fresh single-player client per loadout on GitHub Actions.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected gait profile}
subject=EDC
unset BA_GAIT_SUBJECT
case "$variant" in
  standalone|rifle|mods|fresh)
    [[ "${BA_RAGDOLLIFIED:-false}" == false ]]
    export BA_GAIT_LOADOUT="$variant" ;;
  ragdollified-nato|ragdollified-edc)
    [[ "${BA_RAGDOLLIFIED:-}" == true ]]
    [[ "$variant" != ragdollified-nato ]] || subject=NATO
    export BA_GAIT_LOADOUT=ragdollified BA_GAIT_SUBJECT="$subject" ;;
  *) exit 2 ;;
esac
export BA_CLIENT_HOME BA_GAIT=true BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CAPACITY BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/gait-$variant"
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames"
args=(-PbaClientSmoke)
mods=false
ragdoll=false
if [[ "$BA_GAIT_LOADOUT" == ragdollified ]]; then
  mods=true
  compat=$(bash provider-trial/fetch.sh)
  jars=("$compat"/*.jar)
  [[ "$compat" == "$RUNNER_TEMP"/ba-ragdollified.* && ${#jars[@]} == 2 ]]
  [[ -f "$compat/tacz.jar" && -f "$compat/ragdollified.jar" ]]
  args+=("-PcompatDir=$compat")
elif [[ "$variant" != standalone ]]; then
  mods=true
  bash ci/mods.sh
  compat="$RUNNER_TEMP/compat"
  if [[ "$variant" == rifle ]]; then
    mkdir "$BA_CLIENT_HOME/only-tacz"
    cp "$compat/tacz.jar" "$BA_CLIENT_HOME/only-tacz/"
    compat="$BA_CLIENT_HOME/only-tacz"
  else
    ragdoll=true
  fi
  args+=("-PcompatDir=$compat")
fi
# The diagnostic changes only a newly created GitHub client's animation preference.
# Never edit a pre-existing config or include it in the evidence archive.
if [[ "$variant" == fresh ]]; then
  mkdir "$BA_CLIENT_HOME/config"
  ( set -o noclobber
    printf '%s\n' 'compat.freshAnimations=ALWAYS' > "$BA_CLIENT_HOME/config/activeragdoll-gore.properties"
  )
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
if [[ "$variant" == fresh ]]; then
  for point in start stop; do
    grep -Fxq "BA_CLIENT GAIT CONFIG phase=$point variant=fresh stored=always enabled=true physics=true pillager=true" "$out/steps.log"
  done
fi
# In the TaCZ-only profile, the normal menu must tolerate absent ragdoll support
# before we can start the soldier scene. A loaded rifle alone is insufficient.
if [[ "$variant" == rifle ]]; then
  awk '
    /^BA_CLIENT step=SETUP run=0$/ {setup=NR; setups++}
    /^BA_CLIENT step=ISOLATED_SWITCH run=0$/ {leave=NR; exits++}
    /^BA_CLIENT GAIT START mods=true .* side=EDC ragdoll=false$/ {start=NR; starts++}
    END {exit !(setups==1 && exits==1 && starts==1 && setup<leave && leave<start)}
  ' "$out/steps.log"
fi
if [[ "$BA_GAIT_LOADOUT" == ragdollified ]]; then
  opponent=NATO
  tickets=30
  if [[ "$subject" == NATO ]]; then opponent=EDC; tickets=29; fi
  grep -Eq "^BA_CLIENT PROVIDER START profile=ragdollified tacz=true gore=false trauma=false performance=false subject=$subject opponent=$opponent match=[1-9][0-9]* tickets=30$" "$out/steps.log"
  grep -Eq "^BA_CLIENT PROVIDER END match=[1-9][0-9]* subject=$subject events=1 owned=true kills=1 otherKills=0 deaths=1 tickets=$tickets replacements=0 tick=[1-9][0-9]*$" "$out/steps.log"
  [[ ${#frames[@]} -eq $(grep -c '^BA_CLIENT PROVIDER FRAME ' "$out/steps.log") ]]
fi
grep -Eq "^BA_CLIENT GAIT START mods=$mods .* side=$subject ragdoll=$ragdoll$" "$out/steps.log"
grep -Fxq "BA_CLIENT GAIT PASS mods=$mods cleaned=true ragdoll=$ragdoll" "$out/steps.log"
for marker in 'START ' 'OUTGOING age=' 'CASUALTY returning=true kills=1 deaths=1 ' 'CONTROL added=true ' 'STOP shots=' 'PASS '; do
  [[ $(grep -Fc "BA_CLIENT GAIT $marker" "$out/steps.log") == 1 ]]
done
[[ ${#frames[@]} -eq $(grep -c '^BA_CLIENT RIFLE_VIEW ' "$out/steps.log") ]]
grep -Fxq "BA_CLIENT RIFLE_CHECK PASS frames=${#frames[@]} restored=true" "$out/steps.log"
for phase in NATO REDUCED WALK SPRINT CROUCH FIRE DEATH VANILLA; do
  [[ $(grep -Fc "BA_CLIENT RIFLE_CHECK phase=$phase " "$out/steps.log") == 1 ]]
  [[ $(grep -Fc "BA_CLIENT GAIT RESULT phase=$phase " "$out/steps.log") == 1 ]]
done
[[ ${#frames[@]} -eq $(grep -c '^BA_CLIENT GAIT FRAME ' "$out/steps.log") ]]
