#!/usr/bin/env bash
# Run from the repository root in separate hosted jobs, one fresh checkout per loadout.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected standalone or mods}
[[ "$variant" == standalone || "$variant" == mods ]]
export BA_LANE_HOME
BA_LANE_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-lane-XXXXXXXX")
out="$PWD/evidence/lane-$variant"
mkdir -p "$PWD/evidence"
mkdir "$out"
args=(-PbaLaneTrial)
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
  /All 6 required tests passed/ {print "BA_LANE TESTS count=6"}
  /^BA_GAME_TEST PASS / {print "BA_LANE BASELINE bots"}
  /^BA_LIFECYCLE PASS / {print "BA_LANE BASELINE lifecycle"}
  /BA_VOLLEY PASS compat=/ {print "BA_LANE BASELINE volley"}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_LANE LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
if ((rc != 0)); then echo "::error::Lane trial failed (exit $rc)"; exit 1; fi
python3 -B - "$out/steps.log" "$variant" <<'PY'
from pathlib import Path
import sys

lines = Path(sys.argv[1]).read_text().splitlines()
rifle = sys.argv[2] == "mods"
for marker in ("TESTS count=6", "BASELINE bots", "BASELINE lifecycle", "BASELINE volley", "LAUNCH oom=0"):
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
PY
