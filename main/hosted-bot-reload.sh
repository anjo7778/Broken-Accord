#!/usr/bin/env bash
# Opt-in, isolated TaCZ experiment. Run only on a fresh hosted runner from the repo root.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_RELOAD_HOME
BA_RELOAD_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-reload-XXXXXXXX")
out="$PWD/evidence/bot-reload"
mkdir -p "$PWD/evidence"
mkdir "$out"
bash ci/mods.sh
rc=0
(
  cd main
  timeout -k 30s 14m bash gradlew --no-daemon --console=plain --max-workers=2 \
    -PbaBotReloadTrial "-PcompatDir=$RUNNER_TEMP/compat" runGameTestServer
) 2>&1 | tee "$BA_RELOAD_HOME/launch.log" | awk -v rows="$out/observations.txt" -v loss="$BA_RELOAD_HOME/loss.log" '
  match($0, /BA_BOT_LOSS [A-Za-z0-9_:= ]+$/) { print substr($0, RSTART) >> loss; next }
  match($0, /BA_BOT_ROW tacz:(m4a1|ak47) [A-Za-z0-9 ]+$/) { print substr($0, RSTART) >> rows; next }
  match($0, /BA_BOT_(FAIL|CYCLE|RELOAD) [A-Za-z0-9_:= ]+$/) { print substr($0, RSTART); fflush() }
' | tee "$out/steps.log" || rc=$?
# Keep the independent ten-line cycle summary stable. Only these three loss markers go to the job log.
if [[ -f "$BA_RELOAD_HOME/loss.log" ]]; then cat "$BA_RELOAD_HOME/loss.log"; fi
if ((rc != 0)) || grep -q '^BA_BOT_FAIL ' "$out/steps.log"; then
  awk '
    /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
    match($0, /HostedBotReload.java:[0-9]+(: error:)?/) {print substr($0, RSTART, RLENGTH)}
    match($0, /[A-Za-z]+(Error|Exception):/) {print substr($0, RSTART, RLENGTH)}
    END {printf "BA_BOT_LAUNCH oom=%d\n", oom}
  ' "$BA_RELOAD_HOME/launch.log" | tail -20
  echo "::error::Optional bot reload experiment failed (exit $rc)"
  exit 1
fi
[[ $(grep -Fxc 'BA_BOT_RELOAD PASS guns=2 shots=130 requests=6 completed=6 resupplies=0 quiet=20' "$out/steps.log") == 1 ]]
[[ $(grep -c '^BA_BOT_CYCLE ' "$out/steps.log") == 6 ]]

# Independently reconcile the two contiguous traces before retaining a pass.
python3 -B - "$out" "$BA_RELOAD_HOME/loss.log" <<'PY' | tee -a "$out/steps.log"
from pathlib import Path
import re
import sys

def require(ok, why):
    if not ok:
        raise SystemExit("Invalid bot reload observation: " + why)

loss = Path(sys.argv[2])
require(loss.is_file(), "missing interruption and casualty trial")
markers = loss.read_text().splitlines()
require(len(markers) == 3, "loss marker count")
start = re.fullmatch(r"BA_BOT_LOSS start=(\d+) due=(\d+) native=2 mag=29 chamber=1 reserve=35", markers[0])
wave = re.fullmatch(r"BA_BOT_LOSS wave=(\d+) draw=INTERRUPTED replacements=1", markers[1])
require(start and wave and int(start[2]) == int(wave[1]) == (int(start[1]) // 5 + 1) * 5 + 80,
        "casualty processing and replacement deadline")
require(markers[2] == "BA_BOT_LOSS PASS scripted=true drawInterrupted=1 deaths=1 ticketsSpent=1 "
        "replacements=1 delay=80 quiet=20 shots=0", "interruption outcome")

root = Path(sys.argv[1])
traces = {"tacz:m4a1": [], "tacz:ak47": []}
for line in (root / "observations.txt").read_text().splitlines():
    tag, gun, tick, mag, chamber, reserve, busy, phase, shots, requests, completed = line.split()
    require(tag == "BA_BOT_ROW" and gun in traces and busy in {"true", "false"}, "format")
    traces[gun].append((int(tick), int(mag), int(chamber), int(reserve), busy == "true",
                        phase, int(shots), int(requests), int(completed)))
require([r[0] for r in traces["tacz:m4a1"]] == [r[0] for r in traces["tacz:ak47"]], "tick alignment")
for gun, trace in traces.items():
    require(20 < len(trace) < 1500 and trace[0][1:] == (29, 1, 35, False, "READY", 0, 0, 0), "initial inventory")
    prior = trace[0]
    native = set()
    cycles = []
    for i, row in enumerate(trace):
        tick, mag, chamber, reserve, busy, phase, shots, requests, completed = row
        require(tick == trace[0][0] + i and phase in {"READY", "WAITING", "RELOADING", "DEPLETED"}, "timeline")
        require(0 <= mag <= 30 and chamber in (0, 1) and 0 <= reserve <= prior[3]
                and mag + chamber + reserve + shots == 65, "inventory")
        require(shots - prior[6] in (0, 1) and (shots == prior[6] or prior[5] == "READY"), "shot")
        require(0 <= completed <= requests <= 3 and requests - completed <= 1
                and requests - prior[7] in (0, 1) and completed - prior[8] in (0, 1), "requests")
        require((phase == "RELOADING") == (requests == completed + 1), "pending reload")
        if requests > prior[7]:
            start = [(1, 28, 1, 35), (32, 0, 0, 33), (62, 0, 0, 3)][requests - 1]
            require(not busy and (shots, mag, chamber, reserve) == start, "request inventory")
        if reserve != prior[3]:
            require(prior[5] == "RELOADING", "unrequested transfer")
        if busy:
            require(phase == "RELOADING", "native state")
            native.add(requests)
        if completed > prior[8]:
            require(completed in native and phase == "READY" and not busy, "completion")
            cycles.append((shots, mag, chamber, reserve))
        prior = row
    require(cycles == [(1, 30, 1, 33), (32, 29, 1, 3), (62, 2, 1, 0)], "reload sequence")
    require(all(r[1:] == (0, 0, 0, False, "DEPLETED", 65, 3, 3) for r in trace[-20:]), "depletion")
    print("BA_BOT_TRACE gun=%s ticks=%s shots=65 native=3 conserved=true" % (gun, len(trace)))
print("BA_BOT_CHECK PASS synthetic=true rifles=2 cycles=6")
PY
