#!/usr/bin/env bash
# Optional independent first-casualty observation. Never reuse a regular smoke home or evidence path.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_CLIENT_HOME BA_ISOLATED_SCENE=true LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
output="$PWD/evidence/client-isolated"
mkdir -p "$PWD/evidence"
mkdir "$output" "$BA_CLIENT_HOME/frames"
log="$output/steps.log"
: > "$log"
bash ci/mods.sh
cat > "$BA_CLIENT_HOME/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
pauseOnLostFocus:false
renderDistance:5
simulationDistance:5
guiScale:2
fov:-0.45
maxFps:30
enableVsync:false
tutorialStep:none
OPTIONS

rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --max-workers=2 -PbaClientSmoke "-PcompatDir=$RUNNER_TEMP/compat" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '/BA_CLIENT / { print; fflush() }' | tee "$log" || rc=$?
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$output/"; fi
if (( rc != 0 )) || grep -Fq 'BA_CLIENT FAIL ' "$log" ||
   [[ $(grep -Fc 'BA_CLIENT ISOLATED END ' "$log") != 1 || $(grep -Fc 'BA_CLIENT SUMMARY ' "$log") != 1 ]]; then
  awk '/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
       match($0, /[[:alnum:]_]+\.java:[0-9]+: error:/) {print substr($0, RSTART, RLENGTH)}
       END {printf "BA_ISOLATED_LAUNCH oom=%d\n", oom}' "$BA_CLIENT_HOME/launch.log" | tail -24
  echo "::error::Isolated observer failed or did not stop cleanly (exit $rc)"
  exit 1
fi
if grep -Fq 'BA_CLIENT ISOLATED END captured=false cleaned=true' "$log"; then
  [[ $(grep -Fc 'BA_CLIENT ISOLATED INCONCLUSIVE reason=' "$log") == 1 ]] || exit 1
  if grep -Fq 'BA_CLIENT ISOLATED CAPTURE ' "$log"; then exit 1; fi
  echo "Isolated 1v1 inconclusive. See steps.log for the observation limit." >> "$GITHUB_STEP_SUMMARY"
  echo "::warning::No isolated visual evidence accepted"
  exit 3
fi
[[ ${#frames[@]} == 9 && $(grep -Fc 'BA_CLIENT ISOLATED END captured=true cleaned=true' "$log") == 1 ]] || exit 1
review="$BA_CLIENT_HOME/review.log"
java -Djava.awt.headless=true isolated-scene/src/clientSmoke/java/org/brokenaccord/smoke/isolated/IsolatedReview.java \
  "$output" | tee "$review"
java -Djava.awt.headless=true ragdoll-checks/src/clientSmoke/java/org/brokenaccord/smoke/ragdoll/RagdollReview.java \
  "$output" | tee -a "$review"
[[ $(grep -c '^BA_ISOLATED_BEFORE isolated-before.png ' "$review") == 1 &&
   $(grep -c '^BA_RAGDOLL ' "$review") == 8 && $(grep -c '^BA_RAGDOLL_CONTEXT ' "$review") == 8 ]] || exit 1
subject=$(sed -nE 's/^BA_ISOLATED_SEQUENCE frames=9 subject=([a-f0-9-]+) preHurt=(true|false) review=pending$/\1/p' "$review")
[[ "$subject" =~ ^[a-f0-9-]{36}$ ]] || exit 1
grep -Fxq "BA_RAGDOLL_SEQUENCE frames=8 subject=$subject review=pending" "$review"
echo "Isolated 1v1 captured nine verified frames. Visual review pending." >> "$GITHUB_STEP_SUMMARY"
