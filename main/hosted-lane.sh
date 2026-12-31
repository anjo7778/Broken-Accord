#!/usr/bin/env bash
# Run from the repository root in separate hosted jobs, one fresh checkout per loadout.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected standalone or mods}
[[ "$variant" == standalone || "$variant" == mods ]]
mode=${2:-stationary}
[[ "$mode" == stationary || "$mode" == pair ]]
export BA_LANE_HOME
BA_LANE_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-lane-XXXXXXXX")
out="$PWD/evidence/lane-$variant"
if [[ "$mode" == pair ]]; then out="$PWD/evidence/lane-pair-$variant"; fi
mkdir -p "$PWD/evidence"
mkdir "$out"
args=(-PbaLaneTrial)
if [[ "$mode" == pair ]]; then args+=(-PbaLanePair); fi
if [[ "$variant" == mods ]]; then
  bash ci/mods.sh
  args+=("-PcompatDir=$RUNNER_TEMP/compat")
fi
rc=0
(
  cd main
  timeout -k 30s 14m bash gradlew --no-daemon --console=plain --max-workers=2 "${args[@]}" runGameTestServer
) 2>&1 | tee "$BA_LANE_HOME/launch.log" | awk '
  match($0, /BA_LANE (START|HOLD|PASS|INCOMPLETE) [A-Za-z0-9_=. ]+$/) {print substr($0,RSTART); fflush()}
  match($0, /BA_LANE_PAIR (START|HOLD|RECHECK|REPLACED|RESULT|CLEAN) [A-Za-z0-9_= -]+$/) {print substr($0,RSTART); fflush()}
  /All 6 required tests passed/ {print "BA_LANE TESTS count=6"}
  /All 7 required tests passed/ {print "BA_LANE TESTS count=7"}
  /^BA_GAME_TEST PASS / {print "BA_LANE BASELINE bots"}
  /^BA_LIFECYCLE PASS / {print "BA_LANE BASELINE lifecycle"}
  /BA_VOLLEY PASS compat=/ {print "BA_LANE BASELINE volley"}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_LANE LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
if ((rc != 0)); then echo "::error::Lane trial failed (exit $rc)"; exit 1; fi
python3 -B - "$out/steps.log" "$variant" "$mode" <<'PY' | tee -a "$out/steps.log"
from pathlib import Path
import sys

lines = Path(sys.argv[1]).read_text().splitlines()
rifle = sys.argv[2] == "mods"
pair = sys.argv[3] == "pair"
for marker in ("TESTS count=" + ("7" if pair else "6"), "BASELINE bots", "BASELINE lifecycle", "BASELINE volley", "LAUNCH oom=0"):
    if lines.count("BA_LANE " + marker) != 1:
        raise SystemExit("Missing or duplicate " + marker)

matches = set()
for side in ("NATO", "EDC"):
    rows = [line.split() for line in lines if line.startswith("BA_LANE ") and "side=" + side in line.split()]
    if [row[1] for row in rows] != ["START", "HOLD", "PASS"]:
        raise SystemExit("Incomplete sequence for " + side)
    start, hold, end = (dict(token.split("=", 1) for token in row[2:]) for row in rows)
    if not (start["match"] == hold["match"] == end["match"] and int(end["match"]) > 0
            and start["rifle"] == end["rifle"] == str(rifle).lower()
            and len({start["shooter"], start["ally"], start["enemy"]}) == 3):
        raise SystemExit("Mismatched lane identities for " + side)
    matches.add(end["match"])
    if not (hold["ally"] == start["ally"] and hold["reason"] == "FRIENDLY_IN_LANE"
            and hold["waits"] == end["held"] and int(end["held"]) >= 6
            and start["ammo"] == hold["ammo"] == end["before"] == ("30" if rifle else "0")
            and hold["faults"] == hold["fallbacks"] == end["fallbacks"] == end["rechecks"] == "0"):
        raise SystemExit("Shot hold or ammo mismatch for " + side)
    shots, arrows = int(end["shots"]), int(end["arrows"])
    checks = int(end["rifleChecks" if rifle else "bowChecks"])
    if not (checks >= int(end["held"]) + int(end["clears"]) and int(end["clears"]) >= shots + arrows > 0
            and end["bowChecks" if rifle else "rifleChecks"] == "0"
            and int(end["hits"]) > 0 and float(end["damage"]) > 0 and end["cleaned"] == "true"):
        raise SystemExit("No verified clearance and damage for " + side)
    if rifle:
        if arrows or end["arrowSeen"] != "false" or int(end["after"]) != 30 - shots:
            raise SystemExit("Unexpected rifle discharge for " + side)
    elif shots or end["arrowSeen"] != "true" or end["after"] != "0":
        raise SystemExit("Expected a tracked bow projectile for " + side)
if len(matches) != 2:
    raise SystemExit("Expected two independent matches")

if pair:
    def records(kind):
        return [dict(token.split("=", 1) for token in line.split()[2:])
                for line in lines if line.startswith("BA_LANE_PAIR " + kind + " ")]
    starts, results, clean = (records(k) for k in ("START", "RESULT", "CLEAN"))
    if [len(starts), len(results), len(clean)] != [2, 2, 2]:
        raise SystemExit("Incomplete matched lane comparison")
    for i, guarded in enumerate(("false", "true")):
        start, row, end = starts[i], results[i], clean[i]
        if not (start["guarded"] == row["guarded"] == end["guarded"] == guarded
                and start["match"] == row["match"] == end["match"] and row["match"] not in matches
                and start["rifle"] == row["rifle"] == str(rifle).lower()
                and start["bots"] == "8" and start["tickets"] == "30" and start["seconds"] == "35"
                and row["failures"] == row["weaponFallbacks"] == row["rechecks"] == "0"
                and row["winner"] in ("NATO", "EDC") and end["released"] == "true"
                and all(int(row[k]) > 0 for k in ("nato", "edc", "hits", "deaths", "replacements", "attemptP95Ns"))
                and row["shots"] == row["ammoSpent"] and int(row["shots" if rifle else "arrows"]) > 0
                and row["arrows" if rifle else "shots"] == "0"):
            raise SystemExit("Invalid lane control or treatment")
        matches.add(row["match"])
    ctrl, live = results
    if not (ctrl["checks"] == ctrl["totalNs"] == ctrl["checkedIds"] == "0"
            and live["attempts"] == live["checks"] and int(live["checkedIds"]) >= int(live["checks"])
            and int(live["inLane"]) + int(live["crossing"]) > 0 and int(live["resumed"]) > 0
            and int(live["returnsChecked"]) > 0 and int(live["totalNs"]) >= int(live["maxNs"]) >= int(live["p95Ns"]) > 0
            and any(r["match"] == live["match"] and r["fired"] == "0" and r["before"] == r["after"]
                    and r["shooter"] != r["blocker"] for r in records("HOLD"))
            and any(r["match"] == live["match"] and r["prior"] != r["current"]
                    and r["newPresent"] == r["oldAbsent"] == "true" for r in records("REPLACED"))):
        raise SystemExit("Missing lane timing, obstruction or replacement evidence")
    print("BA_LANE_PAIR PASS independent=true guarded=true cleaned=true")
PY
