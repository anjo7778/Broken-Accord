#!/usr/bin/env bash
# Run from the repository root, one disposable GitHub-hosted Ubuntu job per variant.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && -n "${RUNNER_TEMP:-}" ]]
[[ "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${GITHUB_REPOSITORY:-}" == anjo7778/Broken-Accord ]]
[[ "${GITHUB_REF:-}" == refs/heads/test/client-menus-v05-c2ce3fa-r2-rifle-ak74m && "${GITHUB_EVENT_NAME:-}" == push ]]
[[ $# == 1 && -z "${BA_LOADOUT_BOW+x}" && -z "${BA_LOADOUT_RIFLE+x}" ]]
export BA_QUICK_ONLY=true
variant=${1:?expected standalone or mods}
if [[ "$variant" == mods ]]; then
  case "$GITHUB_REF" in
    *-rifle-mk18)   export BA_LOADOUT_RIFLE=MK18;   side=NATO; gun=tacz:mk18; rounds=tacz:556x45 ;;
    *-rifle-hk416d) export BA_LOADOUT_RIFLE=HK416D; side=NATO; gun=tacz:hk416d; rounds=tacz:556x45 ;;
    *-rifle-ak74m)  export BA_LOADOUT_RIFLE=AK74M;  side=EDC;  gun=tacz:ak74m; rounds=tacz:545x39 ;;
    *-rifle-ak12)   export BA_LOADOUT_RIFLE=AK12;   side=EDC;  gun=tacz:ak12; rounds=tacz:545x39 ;;
    *-edc-quick1)   export BA_LOADOUT_BOW=EDC ;;
    *) exit 2 ;;
  esac
fi
if [[ -n "${BA_LOADOUT_BOW+x}" ]]; then
  [[ "$variant" == mods && ( "$BA_LOADOUT_BOW" == NATO || "$BA_LOADOUT_BOW" == EDC ) ]] || exit 2
fi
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
quick=()
for page in enter mouse escapepreview backpreview watchpreview watchconfirm watchhud result natopreview natoconfirm natohud edcpreview edcconfirm edchud; do
  quick+=("$output/access-1280x720-g2-quick$page.png")
done
for frame in "${quick[@]}"; do [[ -s "$frame" ]] || exit 1; done
[[ $(grep -Fc 'BA_CLIENT QUICK PASS maps=1 worlds=5 cancel=2 writes=3 results=1 stops=2 frames=14 priorLevelData=unchanged' "$output/steps.log") == 1 ]]
[[ $(grep -Fc 'BA_CLIENT QUICK empty=blocked ' "$output/steps.log") == 1 ]]
[[ $(grep -Fc 'BA_CLIENT QUICK preview=' "$output/steps.log") == 5 ]]
[[ $(grep -Fc 'BA_CLIENT QUICK direct=' "$output/steps.log") == 4 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT QUICK direct=0 input=enter' "$output/steps.log") == 1 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT QUICK emptyNext=blocked ' "$output/steps.log") == 1 ]] || exit 1
for input in enter mouse; do
  [[ $(grep -Fc "BA_CLIENT QUICK repeat=$input blocked=true" "$output/steps.log") == 1 ]] || exit 1
done
for cycle in 1 2 4; do
  [[ $(grep -Fc "BA_CLIENT QUICK direct=$cycle input=mouse" "$output/steps.log") == 1 ]] || exit 1
done
for role in SPECTATE NATO EDC; do
  [[ $(grep -Fc "BA_CLIENT QUICK active=$role " "$output/steps.log") == 1 ]]
  [[ $(grep -Fc "BA_CLIENT QUICK finished=$role " "$output/steps.log") == 1 ]]
done
[[ $(grep -Fc 'pendingEscape=blocked' "$output/steps.log") == 3 ]]
echo "::group::Focused Quick Play"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${quick[@]}"
echo "::endgroup::"
expected_frames=14
if [[ -n "${BA_LOADOUT_BOW:-}" ]]; then
  [[ $(grep -Ec "BA_CLIENT LOADOUT bow=$BA_LOADOUT_BOW cancel=true resetEscape=true staleRejected=true issued=bow arrows=32 natoM4=[1-8] edcAK=[1-8][[:space:]]*$" "$output/steps.log") == 1 ]] ||
    { echo "::error::Missing intentional bow with concurrent riflemen"; exit 1; }
  [[ $(grep -Fc "BA_CLIENT QUICK active=$BA_LOADOUT_BOW kit=bow " "$output/steps.log") == 1 ]]
elif [[ -n "${BA_LOADOUT_RIFLE:-}" ]]; then
  [[ $(grep -Ec "BA_CLIENT LOADOUT rifle=$BA_LOADOUT_RIFLE role=$side cancel=true resetEscape=true staleRejected=true issued=$gun magazine=29 chamber=1 reserve=$rounds count=30 client=true server=true natoM4=[1-8] edcAK=[1-8][[:space:]]*$" "$output/steps.log") == 1 ]] ||
    { echo "::error::Missing selected rifle or matching automatic reserve"; exit 1; }
  [[ $(grep -Fc "BA_CLIENT QUICK active=$side kit=$gun " "$output/steps.log") == 1 ]]
  if [[ "$side" == NATO ]]; then
    [[ $(grep -Fc "BA_CLIENT QUICK active=EDC kit=tacz:ak47 " "$output/steps.log") == 1 ]]
  else
    [[ $(grep -Fc "BA_CLIENT QUICK active=NATO kit=tacz:m4a1 " "$output/steps.log") == 1 ]]
  fi
fi
if [[ "$variant" == mods ]]; then
  [[ $(grep -Fc 'BA_CLIENT LOADOUT ' "$output/steps.log") == 1 ]]
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts \
    "$output/access-1280x720-g2-loadoutdraft.png" "$output/access-1280x720-g2-loadoutsaved.png"
  expected_frames=$((expected_frames + 2))
fi
[[ ${#frames[@]} == "$expected_frames" ]] || { echo "::error::Unexpected frame count for $variant"; exit 1; }
echo "Focused Quick Play $variant completed with ${#frames[@]} frames. Ordinary smoke separate." >> "$GITHUB_STEP_SUMMARY"
