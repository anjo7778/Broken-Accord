#!/usr/bin/env bash
# Optional GitHub-hosted diagnostic, run from the repository root. Local targeting in both arms.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
size=${1:?expected 2 or 8}
[[ "$size" == 2 || "$size" == 8 ]]
export BA_SQUAD_HOME BA_SQUAD_LAYOUT BA_SQUAD_LOADOUT
BA_SQUAD_LOADOUT=${3:-standalone}
BA_SQUAD_LAYOUT=${2:-symmetric}
[[ "$BA_SQUAD_LAYOUT" == symmetric || ( "$size" == 8 && "$BA_SQUAD_LAYOUT" == approach ) ]]
BA_SQUAD_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-squad-XXXXXXXX")
out="$PWD/evidence/squad-$size"
if [[ "$BA_SQUAD_LAYOUT" == approach ]]; then out="$out-approach"; fi
args=("-PbaSquadTrial=$size")
if [[ "$BA_SQUAD_LOADOUT" == mods ]]; then
  [[ "$size" == 8 && "$BA_SQUAD_LAYOUT" == symmetric ]]
  bash ci/mods.sh
  args+=("-PcompatDir=$RUNNER_TEMP/compat")
  out="$out-mods"
else
  [[ "$BA_SQUAD_LOADOUT" == standalone ]]
fi
mkdir -p "$PWD/evidence"
mkdir "$out"
rc=0
(
  cd main
  timeout -k 30s 14m bash gradlew --no-daemon --console=plain --max-workers=2 "${args[@]}" runGameTestServer
) 2>&1 | tee "$BA_SQUAD_HOME/launch.log" | awk '
  match($0, /BA_SQUAD (TERRAIN|LOADOUT|BASE|SCORE|CONTROL|START|OBSERVED|CLEAN|PASS) [A-Za-z0-9=_ ]+$/) {print substr($0,RSTART); fflush()}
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
python3 -B - "$log" "$size" "$BA_SQUAD_LAYOUT" "$BA_SQUAD_LOADOUT" <<'PY'
from pathlib import Path
import sys

lines = Path(sys.argv[1]).read_text().splitlines()
def once(tag):
    rows = [line for line in lines if line.startswith("BA_SQUAD " + tag + " ")]
    if len(rows) != 1:
        raise SystemExit("Missing or duplicate " + tag)
    return rows[0].split(" ", 2)[2]

rifle = sys.argv[4] == "mods"
if once("LOADOUT") != f"rifle={str(rifle).lower()} paceMillis={50 if rifle else 0} targeting=local":
    raise SystemExit("Incorrect squad loadout or pacing")
blocks = 30 if sys.argv[3] == "approach" else 0
if once("TERRAIN") != f"layout={sys.argv[3]} posts=2 screenBlocks={blocks}":
    raise SystemExit("Wrong arena layout")
start, seen, passed = once("START"), once("OBSERVED"), once("PASS")
s = dict(token.split("=") for token in seen.split())
control = dict(token.split("=") for token in once("CONTROL").split())
if once("BASE") != f"bots={sys.argv[2]} match={control['match']} sectors=2 tickets=30 seconds=35":
    raise SystemExit("Mismatched control setup")
if (control["match"] == s["match"] or control["bots"] != sys.argv[2] or control["cleaned"] != "true"
        or control["winner"] not in ("NATO", "EDC") or control["scans"] != control["orders"]
        or min(int(control[key]) for key in ("orders", "hits")) <= 0
        or once("CLEAN") != f"match={s['match']} cleaned=true"):
    raise SystemExit("Invalid control, repeated match or incomplete cleanup")
scores = [dict(token.split("=") for token in line.split()[2:]) for line in lines if line.startswith("BA_SQUAD SCORE ")]
if len(scores) != int(s["seconds"]) + int(control["seconds"]):
    raise SystemExit("Extra or missing scoring samples")
for arm, summary in (("control", control), ("squad", s)):
    if (int(summary["shots" if rifle else "arrows"]) <= 0 or summary["arrows" if rifle else "shots"] != "0"
            or summary["weaponFallbacks"] != "0" or int(summary["waits"]) < 0):
        raise SystemExit("Unexpected combat loadout for " + arm)
    rows = [row for row in scores if row["arm"] == arm]
    if not rows or len(rows) != int(summary["seconds"]):
        raise SystemExit("Missing score trace for " + arm)
    for second, row in enumerate(rows, 1):
        if (row["match"] != summary["match"] or int(row["tick"]) != 20 * second
                or not (0 <= int(row["edc"]) <= int(row["edcAlive"]) <= int(sys.argv[2]))
                or not (0 <= int(row["nato"]) <= int(sys.argv[2]))
                or int(row["edcAlive"]) + int(row["edcPending"]) > int(sys.argv[2])
                or (int(row["nextEdcIn"]) > 0) != (int(row["edcPending"]) > 0)):
            raise SystemExit("Invalid on-point or defender counts for " + arm)
    contested = sum(int(row["nato"]) > 0 and int(row["edc"]) > 0 for row in rows)
    if contested != int(summary["contestedSeconds"]) or max(int(row["points"]) for row in rows) != int(summary["peakPoints"]):
        raise SystemExit("Score summary differs from live samples for " + arm)
if start != f"bots={sys.argv[2]} match={s['match']} sectors=2 tickets=30 seconds=35" or s["bots"] != sys.argv[2]:
    raise SystemExit("Squad trial identity mismatch")
if passed != seen + " cleaned=true" or s["winner"] not in ("NATO", "EDC") or s["closed"] != "true":
    raise SystemExit("Missing outcome or cleanup")
for key in "match passes natoOrders edcOrders natoMoved edcMoved natoReached edcReached peakPoints probes totalNanos maxNanos localTargets hits deaths".split():
    if int(s[key]) <= 0:
        raise SystemExit("Nonpositive " + key)
if (int(s["natoOrders"]) + int(s["edcOrders"]) != int(s["orders"]) or s["scans"] != s["orders"]
        or int(s["maxNanos"]) > int(s["totalNanos"]) or s["fallbacks"] != "0" or s["retained"] != "0"):
    raise SystemExit("Invalid controller accounting")
PY
