set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
suite=$1
mkdir -p evidence
if [[ $suite =~ ^(downloads|mods|combined)$ ]]; then
  bash ci/mods.sh 2>&1 | tee evidence/downloads.log
  if [[ $suite == downloads ]]; then exit 0; fi
fi
grad() {
  local project=$1
  shift
  (cd "$project" && bash gradlew --no-daemon --stacktrace --max-workers="$workers" -PbaWorkers="$workers" "$@")
}
run_suite() {
  case "$suite" in
    main) grad main build && grad main --init-script ../integration/registry.init.gradle runGameTestServer ;;
    performance) grad performance build capacitySearchJar && grad performance -PbaGameTests runGameTestServer ;;
    heavy) grad performance targetingBenchmark ;;
    mods) grad main -PcompatDir="$RUNNER_TEMP/compat" runGameTestServer ;;
    combined)
      grad performance jar &&
      cp performance/build/libs/brokenaccord-performance-1.0.0.jar "$RUNNER_TEMP/compat/" &&
      grad main -PcompatDir="$RUNNER_TEMP/compat" -PexpectPerformance=true runGameTestServer ;;
    *) return 2 ;;
  esac
}
case "${START_SCALE:-full}" in
  full) scales="full small tiny" ;;
  small) scales="small tiny" ;;
  tiny) scales=tiny ;;
  *) exit 2 ;;
esac
for scale in $scales; do
  export BA_SCALE=$scale
  workers=2
  if [[ $scale != full ]]; then workers=1; fi
  log="evidence/$scale.log"
  rc=0
  run_suite 2>&1 | tee "$log" || rc=$?
  echo "$suite / $scale / workers $workers / exit $rc" >> "$GITHUB_STEP_SUMMARY"
  if [[ $rc == 0 ]]; then
    if [[ $scale == full ]]; then exit 0; fi
    echo "::error::Reduced run succeeded. Full workload remains unverified."
    exit 1
  fi
  if [[ $rc != 137 ]] && ! grep -Eiq 'OutOfMemoryError|out of memory|GC overhead limit|Cannot allocate memory|exit value 137|OOM.killed' "$log"; then exit "$rc"; fi
  echo "::warning::Suspected memory exhaustion. Retrying with less parallelism or a smaller supported workload."
  if [[ $suite != heavy && $scale != full ]]; then break; fi
done
exit 1
