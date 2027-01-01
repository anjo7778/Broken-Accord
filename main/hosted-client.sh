#!/usr/bin/env bash
# Run from the repository root, one disposable GitHub-hosted Ubuntu job per variant.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && -n "${RUNNER_TEMP:-}" ]]
# Isolated Quick evidence only. All other branches keep the ordinary smoke path.
if [[ "${GITHUB_REF:-}" == refs/heads/test/client-menu-v05-*-edc-quick1 ||
      "${GITHUB_REF:-}" == refs/heads/test/client-menu-v05-*-rifle-* ]]; then
  exec bash main/hosted-quick-only.sh "$@"
fi
variant=${1:?expected standalone or mods}
if [[ "${GITHUB_REF:-}" == refs/heads/test/client-menus-collar-c2ce3fa-r43a ]]; then
  [[ "${GITHUB_REPOSITORY:-}" == anjo7778/Broken-Accord && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
  [[ "${GITHUB_EVENT_NAME:-}" == push && -z "${BA_QUICK_ONLY+x}" && -z "${BA_LOADOUT_BOW+x}" && -z "${BA_LOADOUT_RIFLE+x}" ]]
  export BA_TITLE_ONLY=true
elif [[ "$variant" == mods ]]; then export BA_LOADOUT_BOW=EDC; fi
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
if [[ "${GITHUB_REF:-}" == refs/heads/test/client-menus-collar-c2ce3fa-r43a ]]; then
  [[ "$rc" == 0 && ${#frames[@]} == 31 && -s "$output/access-1280x720-g2-firsthome.png" ]]
  [[ $(grep -Fc "BA_CLIENT COLLAR PASS compat=$compat worlds=0 motionRestored=true ordinary=false" "$output/steps.log") == 1 ]]
  [[ $(grep -Fc 'BA_CLIENT FIRST_HOME width=1280 height=720 scale=2' "$output/steps.log") == 1 ]]
  if grep -Eq 'BA_CLIENT (FAIL |PASS |EDITOR |QUICK |PLAYER |ACCESS begin=world)' "$output/steps.log"; then exit 1; fi
  for size in 1280x720-g2 1280x720-g3 1920x1080-g4 1280x960-g2 1280x960-g3 1280x960-g4; do
    [[ $(grep -Fc "BA_CLIENT ACCESS first=$size action=quick via=" "$output/steps.log") == 1 ]]
    [[ $(grep -Fc "BA_CLIENT ACCESS direct=$size custom=enter,mouse return=back,escape" "$output/steps.log") == 1 ]]
    [[ $(grep -Fc "BA_CLIENT ACCESS checked=title case=$size back=true escape=true" "$output/steps.log") == 1 ]]
    [[ $(grep -Fc "BA_CLIENT ACCESS still case=$size intervalMs=" "$output/steps.log") == 1 ]]
    for page in title still stillagain customfocus play; do
      [[ -s "$output/access-$size-$page.png" ]]
    done
  done
  if [[ -d "$BA_CLIENT_HOME/saves" ]]; then
    [[ -z $(find "$BA_CLIENT_HOME/saves" -mindepth 1 -maxdepth 1 -print -quit) ]]
  fi
  (cd "$output" && sha256sum access-*.png > originals.sha256)
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${frames[@]}"
  exit 0
fi
if (( rc != 0 )) || ! grep -Fq "BA_CLIENT PASS compat=$compat roles=NATO,EDC,HUD stops=3" "$output/steps.log"; then
  # Keep partial evidence even when the initial Home, a model or a layout failed.
  layouts=("$output"/access-*.png)
  if (( ${#layouts[@]} )); then
    echo "::group::Menu layouts captured before failure"
    for (( offset=0; offset<${#layouts[@]}; offset+=160 )); do
      java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
        --partial-layouts "${layouts[@]:offset:160}" || echo "::warning::Incomplete menu frame previews"
    done
    echo "::endgroup::"
  fi
  # A later failure must not hide earlier rendered weapon evidence. Only review
  # the two known filenames, independently, and preserve the original job failure.
  for shot in "$output/0-GUNPLAY.png" "$output/1-GUNPLAY.png"; do
    if [[ -s "$shot" ]]; then
      java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
        --gunplay "$shot" || echo "::warning::Unable to preview an incomplete weapon frame"
    fi
  done
  if [[ -s "$output/1-GUNPLAY.png" && -s "$output/1-RELOAD.png" ]] &&
     grep -Fq 'BA_CLIENT RELOAD PASS ' "$output/steps.log"; then
    java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
      --reload "$output/1-GUNPLAY.png" "$output/1-RELOAD.png" || echo "::warning::Unable to preview reload"
  fi
  # These are ordinary HUD views at opening and failure, never substitutes
  # for a sampled living pair, post-event frames or the successful result.
  if grep -Fq 'BA_CLIENT FAIL step=REPLAY_RESULT ' "$output/steps.log"; then
    for context in "$output/3-REPLAY_ACTIVE.png" "$output/3-REPLAY_RESULT.png"; do
      if [[ -s "$context" ]]; then
        java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
          --partial-replay "$context" || echo "::warning::Unable to preview replay context"
      fi
    done
  fi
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
[[ $(grep -Fc 'BA_CLIENT EDITOR PASS pages=6 gui=320x240 resize=640x360 rejected=1 stale=1 late=1 duplicates=2 writes=0 returns=2' "$output/steps.log") == 1 ]] ||
  { echo "::error::Missing or duplicate editor screen pass"; exit 1; }
awk '
  /BA_CLIENT EDITOR page=/ {pages++}
  /BA_CLIENT EDITOR PASS / {editor=NR; passes++}
  /BA_CLIENT ACCESS / && !access {access=NR}
  END {exit !(passes==1 && pages==6 && editor>0 && editor<access)}
' "$output/steps.log" || { echo "::error::Expected all six editor pages before accessibility checks"; exit 1; }
grep -Fq 'BA_CLIENT ACCESS PASS cases=6 frames=251 cancellations=45 earlyWrites=0 natoEnter=1' "$output/steps.log" || exit 1
issued=minecraft:bow
if [[ "$variant" == mods ]]; then issued=tacz:m4a1; fi
[[ $(grep -Fc "BA_CLIENT ACCESS selected=NATO inspected=EDC submitted=NATO issued=$issued" "$output/steps.log") == 1 ]] ||
  { echo "::error::Missing or duplicate issued weapon confirmation"; exit 1; }
grep -Fq 'BA_CLIENT ACCESS UNSUPPORTED 1280x720-g4 calculatedMax=3 separateCase=1920x1080-g4' "$output/steps.log" || exit 1
first="$output/access-1280x720-g2-firsthome.png"
[[ -s "$first" && $(grep -Fc 'BA_CLIENT FIRST_HOME width=1280 height=720 scale=2' "$output/steps.log") == 1 ]]
layouts=("$first")
for size in 1280x720-g2 1280x720-g3 1920x1080-g4 1280x960-g2 1280x960-g3 1280x960-g4; do
  for pass in title world; do
    grep -Fq "BA_CLIENT ACCESS checked=$pass case=$size back=true escape=true" "$output/steps.log" || exit 1
  done
  grep -Fq "BA_CLIENT ACCESS weapons case=$size spectatorHidden=true edcBack=true natoEscape=true slotFocus=true" "$output/steps.log" || exit 1
  [[ $(grep -Fc "BA_CLIENT ACCESS model case=$size " "$output/steps.log") == 18 ]] || exit 1
  [[ $(grep -Fc "BA_CLIENT ACCESS terrain case=$size " "$output/steps.log") == 3 ]] || exit 1
  for side in NATO EDC; do
    expected=minecraft:bow
    if [[ "$variant" == mods ]]; then
      if [[ "$side" == NATO ]]; then expected=tacz:m4a1; else expected=tacz:ak47; fi
    fi
    [[ $(grep -Fc "BA_CLIENT ACCESS preview case=$size side=$side id=$expected detached=true " "$output/steps.log") == 1 ]] || exit 1
  done
  for page in title still stillagain play setup soldiernato soldiernatokey soldiernatodrag soldiernatoreset spectate soldieredc soldieredckey soldieredcdrag soldieredcreset weaponedc weaponedckey weaponedctilt weaponedcdrag weaponedcreset weaponnato weaponnatokey weaponnatotilt weaponnatodrag weaponnatoreset slotback world slotescape; do
    [[ -s "$output/access-$size-$page.png" ]] || { echo "::error::Missing access-$size-$page.png"; exit 1; }
    layouts+=("$output/access-$size-$page.png")
  done
done
terrain=()
for page in terrainsetup terraindeploy; do
  [[ $(grep -Fc "BA_CLIENT TERRAIN page=$page " "$output/steps.log") == 1 ]]
  [[ -s "$output/access-1280x720-g2-$page.png" ]]
  terrain+=("$output/access-1280x720-g2-$page.png")
done
[[ $(grep -Fc "BA_CLIENT TERRAIN PASS frames=2 restored=true distance=5 earlyWrites=0 extraCancel=1" "$output/steps.log") == 1 ]]
echo "::group::Menu accessibility frames for remote review"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${terrain[@]}"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --layouts "${layouts[@]}"
echo "::endgroup::"
grep -Fq 'BA_CLIENT PLAYER PASS scripted=true roles=NATO,EDC allyBlocked=2 enemyHurt=2 deaths=2 respawns=2 ticketCosts=1,0 duplicateKits=0' "$output/steps.log" || exit 1
[[ $(grep -Fc 'BA_CLIENT DEATH tick=' "$output/steps.log") == 2 ]] ||
  { echo "::error::Expected exactly the two scripted player deaths"; exit 1; }
# A player-owned projectile and a matching server-side ammo change are both mandatory.
require_shot() {
  local shot="BA_CLIENT GUNPLAY PASS weapon=$1 item=$2 role=$3 "
  [[ $(grep -F "$shot" "$output/steps.log" | grep -Fc ' syntheticInput=true hitVerified=false') == 1 ]] ||
    { echo "::error::Missing or duplicate shot evidence for $3 ($2)"; exit 1; }
  local impact="BA_CLIENT PROJECTILE PASS weapon=$1 item=$2 role=$3 target=$4 "
  [[ $(grep -F "$impact" "$output/steps.log" | grep -Ec ' syntheticInput=true hitVerified=true[[:space:]]*$') == 1 ]] ||
    { echo "::error::Missing or duplicate projectile damage for $3 ($2)"; exit 1; }
  [[ $(grep -Fc "BA_CLIENT LANE restored role=$3" "$output/steps.log") == 1 ]] ||
    { echo "::error::Missing or duplicate shot scene cleanup for $3"; exit 1; }
  awk -v role="$3" -v impact="$impact" '
    index($0,impact) {hit=NR}
    index($0,"BA_CLIENT LANE key role=" role " presses=1 pending=false screen=none health=") {press=NR; keys++}
    index($0,"BA_CLIENT LANE paused role=" role " screen=BattlePauseScreen consumed=true client=true server=true health=") {pause=NR; pauses++}
    index($0,"BA_CLIENT LANE serverReturn role=" role " tick=") && /samePlayer=true deaths=1[[:space:]]*$/ {back=NR; returns++}
    index($0,"BA_CLIENT LANE restored role=" role " samePlayer=true paused=true offset=") {client=NR}
    END {exit !(keys==1 && pauses==1 && returns==1 && hit>0 && hit<press && press<pause && pause<back && back<client)}
  ' "$output/steps.log" || { echo "::error::Incomplete pause and return for $3"; exit 1; }
}
if [[ "$variant" == mods ]]; then
  require_shot tacz tacz:m4a1 NATO EDC
  require_shot tacz tacz:ak47 EDC NATO
  weapons=("$output/0-GUNPLAY.png" "$output/1-GUNPLAY.png")
  expected_shots=2
  # Require an independent reload after projectile verification, before returning to the battle.
  [[ -s "$output/1-RELOAD.png" && $(grep -Fc 'BA_CLIENT RELOAD PASS ' "$output/steps.log") == 1 ]] || exit 1
  awk '
    /BA_CLIENT GUNPLAY PASS weapon=tacz item=tacz:ak47 role=EDC / {shot=NR}
    /BA_CLIENT PROJECTILE PASS weapon=tacz item=tacz:ak47 role=EDC / {hit=NR}
    /BA_CLIENT RELOAD begin item=tacz:ak47 role=EDC / {start=NR; begins++}
    /BA_CLIENT RELOAD PASS item=tacz:ak47 role=EDC .* gained=[1-9][0-9]* presses=1 nativeState=true syntheticInput=true/ {pass=NR}
    /BA_CLIENT LANE key role=EDC/ {press=NR}
    /BA_CLIENT LANE restored role=EDC/ {restored=NR}
    END {exit !(begins==1 && shot>0 && shot<hit && hit<start && start<pass && pass<press && press<restored)}
  ' "$output/steps.log" || { echo "::error::Missing or out-of-order native EDC reload"; exit 1; }
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
    --reload "$output/1-GUNPLAY.png" "$output/1-RELOAD.png"
else
  if [[ -e "$output/1-RELOAD.png" ]] || grep -Fq 'BA_CLIENT RELOAD ' "$output/steps.log"; then
    echo "::error::Unexpected standalone reload"
    exit 1
  fi
  require_shot bow minecraft:bow EDC NATO
  weapons=("$output/1-GUNPLAY.png")
  expected_shots=1
fi
[[ $(grep -Fc 'BA_CLIENT GUNPLAY PASS ' "$output/steps.log") == "$expected_shots" ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT PROJECTILE PASS ' "$output/steps.log") == "$expected_shots" ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT LANE restored ' "$output/steps.log") == "$expected_shots" ]] || exit 1
echo "::group::Equipped weapons after player shots"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --gunplay "${weapons[@]}"
echo "::endgroup::"
[[ $(grep -Fc 'BA_CLIENT SUMMARY ' "$output/steps.log") == 5 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT MAP PASS deployments=3 respawns=2 stops=3 rendered=false' "$output/steps.log") == 1 ]] || exit 1
grep -Fq 'BA_CLIENT OBSERVER PASS ascent=true results=2 replay=1 issuedSlots=0' "$output/steps.log" || exit 1
observer=()
for image in SHORT_CLOCK OBSERVE CONFIRM_CAMERA CAMERA FLIGHT RESULT REPLAY REPLAY_ACTIVE REPLAY_RESULT; do
  [[ -s "$output/3-$image.png" ]] || { echo "::error::Missing 3-$image screenshot"; exit 1; }
  observer+=("$output/3-$image.png")
done
echo "::group::Spectator and replay frames for remote review"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --observer "${observer[@]}"
echo "::endgroup::"
[[ $(grep -Fc 'BA_CLIENT SETTINGS PASS saved=4 defaultsRestored=true vanilla=true pausedBattleUnchanged=true' "$output/steps.log") == 1 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT NAVIGATION PASS savedWorld=true stopped=true standardTitle=true restoredTitle=true' "$output/steps.log") == 1 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT COMMANDS PASS blockedStarts=3 missingPlan=1 supplyDenied=5 directSwitchDenied=1 sides=NATO,EDC,NATO kits=1' "$output/steps.log") == 1 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT PREFLIGHT PASS scripted=true blocked=1 moved=1 duplicateDeploy=1 slots=0,1,2 kits=1 rejoined=true' "$output/steps.log") == 1 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT MIDROUND PASS role=NATO sameSave=true stopped=true idle=true minSpanTicks=40 staleActors=0' "$output/steps.log") == 1 ]] || exit 1
arrow_count=0
if [[ "$variant" == standalone ]]; then arrow_count='[1-9][0-9]*'; fi
[[ $(grep -Ec "BA_CLIENT MIDROUND paused tick=[1-9][0-9]+ allies=[1-4] enemies=[1-4] soldierArrows=${arrow_count}[[:space:]]*$" "$output/steps.log") == 1 ]] || exit 1
[[ $(grep -Fc 'BA_CLIENT WALK PASS role=NATO botsPerSide=0 syntheticInput=true tickets=31,36 staleRedeploy=blocked regroup=cleared sectors=2 winner=NATO' "$output/steps.log") == 1 ]] || exit 1
awk '
  /BA_CLIENT MIDROUND PASS / {idle=NR}
  /BA_CLIENT WALK begin match=7 role=NATO botsPerSide=0 tickets=31 spacing=32/ {start=NR; starts++}
  /BA_CLIENT WALK inside sector=1 tickets=31 progress=/ {first=NR; visits++}
  /BA_CLIENT WALK advance sector=2 tickets=36 regroup=true distance=/ {advance=NR; changes++}
  /BA_CLIENT WALK inside sector=2 tickets=36 progress=/ {second=NR; visits++}
  /BA_CLIENT WALK captured firstMovingTicks=[0-9]+ secondMovingTicks=[0-9]+ elapsedSeconds=[0-9]+/ {captured=NR; captures++}
  /BA_CLIENT WALK PASS / {pass=NR}
  /BA_CLIENT PASS compat=/ {done=NR}
  END {exit !(starts==1 && visits==2 && changes==1 && captures==1 && idle>0 && idle<start &&
              start<first && first<advance && advance<second && second<captured && captured<pass && pass<done)}
' "$output/steps.log" || { echo "::error::Missing or out-of-order on-foot evidence"; exit 1; }
# Gate the existence of both sensor traces. The reported movement rates are diagnostic.
motion_weapon=bow
if [[ "$variant" == mods ]]; then motion_weapon=tacz; fi
for side in NATO EDC; do
  [[ $(grep -Ec "BA_CLIENT MOTION shooter=${side} weapon=${motion_weapon} samples=[1-9][0-9]* moving=[0-9]+ outliers=[0-9]+ withPlayer=[0-9]+ playerMotion=[0-9]+[[:space:]]*$" "$output/steps.log") == 1 ]] ||
    { echo "::error::Missing $side projectile motion observations"; exit 1; }
done
[[ $(grep -Ec 'BA_CLIENT MOTION walk=7 moving=[1-9][0-9]* reportedForward=[0-9]+ stopped=[1-9][0-9]* reportedQuiet=[0-9]+ guard=false[[:space:]]*$' "$output/steps.log") == 1 ]] ||
  { echo "::error::Missing on-foot motion observations"; exit 1; }
echo "::group::Controlled NATO capture and advance"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java \
  --walk "$output"/3-WALK_{FIRST,ADVANCE,SECOND,RESULT}.png
echo "::endgroup::"
navigation=()
for image in 0-{OPTIONS,MOTION_ON,HUD_OFF,HUD_ON,RESTORED,VANILLA_OPTIONS,SETTINGS_BACK,PAUSED_AGAIN} \
             3-{QUIT_WORLD,RETURN_TITLE,VANILLA_TITLE,RESTORED_TITLE}; do
  [[ -s "$output/$image.png" ]] || { echo "::error::Missing $image screenshot"; exit 1; }
  navigation+=("$output/$image.png")
done
echo "::group::Paused settings, save and title navigation"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --navigation "${navigation[@]}"
echo "::endgroup::"
# Presence and shape only. Unknown status is inconclusive, and counts describe the whole server.
if [[ "$variant" == mods ]]; then
  [[ $(grep -Fc 'BA_CLIENT PHYSICS ' "$output/steps.log") == 2 ]] || exit 1
  for phase in opening battle; do
    [[ $(grep -Ec "BA_CLIENT PHYSICS phase=$phase match=1 tick=[1-9][0-9]* live=[0-9]+ deaths=[0-9]+ backend=(ready|failed|disabled|unknown) active=(unknown|[0-9]{1,6}) rigged=(unknown|[0-9]{1,6})[[:space:]]*$" "$output/steps.log") == 1 ]] ||
      { echo "::error::Missing bounded ragdoll status observation for $phase"; exit 1; }
  done
elif grep -Fq 'BA_CLIENT PHYSICS ' "$output/steps.log"; then
  echo "::error::Unexpected ragdoll status in standalone"
  exit 1
fi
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
quick=()
for size in 1280x720-g2 1280x720-g3 1920x1080-g4 1280x960-g2 1280x960-g3 1280x960-g4; do
  [[ $(grep -Fc "BA_CLIENT ACCESS first=$size action=quick via=" "$output/steps.log") == 1 ]] || exit 1
  [[ $(grep -Fc "BA_CLIENT ACCESS direct=$size custom=enter,mouse return=back,escape" "$output/steps.log") == 1 ]] || exit 1
  quick+=("$output/access-$size-customfocus.png")
done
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
echo "::group::Quick Play and Custom Games"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${quick[@]}"
echo "::endgroup::"
[[ $(grep -Fc 'BA_CLIENT POINTER PASS frames=80 restored=true distance=5 earlyWrites=0 extraCancel=32' "$output/steps.log") == 1 ]]
[[ $(grep -Fc 'BA_CLIENT POINTER centered=' "$output/steps.log") == 18 ]]
pointer=()
for route in south east; do
  for range in on near clear; do
    for facing in south east north west; do
      for page in setup deploy; do
        name="pointer${route}${range}${facing}${page}"
        [[ -s "$output/access-1280x720-g2-$name.png" ]]
        [[ $(grep -Fc "BA_CLIENT POINTER page=$name " "$output/steps.log") == 1 ]]
        pointer+=("$output/access-1280x720-g2-$name.png")
      done
    done
  done
done
echo "::group::Route arrows and player positions"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${pointer[@]}"
echo "::endgroup::"
[[ $(grep -Fc 'BA_CLIENT COMPACT PASS cases=8 frames=32 labels=true cache=true viewRestored=true earlyWrites=0' "$output/steps.log") == 1 ]]
compact=()
for route in south east; do
  for range in on near clear second; do
    for page in setup deploy slot spectate; do
      name="compact${route}${range}${page}"
      [[ -s "$output/access-1280x960-g4-$name.png" ]]
      [[ $(grep -Fc "BA_CLIENT POINTER page=$name " "$output/steps.log") == 1 ]]
      compact+=("$output/access-1280x960-g4-$name.png")
    done
  done
done
[[ ${#compact[@]} == 32 && $(grep -Fc 'BA_CLIENT POINTER page=' "$output/steps.log") == 80 ]]
echo "::group::Compact routes, both markers, spectator and slot focus"
java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts "${compact[@]}"
echo "::endgroup::"
if [[ "$variant" == mods ]]; then expected_frames=320; else expected_frames=310; fi
if [[ -n "${BA_LOADOUT_BOW:-}" ]]; then
  [[ $(grep -Ec "BA_CLIENT LOADOUT bow=$BA_LOADOUT_BOW cancel=true resetEscape=true staleRejected=true issued=bow arrows=32 natoM4=[1-8] edcAK=[1-8][[:space:]]*$" "$output/steps.log") == 1 ]] ||
    { echo "::error::Missing intentional bow with concurrent riflemen"; exit 1; }
  [[ $(grep -Fc "BA_CLIENT QUICK active=$BA_LOADOUT_BOW kit=bow " "$output/steps.log") == 1 ]]
  java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --partial-layouts \
    "$output/access-1280x720-g2-loadoutdraft.png" "$output/access-1280x720-g2-loadoutsaved.png"
  expected_frames=$((expected_frames + 2))
fi
[[ ${#frames[@]} == "$expected_frames" ]] || { echo "::error::Unexpected frame count for $variant"; exit 1; }
echo "Hosted client $variant completed with ${#frames[@]} frames" >> "$GITHUB_STEP_SUMMARY"
