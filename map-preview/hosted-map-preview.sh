#!/usr/bin/env bash
# Standalone synthetic map check. Run from the repository root in its own Linux Actions job.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_CLIENT_HOME LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-map-XXXXXXXX")
out="$PWD/evidence/map-preview"
mkdir -p "$PWD/evidence"
mkdir "$out"
cat > "$BA_CLIENT_HOME/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
pauseOnLostFocus:false
fullscreen:false
lang:en_us
guiScale:4
maxFps:30
enableVsync:false
tutorialStep:none
OPTIONS

rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --max-workers=2 -PbaMapPreview runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  match($0, /BA_MAP (FRAME|CAPTURE|FAIL) [A-Za-z0-9_.= \/-]+$/) {print substr($0, RSTART); fflush()}
' | tee "$out/steps.log" || rc=$?

shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/[0-9][0-9]-*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$out/"; fi
if (( rc != 0 )) || grep -q '^BA_MAP FAIL ' "$out/steps.log" ||
   [[ $(grep -Fxc 'BA_MAP CAPTURE synthetic=true frames=12 review=pending' "$out/steps.log") != 1 ]]; then
  awk '
    /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
    match($0, /[[:alnum:]_]+\.java:[0-9]+: error:/) {print substr($0, RSTART, RLENGTH)}
    match($0, /HostedMapPreview\.java:[0-9]+/) {print substr($0, RSTART, RLENGTH)}
    END {printf "BA_MAP_LAUNCH oom=%d\n", oom}
  ' "$BA_CLIENT_HOME/launch.log" | tail -24
  echo "::error::Synthetic map client failed or missed completion (exit $rc)"
  exit 1
fi

java -Djava.awt.headless=true map-preview/MapPreviewReview.java "$out" | tee "$BA_CLIENT_HOME/review.log"
[[ $(grep -c '^BA_MAP_PREVIEW ' "$BA_CLIENT_HOME/review.log") == 12 ]]
grep -E '^BA_MAP_CHECK PASS synthetic=true frames=12 labels=24 scissors=12 corner=true overlaps=4 ringPixels=[0-9]+/[0-9]+/[0-9]+ review=pending$' \
  "$BA_CLIENT_HOME/review.log" >> "$out/steps.log"
echo 'Synthetic tactical map checks passed. Main visual review pending. No gameplay tested.' >> "$GITHUB_STEP_SUMMARY"
