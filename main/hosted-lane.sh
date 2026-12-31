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
  match($0, /BA_LANE_PAIR (START|HOLD|RECHECK|REPLACED|RESULT|CLEAN|DELAY|CONTACT|UNKNOWN|AUDIT) [A-Za-z0-9_= ,-]+$/) {print substr($0,RSTART); fflush()}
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
    def check_arm(row, guarded):
        def take(name):
            return [item for item in records(name) if item["match"] == row["match"]]
        audit, = take("AUDIT")
        contacts, unknown, delays = take("CONTACT"), take("UNKNOWN"), take("DELAY")
        if not (audit["guarded"] == row["guarded"] and audit["released"] == "true"
                and audit["failures"] == "0" and audit["attempts"] == row["attempts"]
                and audit["shots"] == row["shots" if rifle else "arrows"]
                and int(audit["linkedShots"]) + int(audit["unobserved"]) == int(audit["shots"])
                and int(audit["spawned"]) >= int(audit["linkedShots"])
                and 0 <= int(audit["firstShot"]) <= 1400
                and int(audit["unknown"]) == len(unknown)
                and int(audit["contacts"]) == int(row["contacts"]) == len(contacts) + len(unknown)):
            raise SystemExit("Broken projectile or attempt accounting")
        # TaCZ may emit outside the synchronous launch call. Never infer a UUID from the last shooter.
        if not rifle and (int(audit["unobserved"]) or unknown or int(audit["spawned"]) != int(audit["shots"])):
            raise SystemExit("Missing live arrow attribution")
        unique = {}
        for hit in contacts:
            key, seq = hit["projectile"], int(hit["seq"])
            if not (0 < seq <= int(row["attempts"]) and 0 <= int(hit["launch"]) <= int(hit["tick"])
                    and hit["shooter"] != hit["victim"] and hit["distinct"] == str(key not in unique).lower()
                    and seq == unique.setdefault(key, seq)):
                raise SystemExit("Ambiguous contact")
            for field in ("muzzle", "velocity", "directPos", "hitLower", "hitUpper", "intended", "aim",
                          "lower", "upper", "motion"):
                if hit[field] == "na" and ((not guarded and field in ("intended", "aim"))
                                            or field in ("lower", "upper", "motion")):
                    continue
                if len([int(n) for n in hit[field].split(",")]) != 3:
                    raise SystemExit("Incomplete projectile vector")
        if len(unique) != int(audit["unique"]):
            raise SystemExit("Bad distinct projectile count")
        # Expand each consecutive wait run. A weapon can clear the lane but still be on cooldown.
        to_clear, to_shot, terminal = [], [], []
        ids = set()
        shots = set()
        count = 0
        for group in delays:
            first, last, n, clear, end, seq, fired = [int(group[k]) for k in
                ("first", "last", "waits", "clear", "end", "seq", "firedSeq")]
            if not (0 < seq <= int(row["attempts"]) and seq not in ids and n > 0
                    and last - first == (n - 1) * 5 and 0 <= first <= last <= end
                    and group["shooter"] != group["blocker"] and group["sector"] in ("1", "2")
                    and group["reason"] in ("SHOT", "DEATH", "TRANSFER", "REMOVED", "END")
                    and (clear == -1 or last < clear <= end)):
                raise SystemExit("Invalid hold group")
            ids.add(seq)
            count += n
            ticks = range(first, last + 1, 5)
            if clear != -1:
                to_clear.extend(clear - t for t in ticks)
            if group["reason"] == "SHOT":
                if not (clear > 0 and seq < fired <= int(row["attempts"])):
                    raise SystemExit("Missing discharge after clearance")
                shots.add(fired)
                to_shot.extend(end - t for t in ticks)
            else:
                if fired != -1:
                    raise SystemExit("Terminal wait counted a shot")
                terminal.extend(end - t for t in ticks)
        if not (count == int(row["inLane"]) + int(row["crossing"]) == int(audit["waits"])
                and len(delays) == int(audit["groups"]) and len(to_clear) == int(audit["allowed"])
                and len(to_shot) == int(audit["discharged"]) and len(shots) == int(row["resumed"])
                and max(to_shot, default=0) == int(audit["maxShotTicks"])):
            raise SystemExit("Incomplete hold history")
        def p95(samples):
            return sorted(samples)[(95 * len(samples) - 1) // 100] if samples else -1
        print("BA_LANE_PAIR PACING match=" + row["match"], "waits=" + str(count),
              "repeat=" + str(count - len(delays)), "clearP95Ticks=" + str(p95(to_clear)),
              "shotP95Ticks=" + str(p95(to_shot)), "noShot=" + str(len(terminal)),
              "noShotP95Ticks=" + str(p95(terminal)), "linkedContacts=" + str(len(contacts)),
              "uniqueProjectiles=" + str(len(unique)), "unknown=" + str(len(unknown)))
    if len(records("AUDIT")) != 2:
        raise SystemExit("Missing or duplicate lane audits")
    check_arm(ctrl, False)
    check_arm(live, True)
    print("BA_LANE_PAIR PASS independent=true guarded=true cleaned=true")
PY
