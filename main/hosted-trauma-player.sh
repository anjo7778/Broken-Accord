#!/usr/bin/env bash
# Run on a clean GitHub runner after rebuilding the matching two first-party jars.
# Arguments: viewer side, companion setting, same-attempt trauma-build.json.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${BA_RAGDOLLIFIED:-} == true ]]
[[ $# == 3 && ${GITHUB_EVENT_NAME:-} == push && ${GITHUB_REF:-} == refs/heads/integration/next ]]
[[ ${GITHUB_REPOSITORY:-} == anjo7778/Broken-Accord && ${GITHUB_SHA:-} =~ ^[0-9a-f]{40}$ ]]
[[ ! -v BA_FIELD_GEAR && ! -v BA_SOLDIER_SKINS && ! -v BA_SOLDIER_DETAIL ]]
viewer=$1
export BA_TRAUMA_CASE="$2" BA_TRAUMA_TRACE=true
case "$BA_TRAUMA_CASE" in
  off) enabled=false ;;
  on) enabled=true ;;
  *) exit 2 ;;
esac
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
out="$PWD/evidence/trauma-$viewer-$BA_TRAUMA_CASE"
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames" "$BA_CLIENT_HOME/config"
python3 -B - "$3" > "$out/profile.log" <<'PY'
import hashlib, json, os, sys
from pathlib import Path

report = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
keys = ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")
if any(report.get(k) != os.environ[k] for k in keys):
    raise SystemExit("Wrong build report identity")
print("BA_TRAUMA_RUN", *(k + "=" + os.environ[k] for k in keys),
      "viewer=" + os.environ["BA_PROVIDER_VIEWER"], "case=" + os.environ["BA_TRAUMA_CASE"])
for jar in (Path("main/build/libs/brokenaccord-0.1.0.jar"),
            Path("trauma/build/libs/brokenaccord_trauma-0.1.0.jar")):
    if not jar.is_file() or jar.is_symlink():
        raise SystemExit("Missing ordinary or companion build")
    sha = hashlib.sha256(jar.read_bytes()).hexdigest()
    if report["sha256"][jar.name] != sha:
        raise SystemExit("Rebuilt jar differs from the same-attempt report")
    print("BA_TRAUMA_JAR", jar.name, sha)
PY
cat > "$BA_CLIENT_HOME/config/brokenaccord_trauma-client.toml" <<CONFIG
enabled = $enabled
intensity = 8
lifetime = 12
perTick = 24
perSecond = 96
maxActive = 96
CONFIG
cp "$BA_CLIENT_HOME/config/brokenaccord_trauma-client.toml" "$out/initial.toml"
compat=$(bash provider-trial/fetch.sh)
jars=("$compat"/*.jar)
[[ "$compat" == "$RUNNER_TEMP"/ba-ragdollified.* && ${#jars[@]} == 2 ]]
[[ -f "$compat/tacz.jar" && -f "$compat/ragdollified.jar" ]]
args=(-PbaClientSmoke -PbaTraumaField "-PcompatDir=$compat")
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
  echo "::error::Trauma field view failed ($viewer, exit $rc)"
  exit 1
fi
grep -Fxq 'BA_FIELD_LAUNCH oom=0' "$out/steps.log"
grep -Fxq 'BA_CLIENT GAIT PASS mods=true cleaned=true ragdoll=false' "$out/steps.log"
for marker in START LANE OUTGOING DEATH CREDIT RETURN STOP PASS; do
  [[ $(grep -Fc "BA_CLIENT FIELD $marker " "$out/steps.log") == 1 ]]
done
grep -Fq "BA_CLIENT FIELD START viewer=$viewer victim=$subject " "$out/steps.log"
grep -Fq 'direct=EntityKineticBullet ' "$out/steps.log"
grep -Fq 'ownerMatch=true canceled=false owned=true events=1' "$out/steps.log"
grep -Fq "BA_CLIENT FIELD PASS viewer=$viewer frames=${#frames[@]} " "$out/steps.log"
[[ ${#frames[@]} -eq $(grep -c '^BA_CLIENT FIELD FRAME ' "$out/steps.log") ]]
grep -Eq '^BA_CLIENT FIELD START .* gore=false trauma=true performance=false$' "$out/steps.log"
for marker in LANE LETHAL OBSERVER_PASS; do
  [[ $(grep -Fc "BA_CLIENT TRAUMA $marker " "$out/steps.log") == 1 ]]
done
grep -Eq "^BA_CLIENT TRAUMA OBSERVER_PASS match=[0-9]+ enabled=$enabled .* frames=${#frames[@]} visual=review$" "$out/steps.log"
grep -Fq 'BA_CLIENT TRAUMA OBSERVED ' "$out/steps.log"
grep -Fq 'BA_CLIENT TRAUMA TRACE ' "$out/steps.log"
cp "$BA_CLIENT_HOME/config/brokenaccord_trauma-client.toml" "$out/final.toml"
