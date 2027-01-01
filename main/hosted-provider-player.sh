#!/usr/bin/env bash
# One fresh first-person viewer. Never stage the two external physics providers together.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${BA_RAGDOLLIFIED:-} == true ]]
[[ ! -v BA_FIELD_GEAR || "$BA_FIELD_GEAR" == observe ]]
viewer=${1:?expected NATO or EDC}
case "$viewer" in
  NATO) subject=EDC ;;
  EDC) subject=NATO ;;
  *) exit 2 ;;
esac
unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CAPACITY BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY
unset BA_MATCH_PAUSE BA_PLAYER_PACING BA_DEADLINE_MODE BA_PLAYER_MOVEMENT BA_ENEMY_LABELS
export BA_PROVIDER_VIEWER="$viewer" BA_GAIT_SUBJECT="$subject" BA_GAIT_LOADOUT=ragdollified
export BA_CLIENT_HOME BA_GAIT=true BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/field-$viewer"
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames"
compat=$(bash provider-trial/fetch.sh)
jars=("$compat"/*.jar)
[[ "$compat" == "$RUNNER_TEMP"/ba-ragdollified.* && ${#jars[@]} == 2 ]]
[[ -f "$compat/tacz.jar" && -f "$compat/ragdollified.jar" ]]
args=(-PbaClientSmoke "-PcompatDir=$compat")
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
  END {printf "BA_FIELD_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/field-*.png)
if (( ${#frames[@]} )); then
  cp "${frames[@]}" "$out/"
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FieldReview.java "$out"
fi
if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|GAIT START|FIELD (ABORT|VIEW_FAIL)) ' "$out/steps.log"; then
  echo "::error::Provider player view failed ($viewer, exit $rc)"
  exit 1
fi
grep -Fxq 'BA_FIELD_LAUNCH oom=0' "$out/steps.log"
grep -Fxq 'BA_CLIENT GAIT PASS mods=true cleaned=true ragdoll=false' "$out/steps.log"
for marker in START LANE OUTGOING DEATH CREDIT RETURN STOP PASS; do
  [[ $(grep -Fc "BA_CLIENT FIELD $marker " "$out/steps.log") == 1 ]]
done
grep -Fq "BA_CLIENT FIELD START viewer=$viewer victim=$subject " "$out/steps.log"
if [[ ${BA_FIELD_GEAR:-} == observe ]]; then
  [[ $(grep -c '^BA_CLIENT GEAR DEATH ' "$out/steps.log") == 1 ]]
  grep -Eq '^BA_CLIENT GEAR FRAME .*present=true live=true .*pre=[1-9]' "$out/steps.log"
  grep -Eq '^BA_CLIENT GEAR FRAME .*present=true live=false ' "$out/steps.log"
  grep -Eq '^BA_CLIENT GEAR FRAME .*present=false live=false ' "$out/steps.log"
  if [[ ${BA_FIELD_RENDERER:-} == vanilla ]]; then
    grep -Eq '^BA_CLIENT GEAR FRAME .*live=true .*renderer=net\.minecraft\.client\.renderer\.entity\.PillagerRenderer pre=[1-9].*post=[1-9]' "$out/steps.log"
    if grep -Eq '^BA_CLIENT GEAR FRAME .*(RiflemanRenderer| (vanilla|setup|posed|restored|hands)=[1-9])' "$out/steps.log"; then
      echo "::error::Unexpected custom renderer in field control"
      exit 1
    fi
  fi
fi
grep -Fq 'direct=EntityKineticBullet ' "$out/steps.log"
grep -Fq 'ownerMatch=true canceled=false owned=true events=1' "$out/steps.log"
grep -Fq "BA_CLIENT FIELD PASS viewer=$viewer frames=${#frames[@]} " "$out/steps.log"
[[ ${#frames[@]} -eq $(grep -c '^BA_CLIENT FIELD FRAME ' "$out/steps.log") ]]
