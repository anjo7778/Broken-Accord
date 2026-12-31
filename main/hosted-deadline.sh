#!/usr/bin/env bash
# One isolated server or one pinned graphical client on GitHub Actions, from the repository root.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
export BA_DEADLINE_MODE=${1:?expected server or client}
[[ "$BA_DEADLINE_MODE" == server || "$BA_DEADLINE_MODE" == client ]]
out="$PWD/evidence/deadline-$BA_DEADLINE_MODE"
mkdir -p "$PWD/evidence"
mkdir "$out"
args=(-PbaSectorDeadline)
if [[ "$BA_DEADLINE_MODE" == server ]]; then
  export BA_DEADLINE_HOME
  BA_DEADLINE_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-deadline-XXXXXXXX")
  home="$BA_DEADLINE_HOME"
  launch=(bash gradlew)
  task=runGameTestServer
else
  export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
  export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
  unset BA_RAGDOLL_COMBAT BA_CROSSING BA_CAPACITY BA_CAPACITY_SEARCH BA_SQUAD_DEPLOY BA_GAIT
  BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-isolated-XXXXXXXX")
  home="$BA_CLIENT_HOME"
  mkdir "$home/frames"
  bash ci/mods.sh
  args+=(-PbaClientSmoke "-PcompatDir=$RUNNER_TEMP/compat")
  launch=(xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew)
  task=runClient
  cat > "$home/options.txt" <<'OPTIONS'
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
fi
rc=0
(
  cd main
  timeout -k 30s 16m "${launch[@]}" --no-daemon --console=plain --max-workers=2 "${args[@]}" "$task"
) 2>&1 | tee "$home/launch.log" | awk '
  match($0, /BA_DEADLINE (START|SCORE|TRANSFER|RESTORED|END|PASS) [A-Za-z0-9_= ]+$/) {print substr($0,RSTART); fflush()}
  /BA_CLIENT / {print substr($0,index($0,"BA_CLIENT ")); fflush()}
  /All 5 required tests passed/ {print "BA_CLOCK TESTS count=5"}
  /^BA_GAME_TEST PASS / {print "BA_CLOCK BASELINE bots"}
  /^BA_LIFECYCLE PASS / {print "BA_CLOCK BASELINE lifecycle"}
  /BA_VOLLEY PASS compat=/ {print "BA_CLOCK BASELINE volley"}
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 12) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_CLOCK LAUNCH oom=%d\n", oom}
' | tee "$out/steps.log" || rc=$?
if [[ "$BA_DEADLINE_MODE" == client ]]; then
  shopt -s nullglob
  frames=("$home"/frames/deadline-*.png)
  if (( ${#frames[@]} )); then
    cp "${frames[@]}" "$out/"
    java -Djava.awt.headless=true main/src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java --deadline "$out"/deadline-*.png
  fi
fi
if ((rc != 0)) || grep -Eq '^BA_CLIENT (FAIL|DEATH|CROSS|COMBAT_OBS|CONTROL|ISOLATED|CAPACITY|SQUAD|GAIT) ' "$out/steps.log"; then
  echo "::error::Deadline trial failed ($BA_DEADLINE_MODE, exit $rc)"
  exit 1
fi
python3 -B - "$out" "$BA_DEADLINE_MODE" <<'PY' | tee -a "$out/steps.log"
import sys
from pathlib import Path

out, mode = Path(sys.argv[1]), sys.argv[2]
lines = (out / "steps.log").read_text().splitlines()
def check(condition, message):
    if not condition:
        raise SystemExit(message)

check(lines.count("BA_CLOCK LAUNCH oom=0") == 1, "Unclean deadline launch")
rows = [line for line in lines if line.startswith("BA_DEADLINE ")]
client = [line for line in lines if line.startswith("BA_CLIENT DEADLINE ")]
check(len(rows) == (49 if mode == "server" else 48), "Missing fixture evidence")
ids = []
def need(row):
    check(rows and rows.pop(0) == "BA_DEADLINE " + row, "Expected " + row)

for arm in ["capture", "miss"]:
    match = int(rows[0].split()[3].split("=")[1])
    check(match > 0 and match not in ids, "Stale match")
    ids.append(match)
    tag = f"arm={arm} match={match}"
    need(f"START {tag} bots=3 tickets=30 seconds=10 sectors=2")
    for second in range(1, 21):
        tick = 20 * second
        sector = 1 if tick <= 200 else 2
        local = second - (sector - 1) * 10
        count = 0 if local <= 6 else 2 if arm == "miss" and tick == 400 else 3
        points = max(0, (local - 6) * 3) - (1 if count == 2 else 0)
        remaining = 10 if tick == 200 else 10 - local
        tickets = 30 if tick < 200 else 35
        need(f"SCORE {tag} tick={tick} sector={sector} nato={count} edc=0 points={points} seconds={remaining} tickets={tickets}")
        if tick == 200:
            need(f"TRANSFER {tag} tick=200 sector=2 points=0 seconds=10 tickets=35 live=0 due=220")
        if tick == 220:
            need(f"RESTORED {tag} tick=220 live=6 spawns=12")
    winner, reason, taken = ("NATO", "captured", 2) if arm == "capture" else ("EDC", "timeout", 1)
    need(f"END {tag} tick=400 winner={winner} reason={reason} points={points} seconds=0 tickets=35 soldiers=0 arrows=0")
    if mode == "client":
        for phase, low, high in [("first", 180, 199), ("transfer", 200, 219), ("last", 380, 399), ("result", 400, 400)]:
            prefix = f"BA_CLIENT DEADLINE FRAME match={match} phase={phase} "
            check(client and client[0].startswith(prefix), "Missing " + prefix)
            data = dict(p.split("=") for p in client.pop(0)[len(prefix):].split())
            name = f"deadline-{arm}-{match}-{phase}.png"
            check(low <= int(data["tick"]) <= high and int(data["sinceScoreMs"]) >= 0
                  and data["file"] == name and (out / name).is_file(), "Invalid frame " + name)
        check(client and client.pop(0) == f"BA_CLIENT DEADLINE RESULT match={match} winner={winner} taken={taken} seconds=20 staged=true",
              "Invalid result")
if mode == "server":
    need(f"PASS capture={ids[0]} miss={ids[1]}")
    for marker in ["TESTS count=5", "BASELINE bots", "BASELINE lifecycle", "BASELINE volley"]:
        check(lines.count("BA_CLOCK " + marker) == 1, "Missing " + marker)
else:
    check(client == ["BA_CLIENT DEADLINE PASS matches=2 frames=8 released=true"]
          and len(list(out.glob("*.png"))) == 8, "Incomplete client replay")
print(f"BA_CLOCK PASS mode={mode} capture={ids[0]} miss={ids[1]} scores=40 staged=true")
PY
