#!/usr/bin/env bash
# Run from the repository root, one disposable GitHub-hosted Ubuntu job per variant.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && -n "${RUNNER_TEMP:-}" ]]
[[ "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${GITHUB_REPOSITORY:-}" == anjo7778/Broken-Accord ]]
[[ "${GITHUB_REF:-}" == refs/heads/test/client-menus-v05-c2ce3fa-nato1 && "${GITHUB_EVENT_NAME:-}" == push ]]
[[ $# == 1 && -z "${BA_LOADOUT_BOW+x}" && -z "${BA_LOADOUT_RIFLE+x}" ]]
export BA_QUICK_ONLY=true
variant=${1:?expected standalone or mods}
args=()
case "$variant" in
  standalone) compat=false ;;
  mods)
    compat=true
    bash ci/mods.sh
    args+=("-PcompatDir=$RUNNER_TEMP/compat")
    ;;
  *) exit 2 ;;
esac
export BA_CLIENT_HOME BA_ISOLATED_SCENE=false BA_QUICK_TRIAL=true
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-quick-XXXXXXXX")
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
output="$PWD/evidence/client-$variant"
mkdir -p "$BA_CLIENT_HOME/frames" "$PWD/evidence"
mkdir "$output"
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
    --max-workers=2 -PbaClientSmoke "${args[@]}" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '/BA_CLIENT / { print; fflush() }' | tee "$output/steps.log" || rc=$?
# Publish only the driver trace and its own frames, never the save, downloaded mods or raw launcher log.
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$output/"; fi
# Classify the same severity records as the packaged job, even on otherwise
# successful smoke runs. Do not infer a packaged pass from these diagnostics.
python3 -B - "$BA_CLIENT_HOME/launch.log" <<'PY'
from integration.client_failure import soak_errors
from pathlib import Path
import sys

with Path(sys.argv[1]).open(errors="replace") as stream:
    rows = soak_errors(stream)
print(f"BA_LAUNCH_DIAGNOSTICS reported={len(rows)} limit=12")
for row in rows:
    # The classifier's clock is specific to packaged jobs. Only the fixed tags apply here.
    print("BA_LAUNCH_ERROR hints=" + row.partition(" hints=")[2])
PY
[[ "$rc" == 0 ]] || exit 1
if grep -Eq 'BA_CLIENT (FAIL |PASS |WALK PASS |RAGDOLL |PLAYER begin |SUMMARY )' "$output/steps.log"; then exit 1; fi
[[ $(grep -Fc "BA_CLIENT QUICK_ONLY custom=1 deployment=none stopped=true" "$output/steps.log") == 1 ]]
[[ $(grep -Fc "BA_CLIENT QUICK_ONLY PASS compat=$compat ordinary=false" "$output/steps.log") == 1 ]]
[[ $(grep -Fc 'BA_CLIENT QUICK empty=blocked customSaves=1' "$output/steps.log") == 1 ]]
trace="$output/steps.log"
for action in NATO EDC SPECTATE LEAVE; do
  [[ $(grep -Fc "BA_CLIENT QUICK denied=$action unchanged=true" "$trace") == 1 ]]
done
[[ $(grep -Fc 'BA_CLIENT QUICK empty=blocked ' "$trace") == 1 ]]
[[ $(grep -Fc 'BA_CLIENT QUICK direct=0 input=enter' "$trace") == 1 ]]
for input in enter mouse; do
  [[ $(grep -Fc "BA_CLIENT QUICK repeat=$input blocked=true" "$trace") == 1 ]]
done
pages=(enter mouse escapepreview backpreview)
cycles=(1)
if [[ "$variant" == mods ]]; then
  pages+=(firstpreview firstconfirm firsthud result nextpreview nextconfirm nexthud death rejoined freshpreview freshconfirm freshhud)
  cycles+=(2 4)
  [[ $(grep -Fc 'BA_CLIENT QUICK PASS maps=1 worlds=5 cancel=2 writes=3 results=1 stops=2 frames=16 priorLevelData=unchanged' "$trace") == 1 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK preview=' "$trace") == 5 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK direct=' "$trace") == 4 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK emptyNext=blocked ' "$trace") == 1 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK active=' "$trace") == 3 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK active=NATO kit=tacz:hk416d pendingEscape=blocked slots=2 tickets=300 seconds=120 defender=EDC unlimited=true' "$trace") == 3 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK finished=NATO ' "$trace") == 3 ]]
  [[ $(grep -Fc 'BA_CLIENT LOADOUT ' "$trace") == 3 ]]
  for cycle in 2 3 4; do
    [[ $(grep -Ec "BA_CLIENT LOADOUT rifle=HK416D role=NATO cycle=$cycle issued=tacz:hk416d magazine=29 chamber=1 reserve=tacz:556x45 count=30 client=true server=true natoM4=[1-8] edcAK=[1-8][[:space:]]*$" "$trace") == 1 ]]
  done
  [[ $(grep -Ec 'BA_CLIENT QUICK replacement=NATO gun=tacz:hk416d tickets=[0-9]+ client=true server=true[[:space:]]*$' "$trace") == 1 ]]
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts \
    "$output/access-1280x720-g2-loadoutdraft.png" "$output/access-1280x720-g2-loadoutsaved.png"
  expected_frames=18
else
  [[ $(grep -Fc 'BA_CLIENT QUICK EMPTY PASS worlds=2 cancel=2 writes=0 frames=4 priorLevelData=unchanged' "$trace") == 1 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK preview=' "$trace") == 2 ]]
  [[ $(grep -Fc 'BA_CLIENT QUICK direct=' "$trace") == 2 ]]
  if grep -Eq 'BA_CLIENT (QUICK active=|LOADOUT )' "$trace"; then exit 1; fi
  expected_frames=4
fi
for cycle in "${cycles[@]}"; do
  [[ $(grep -Fc "BA_CLIENT QUICK direct=$cycle input=mouse" "$trace") == 1 ]]
done
quick=()
for page in "${pages[@]}"; do
  quick+=("$output/access-1280x720-g2-quick$page.png")
done
for frame in "${quick[@]}"; do [[ -s "$frame" ]] || exit 1; done
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${quick[@]}"
[[ ${#frames[@]} == "$expected_frames" ]] || { echo "::error::Unexpected frame count for $variant"; exit 1; }
echo "Focused Quick Play $variant completed with ${#frames[@]} frames. Ordinary smoke separate." >> "$GITHUB_STEP_SUMMARY"
