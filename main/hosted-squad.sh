#!/usr/bin/env bash
# Optional GitHub-hosted diagnostic, run from the repository root. No gameplay or targeting addons.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
size=${1:?expected 2 or 8}
[[ "$size" == 2 || "$size" == 8 ]]
export BA_SQUAD_HOME
BA_SQUAD_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-squad-XXXXXXXX")
out="$PWD/evidence/squad-$size"
mkdir -p "$PWD/evidence"
mkdir "$out"
rc=0
(
  cd main
  timeout -k 30s 14m bash gradlew --no-daemon --console=plain --max-workers=2 "-PbaSquadTrial=$size" runGameTestServer
) 2>&1 | tee "$BA_SQUAD_HOME/launch.log" | awk '
  match($0, /BA_SQUAD (START|OBSERVED|PASS) [A-Za-z0-9=_ ]+$/) {print substr($0,RSTART); fflush()}
  /All 5 required tests passed/ {print "BA_SQUAD TESTS count=5"}
  /^BA_GAME_TEST PASS / {print "BA_SQUAD BASELINE bots"}
  /^BA_LIFECYCLE PASS / {print "BA_SQUAD BASELINE lifecycle"}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_SQUAD LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
log="$out/steps.log"
if ((rc != 0)); then echo "::error::Squad trial failed (exit $rc)"; exit 1; fi
for marker in "TESTS count=5" "BASELINE bots" "BASELINE lifecycle" "LAUNCH oom=0"; do
  [[ $(grep -Fxc "BA_SQUAD $marker" "$log") == 1 ]]
done
python3 - "$log" "$size" <<'PY'
from pathlib import Path
import sys

lines = Path(sys.argv[1]).read_text().splitlines()
def once(tag):
    rows = [line for line in lines if line.startswith("BA_SQUAD " + tag + " ")]
    if len(rows) != 1:
        raise SystemExit("Missing or duplicate " + tag)
    return rows[0].split(" ", 2)[2]

start, seen, passed = once("START"), once("OBSERVED"), once("PASS")
s = dict(token.split("=") for token in seen.split())
if start != f"bots={sys.argv[2]} match={s['match']} sectors=2 tickets=30 seconds=35" or s["bots"] != sys.argv[2]:
    raise SystemExit("Squad trial identity mismatch")
if passed != seen + " cleaned=true" or s["winner"] not in ("NATO", "EDC") or s["closed"] != "true":
    raise SystemExit("Missing outcome or cleanup")
for key in "match passes natoOrders edcOrders natoMoved edcMoved natoReached edcReached peakPoints probes totalNanos maxNanos localTargets arrows hits deaths".split():
    if int(s[key]) <= 0:
        raise SystemExit("Nonpositive " + key)
if (int(s["natoOrders"]) + int(s["edcOrders"]) != int(s["orders"]) or s["scans"] != s["orders"]
        or int(s["maxNanos"]) > int(s["totalNanos"]) or s["fallbacks"] != "0" or s["retained"] != "0"):
    raise SystemExit("Invalid controller accounting")
PY
