#!/usr/bin/env bash
# Run from the repository root, immediately after ci/mods.sh in a fresh capacity job.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${BA_CAPACITY:-} == true && ${BA_ISOLATED_SCENE:-} == true ]]
[[ ${BA_CAPACITY_SEARCH:-} == control || ${BA_CAPACITY_SEARCH:-} == nearest ]]
compat="${RUNNER_TEMP:?}/compat"
shopt -s nullglob dotglob
mods=("$compat"/*.jar)
[[ ${#mods[@]} == 2 && -s "$compat/tacz.jar" && -s "$compat/gore.jar" ]]
(
  cd performance
  bash gradlew --no-daemon --max-workers=2 --console=plain jar capacitySearchJar
)
cp performance/build/libs/brokenaccord-performance-1.0.0.jar performance/build/capacity/ba-capacity-search.jar "$compat/"
