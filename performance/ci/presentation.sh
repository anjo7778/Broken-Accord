#!/usr/bin/env bash
# One fresh hosted job per arm and observer mode. Inherits the standard short
# spectator isolation, mod selection, warmup, activity and teardown checks.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ $# == 2 && ${BA_PROFILE_ROSTER:-off} == off && ${BA_PROFILE_LOCAL_SEARCH:-off} == off ]]
case "$1" in control|audio|loading|combined) ;; *) exit 2 ;; esac
case "$2" in trace) traced=true ;; timing) traced=false ;; *) exit 2 ;; esac
export BA_PRESENTATION_ARM="$1" BA_PROFILE_ACTIVITY=true
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Dbrokenaccord.presentationTrace=$traced"
# Source so the validated, unique home remains available. Never search other jobs.
source performance/ci/spectator.sh targeting short

dest="evidence/spectator-targeting"
if [[ "$traced" == true ]]; then
    cp "$BA_PROFILE_HOME/live.png" "$dest/"
    if [[ "$BA_PRESENTATION_ARM" == loading || "$BA_PRESENTATION_ARM" == combined ]]; then
        cp "$BA_PROFILE_HOME/opening.png" "$dest/"
    fi
fi
python3 -B performance/ci/presentation.py "$BA_PRESENTATION_ARM" "$traced" "$BA_PROFILE_HOME/profile.log" \
    | tee "$dest/presentation.log"
printf 'BA_PRESENTATION_VERIFIED %s %s %s arm=%s trace=%s\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" \
    "$GITHUB_RUN_ATTEMPT" "$BA_PRESENTATION_ARM" "$traced" >> "$dest/presentation.log"
echo "Presentation $BA_PRESENTATION_ARM trace=$traced completed. Review originals and matched comparisons separately." >> "$GITHUB_STEP_SUMMARY"
