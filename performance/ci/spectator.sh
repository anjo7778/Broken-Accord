#!/usr/bin/env bash
# One fresh hosted job per variant. This diagnostic never writes a five-minute M3 record.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected baseline, lithium, targeting or both}
case "$variant" in baseline|lithium|targeting|both) ;; *) exit 2 ;; esac
[[ ${BA_TARGET_OWNER:-builtin} == builtin && $# -le 2 ]]
# Only the explicit optimizer mode may add one renderer or memory mod. Never let a
# job-level variable contaminate the ordinary baseline, terrain pilot or matrix.
trial=${BA_OPTIONAL_OPTIMIZER:-none}
if [[ ${2:-short} != optimizer && "$trial" != none ]]; then exit 2; fi
export BA_PROFILE_HOME BA_PROFILE_MODE=spectator
case "${2:-short}" in
    short) export BA_PROFILE_DRIVE=spectator-8 BA_PROFILE_SECONDS=60
           out="$PWD/evidence/spectator-$variant" ;;
    optimizer)
           [[ "$variant" == baseline ]] || exit 2
           case "$trial" in sodium|immediatelyfast|entityculling|ferritecore) ;; *) exit 2 ;; esac
           export BA_OPTIONAL_OPTIMIZER="$trial" BA_PROFILE_DRIVE=spectator-8 BA_PROFILE_SECONDS=60
           out="$PWD/evidence/optimizer-$trial" ;;
    pilot) [[ "$variant" == baseline ]] || exit 2
           export BA_PROFILE_DRIVE=approach-8 BA_PROFILE_SECONDS=300
           out="$PWD/evidence/approach-baseline" ;;
    *) exit 2 ;;
esac
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
export BA_PROFILE_CANDIDATES=${BA_PROFILE_CANDIDATES:-1}
case "$BA_PROFILE_CANDIDATES" in 1|2|3) ;; *) exit 2 ;; esac
export BA_PROFILE_ACTIVITY=${BA_PROFILE_ACTIVITY:-false}
case "$BA_PROFILE_ACTIVITY" in
    true) [[ ${2:-short} == short && ( "$variant" == baseline || "$variant" == targeting ) &&
             "$BA_PROFILE_CANDIDATES" == 1 && -z ${BA_PROFILE_WORKERS:-} ]] ;;
    false) ;;
    *) exit 2 ;;
esac
export BA_PROFILE_LOCAL_SEARCH=${BA_PROFILE_LOCAL_SEARCH:-off}
case "$BA_PROFILE_LOCAL_SEARCH" in
    control|nearest) [[ "$variant" == targeting && "$BA_PROFILE_ACTIVITY" == true ]] ;;
    off) ;;
    *) exit 2 ;;
esac
if [[ -n ${BA_PROFILE_WORKERS:-} ]]; then
    [[ "$variant" == targeting && ${2:-short} == short && "$BA_PROFILE_CANDIDATES" == 1 ]]
    case "$BA_PROFILE_WORKERS" in 2|4) ;; *) exit 2 ;; esac
fi
BA_PROFILE_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-profile-home-XXXXXXXX")
bash performance/ci/stage-profile.sh "$variant"
mods="$RUNNER_TEMP/ba-profile-$variant"
mkdir -p "$PWD/evidence"
mkdir "$out"
cat > "$BA_PROFILE_HOME/options.txt" <<'OPTIONS'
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
log="$BA_PROFILE_HOME/profile.log"
rc=0
(
    cd main
    # Runner-dependent ergonomic heap sizes can otherwise invalidate a matched group.
    export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Xmx3840m"
    if [[ "$BA_PROFILE_ACTIVITY" == true ]]; then
        export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Dbrokenaccord.activity=true"
        if [[ "$variant" == targeting ]]; then
            export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Dbrokenaccord.workers=2"
        fi
    fi
    if [[ "$BA_PROFILE_LOCAL_SEARCH" != off ]]; then
        optimized=false
        if [[ "$BA_PROFILE_LOCAL_SEARCH" == nearest ]]; then optimized=true; fi
        export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Dbrokenaccord.localTiming=true -Dbrokenaccord.localSearch=$optimized"
    fi
    if [[ "$variant" == targeting || "$variant" == both ]]; then
        export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Dbrokenaccord.candidates=$BA_PROFILE_CANDIDATES"
    fi
    if [[ -n ${BA_PROFILE_WORKERS:-} ]]; then
        export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Dbrokenaccord.workers=$BA_PROFILE_WORKERS -Dbrokenaccord.timing=true"
    fi
    timeout -k 30s 16m xvfb-run -a -s '-screen 0 1280x720x24' bash gradlew --no-daemon \
        --max-workers=2 -PbaProfile -PcompatDir="$mods" runClient
) 2>&1 | tee "$log" | awk '
    /BA_SPECTATOR_|BA_PROFILE_/ {print; fflush()}
    /Broken Accord ended \[/ {
        # Retain only known outcomes and the final sector. Never echo the raw battle log.
        reason = ""
        if (/NATO wins \| All sectors taken/) reason = "captured"
        if (/EDC wins \| No reinforcements/) reason = "tickets"
        if (/EDC wins \| Time expired/) reason = "time"
        if (reason != "" && match($0, /Sector [0-9]+\/12 /)) {
            sector = substr($0, RSTART + 7, RLENGTH - 11)
            print "BA_SPECTATOR_OUTCOME sector=" sector " end=" reason
            fflush()
        }
    }
' | tee "$out/trace.log" || rc=$?
if (( rc != 0 )) || grep -q 'BA_SPECTATOR_FAILED' "$log" ||
        ! grep -Fq 'BA_SPECTATOR_FRONT sector=1 sectors=12' "$log" ||
        [[ $(grep -Fc 'BA_SPECTATOR_WARMUP ' "$log") != 1 ]] ||
        ! grep -Eq 'BA_SPECTATOR_DONE bots=8 sectors=12 warmup=200 lastSector=([1-9]|1[0-2]) end=elapsed' "$log"; then
    # Only bounded failure categories. Do not print JVM classpaths, saves or launcher arguments.
    awk '/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
         /\.java:[0-9]+: error:|Compilation failed/ {compile=1}
         /xvfb-run: error/ {display=1}
         END {printf "BA_SPECTATOR_LAUNCH oom=%d compile=%d display=%d\n", oom, compile, display}' "$log"
    echo "::error::Incomplete spectator diagnostic ($variant, exit $rc)"
    exit 1
fi
python3 -B performance/ci/check-profile.py "$variant" "$log" | tee "$out/validation.log"
if [[ "$trial" != none ]]; then
    printf 'BA_OPTIMIZER_VERIFIED %s %s %s %s\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$trial" \
        >> "$out/validation.log"
    echo "Hosted 60-second diagnostic completed ($trial). Visual review pending. No M3 acceptance." >> "$GITHUB_STEP_SUMMARY"
    exit 0
fi
if [[ "$BA_PROFILE_DRIVE" == approach-8 ]]; then
    printf 'BA_APPROACH_VERIFIED %s %s %s baseline\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" \
        >> "$out/validation.log"
    echo "Hosted 300-second approach pilot completed. No M3 acceptance." >> "$GITHUB_STEP_SUMMARY"
    exit 0
fi
printf 'BA_SPECTATOR_VERIFIED %s %s %s %s\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$variant" \
    >> "$out/validation.log"
echo "Hosted 60-second spectator diagnostic passed ($variant). No M3 acceptance." >> "$GITHUB_STEP_SUMMARY"
