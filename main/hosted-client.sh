#!/usr/bin/env bash
# Run from the repository root, one disposable GitHub-hosted Ubuntu job per variant.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && -n "${RUNNER_TEMP:-}" ]]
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
export BA_CLIENT_HOME
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-XXXXXXXX")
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
if (( rc != 0 )) || ! grep -Fq "BA_CLIENT PASS compat=$compat roles=NATO,EDC,HUD stops=3" "$output/steps.log"; then
  # A later failure must not hide earlier rendered weapon evidence. Only review
  # the two known filenames, independently, and preserve the original job failure.
  for shot in "$output/0-GUNPLAY.png" "$output/1-GUNPLAY.png"; do
    if [[ -s "$shot" ]]; then
      java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
        --gunplay "$shot" || echo "::warning::Unable to preview an incomplete weapon frame"
    fi
  done
  # Keep useful failure categories without printing raw launcher commands or classpaths.
  awk '/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
       /xvfb-run: error/ {display=1}
       match($0, /[[:alnum:]_]+\.java:[0-9]+: error:/) {print substr($0, RSTART, RLENGTH); compile=1}
       match($0, /[[:alnum:]_.$]+(Exception|Error)(:|$)/) {print substr($0, RSTART, RLENGTH)}
       END {printf "BA_CLIENT_LAUNCH oom=%d compile=%d display=%d\n", oom, compile, display}' \
       "$BA_CLIENT_HOME/launch.log" | tail -45
  echo "::error::Hosted client failed or did not finish ($variant, exit $rc)"
  exit 1
fi
review=()
for image in 0-TITLE 0-PLAY 0-{SETUP,CONFIRM,ACTIVE,MENU,END} {1,2}-{SETUP,SIDE,CONFIRM,ACTIVE,MENU,END}; do
  [[ -s "$output/$image.png" ]] || { echo "::error::Missing $image screenshot"; exit 1; }
  review+=("$output/$image.png")
done
echo "::group::Smoke frame previews for remote review"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java "${review[@]}"
echo "::endgroup::"
grep -Fq 'BA_CLIENT ACCESS PASS cases=6 frames=24 cancellations=12 earlyWrites=0 natoEnter=1' "$output/steps.log" || exit 1
grep -Fq 'BA_CLIENT ACCESS UNSUPPORTED 1280x720-g4 calculatedMax=3 separateCase=1920x1080-g4' "$output/steps.log" || exit 1
layouts=()
for size in 1280x720-g2 1280x720-g3 1920x1080-g4 1280x960-g2 1280x960-g3 1280x960-g4; do
  for pass in title world; do
    grep -Fq "BA_CLIENT ACCESS checked=$pass case=$size back=true escape=true" "$output/steps.log" || exit 1
  done
  for page in title play setup deploy; do
    [[ -s "$output/access-$size-$page.png" ]] || { echo "::error::Missing access-$size-$page.png"; exit 1; }
    layouts+=("$output/access-$size-$page.png")
  done
done
echo "::group::Menu accessibility frames for remote review"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --layouts "${layouts[@]}"
echo "::endgroup::"
grep -Fq 'BA_CLIENT PLAYER PASS scripted=true roles=NATO,EDC allyBlocked=2 enemyHurt=2 deaths=2 respawns=2 ticketCosts=1,0 duplicateKits=0' "$output/steps.log" || exit 1
# A player-owned projectile and a matching server-side ammo change are both mandatory.
require_shot() {
  local shot="BA_CLIENT GUNPLAY PASS weapon=$1 item=$2 role=$3 "
  [[ $(grep -F "$shot" "$output/steps.log" | grep -Fc ' syntheticInput=true hitVerified=false') == 1 ]] ||
    { echo "::error::Missing or duplicate shot evidence for $3 ($2)"; exit 1; }
}
if [[ "$variant" == mods ]]; then
  require_shot tacz tacz:m4a1 NATO
  require_shot tacz tacz:ak47 EDC
  weapons=("$output/0-GUNPLAY.png" "$output/1-GUNPLAY.png")
  expected_shots=2
else
  require_shot bow minecraft:bow EDC
  weapons=("$output/1-GUNPLAY.png")
  expected_shots=1
fi
[[ $(grep -Fc 'BA_CLIENT GUNPLAY PASS ' "$output/steps.log") == "$expected_shots" ]] || exit 1
echo "::group::Equipped weapons after player shots"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --gunplay "${weapons[@]}"
echo "::endgroup::"
[[ $(grep -Fc 'BA_CLIENT SUMMARY ' "$output/steps.log") == 5 ]] || exit 1
grep -Fq 'BA_CLIENT OBSERVER PASS ascent=true results=2 replay=1 issuedSlots=0' "$output/steps.log" || exit 1
observer=()
for image in SHORT_CLOCK OBSERVE CONFIRM_CAMERA CAMERA FLIGHT RESULT REPLAY REPLAY_ACTIVE REPLAY_RESULT; do
  [[ -s "$output/3-$image.png" ]] || { echo "::error::Missing 3-$image screenshot"; exit 1; }
  observer+=("$output/3-$image.png")
done
echo "::group::Spectator and replay frames for remote review"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --observer "${observer[@]}"
echo "::endgroup::"
casualty=("$output"/ragdoll-*.png)
if [[ "$variant" == mods ]]; then
  [[ ${#casualty[@]} == 8 && $(grep -Fc 'BA_CLIENT RAGDOLL CAPTURE frames=8 review=pending' "$output/steps.log") == 1 ]] ||
    { echo "::error::Incomplete soldier death sequence"; exit 1; }
  echo "::group::Soldier death sequence for visual review"
  java -Djava.awt.headless=true ragdoll-checks/src/clientSmoke/java/org/brokenaccord/smoke/ragdoll/RagdollReview.java "$output"
  echo "::endgroup::"
elif (( ${#casualty[@]} != 0 )) || grep -Fq 'BA_CLIENT RAGDOLL ' "$output/steps.log"; then
  echo "::error::Unexpected standalone ragdoll evidence"
  exit 1
fi
echo "Hosted client $variant completed with ${#frames[@]} frames" >> "$GITHUB_STEP_SUMMARY"
