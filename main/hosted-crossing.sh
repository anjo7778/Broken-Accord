#!/usr/bin/env bash
# One fresh single-player client per loadout on GitHub Actions.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected standalone or mods}
[[ "$variant" == standalone || "$variant" == mods ]]
mode=${2:-ordinary}
[[ "$mode" == ordinary || "$mode" == respawn ]]
export BA_CROSSING_RESPAWN=false
if [[ "$mode" == respawn ]]; then export BA_CROSSING_RESPAWN=true; fi
export BA_CLIENT_HOME BA_CROSSING=true BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
unset BA_RAGDOLL_COMBAT BA_GAIT BA_SQUAD_DEPLOY BA_CAPACITY BA_CAPACITY_SEARCH BA_DEADLINE_MODE
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
out="$PWD/evidence/crossing-$variant"
mkdir -p "$PWD/evidence"
mkdir "$out" "$BA_CLIENT_HOME/frames"
args=(-PbaClientSmoke)
if [[ "$variant" == mods ]]; then
  bash ci/mods.sh
  args+=("-PcompatDir=$RUNNER_TEMP/compat")
fi
cat > "$BA_CLIENT_HOME/options.txt" <<'OPTIONS'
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
rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --console=plain --max-workers=2 "${args[@]}" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {print substr($0, index($0, "BA_CLIENT ")); fflush()}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_CROSS_LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|CROSS ABORT|COMBAT_OBS|CONTROL|ISOLATED) ' "$out/steps.log"; then
  echo "::error::Player crossing failed (exit $rc)"
  exit 1
fi
python3 -B - "$out/steps.log" "$variant" "$mode" <<'PY'
from pathlib import Path
import sys

lines = Path(sys.argv[1]).read_text().splitlines()
rifle = sys.argv[2] == "mods"
replacement = sys.argv[3] == "respawn"
deaths = [line for line in lines if line.startswith("BA_CLIENT DEATH ")]
if len(deaths) != (2 if replacement else 0) or any(not line.endswith(" cause=mob") for line in deaths):
    raise SystemExit("Unexpected player deaths")
if replacement and lines.count("BA_CLIENT PLAYER PASS scripted=true roles=NATO,EDC allyBlocked=2 enemyHurt=2 deaths=2 respawns=2 ticketCosts=1,0 duplicateKits=0") != 1:
    raise SystemExit("Missing scripted death and recovery checks")
if lines.count("BA_CROSS_LAUNCH oom=0") != 1:
    raise SystemExit("Missing clean launch")
rows = [line.split()[2:] for line in lines if line.startswith(("BA_CLIENT CROSS ", "BA_CLIENT LIFE "))]
orders = [dict(field.split("=", 1) for field in line.split()[2:])
          for line in lines if line.startswith("BA_CLIENT ORDER ")]
results = [dict(field.split("=", 1) for field in line.split()[2:])
           for line in lines if line.startswith("BA_CLIENT ORDER_RESULT ")]
def take(label, side, match):
    if not rows or rows[0][0] != label:
        raise SystemExit("Expected " + label + " for " + side)
    row = dict(field.split("=", 1) for field in rows.pop(0)[1:])
    if row["side"] != side or int(row["match"]) != match:
        raise SystemExit("Wrong crossing identity")
    return row

for match, side in enumerate(("NATO", "EDC"), 1):
    if replacement:
        block = take("BLOCK", side, match)
        dead = take("DEAD", side, match)
        life = take("REPLACED", side, match)
        if not (block["held"] == "1" and block["owner"] == "true" and block["fired"] == "0"
                and block["ammo"] == ("30" if rifle else "0")
                and dead["presence"] == "DEAD" and dead["deaths"] == "1"
                and life["sameUuid"] == life["changedObject"] == "true"
                and int(life["tickets"]) == (29 if side == "NATO" else 30) and life["setupHits"] == "2"):
            raise SystemExit("Incomplete replacement for " + side)
    start = take("START", side, match)
    if not (start["rifle"] == str(rifle).lower() and start["bots"] == "1"
            and start["distance"] == "10" and start["ammo"] == ("30" if rifle else "0")):
        raise SystemExit("Unexpected setup for " + side)
    held = moving = 0
    holds = []
    while rows and rows[0][0] == "HOLD":
        hold = take("HOLD", side, match)
        if not (hold["ammo"] == start["ammo"] and hold["owner"] == "true"
                and hold["reason"] in ("FRIENDLY_CROSSING", "FRIENDLY_IN_LANE")
                and hold["faults"] == hold["fallbacks"] == "0"):
            raise SystemExit("Invalid held shot for " + side)
        holds.append(hold)
        held += 1
        if hold["moving"] == "true" and min(int(hold["stepMm"]), int(hold["knownMm"])) >= 20:
            moving += 1
    if replacement:
        sampled = take("SAMPLED", side, match)
    end = take("PASS", side, match)
    if replacement and not (sampled["fresh"] == "true" and int(sampled["moving"]) >= moving > 0
                            and sampled["clears"] == end["clears"]
                            and int(sampled["samples"]) == held + int(end["clears"])):
        raise SystemExit("Unproven replacement lane for " + side)
    if replacement:
        count = int(sampled["samples"])
        current, orders = orders[:count], orders[count:]
        outcomes, results = results[:count], results[count:]
        if len(current) != count or len(outcomes) != count or not current:
            raise SystemExit("Missing replacement orders for " + side)
        origin = int(current[0]["zMm"]) - int(current[0]["offsetMm"])
        last = -1
        fired = 0
        first = None
        for i, order in enumerate(current):
            waited = i < held
            tick = int(order["tick"])
            if not (order["side"] == side and int(order["match"]) == match and int(order["index"]) == i + 1
                    and tick > last and order["upright"] == "true"
                    and abs(int(order["zMm"]) - int(order["offsetMm"]) - origin) <= 1
                    and order["decision"] == ("WAIT" if waited else "CLEAR")):
                raise SystemExit("Wrong order, pose or position for " + side)
            last = tick
            result = outcomes[i]
            total = int(result["shots"]) + int(result["arrows"])
            if (any(result[key] != order[key] for key in ("side", "match", "index", "tick"))
                    or total - fired not in (0, 1) or (waited and total)
                    or int(result["arrows" if rifle else "shots"]) != 0
                    or int(order["ammo"]) != (30 - fired if rifle else 0)
                    or int(result["ammo"]) != (30 - total if rifle else 0)):
                raise SystemExit("Weapon result differs from order for " + side)
            if first is None and total:
                first = order
            fired = total
            if waited and any(order[key] != holds[i][key] for key in ("stepMm", "knownMm", "offsetMm", "ammo")):
                raise SystemExit("Held sample changed during order for " + side)
            if i == held and (order["ammo"] != start["ammo"] or int(order["offsetMm"]) <= 300):
                raise SystemExit("Unproven first clear for " + side)
        if first is None or fired != int(end["shots"]) + int(end["arrows"]):
            raise SystemExit("Missing or unmatched first discharge for " + side)
        clear = current[held]
        print("BA_LANE_DISCHARGE", f"side={side} match={match}",
              f"clearTick={clear['tick']} clearOffsetMm={clear['offsetMm']}",
              f"fireTick={first['tick']} fireOffsetMm={first['offsetMm']}",
              f"delayTicks={int(first['tick']) - int(clear['tick'])}")
    shots, arrows = int(end["shots"]), int(end["arrows"])
    if not (held == int(end["held"]) >= moving == int(end["movingHolds"]) > 0
            and int(end["steps"]) > 0 and end["rifle"] == start["rifle"] and end["before"] == start["ammo"]
            and int(end["clears"]) >= shots + arrows > 0 and int(end["hits"]) > 0 and float(end["damage"]) > 0
            and end["faults"] == end["fallbacks"] == end["rechecks"] == "0"
            and end["released"] == end["cleaned"] == "true"):
        raise SystemExit("Incomplete crossing proof for " + side)
    if rifle:
        if arrows or int(end["after"]) != 30 - shots or end["arrowSeen"] != "false":
            raise SystemExit("Wrong rifle usage")
    elif shots or end["after"] != "0" or end["arrowSeen"] != "true":
        raise SystemExit("Expected tracked arrow")
if results or orders or rows != [["END", "matches=2", "released=true", "cleaned=true"]]:
    raise SystemExit("Missing crossing cleanup or extra rows")
PY
