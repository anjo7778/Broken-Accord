#!/usr/bin/env bash
# Run from the repository root in separate hosted jobs, one fresh checkout per loadout.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?expected standalone or mods}
[[ "$variant" == standalone || "$variant" == mods ]]
mode=${2:-stationary}
[[ "$mode" == stationary || "$mode" == pair || "$mode" == sightlines || ( "$mode" == bow && "$variant" == standalone ) ]]
export BA_LANE_SCENE="$mode"
export BA_LANE_HOME
BA_LANE_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-lane-XXXXXXXX")
out="$PWD/evidence/lane-$variant"
if [[ "$mode" == pair ]]; then out="$PWD/evidence/lane-pair-$variant"; fi
if [[ "$mode" == bow ]]; then out="$PWD/evidence/lane-bow-standalone"; fi
if [[ "$mode" == sightlines ]]; then out="$PWD/evidence/sightlines-$variant"; fi
mkdir -p "$PWD/evidence"
mkdir "$out"
args=(-PbaLaneTrial)
if [[ "$mode" == pair ]]; then args+=(-PbaLanePair); fi
if [[ "$mode" == bow ]]; then args+=(-PbaLaneBow); fi
if [[ "$mode" == sightlines ]]; then args+=(-PbaSightlines); fi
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
  match($0, /BA_BOW (START|HOLD|DECISION|RAY|IMPACT|FRAME|CONTACT|SHOT|PASS) [A-Za-z0-9_= ,-]+$/) {print substr($0,RSTART); fflush()}
  /All 6 required tests passed/ {print "BA_LANE TESTS count=6"}
  /All 7 required tests passed/ {print "BA_LANE TESTS count=7"}
  /^BA_GAME_TEST PASS / {print "BA_LANE BASELINE bots"}
  /^BA_LIFECYCLE PASS / {print "BA_LANE BASELINE lifecycle"}
  /BA_VOLLEY PASS compat=/ {print "BA_LANE BASELINE volley"}
  match($0, /BA_SIGHTLINES [A-Z_]+ [A-Za-z0-9_= :.,+-]+$/) {print substr($0,RSTART); fflush()}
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
bow = sys.argv[3] == "bow"
sightlines = sys.argv[3] == "sightlines"
for marker in ("TESTS count=" + ("7" if pair or bow or sightlines else "6"), "BASELINE bots", "BASELINE lifecycle", "BASELINE volley", "LAUNCH oom=0"):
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

if sightlines:
    def need(ok, label):
        if not ok:
            raise SystemExit("Incomplete sightlines evidence: " + label)

    def read_row(line):
        _, kind, *fields = line.split()
        data = dict(field.split("=", 1) for field in fields)
        need(len(data) == len(fields), "duplicate field")
        return kind, data

    stream = [read_row(line) for line in lines if line.startswith("BA_SIGHTLINES ")]
    kinds = [kind for kind, _ in stream]
    need(kinds[:3] == ["START", "SPAWN", "SPAWN"] and kinds[-1] == "PASS"
         and all(k in {"ORDER", "SHOT", "CARRY", "HIT", "OUTCOME", "PHASE"} for k in kinds[3:-1]), "sequence")
    first, last = stream[0][1], stream[-1][1]
    compat = str(rifle).lower()
    match = first["match"]
    need(int(match) > 0 and match not in matches and all(row["match"] == match for _, row in stream)
         and first["compat"] == last["compat"] == compat and first["guard"] == "true"
         and first["step"] == "5" and first["range"] == "8", "profile or identity")

    sides = {"NATO", "EDC"}
    spawns = [row for _, row in stream[1:3]]
    need({r["side"] for r in spawns} == sides and all(r["rifle"] == compat and r["ai"] == "true" for r in spawns),
         "active roster")
    ids, uuids = {r["id"] for r in spawns}, {r["uuid"] for r in spawns}
    need(len(ids) == len(uuids) == 2, "duplicate roster identity")
    ammo = dict.fromkeys(sides, 30 if rifle else 0)
    launches, carries, outcomes = {}, {}, {}
    cursor = 3
    start = orders = visible_orders = attempts = hits = 0
    for phase in ("INITIAL", "OPEN", "BLOCKED", "REOPEN"):
        visible = phase in ("OPEN", "REOPEN")
        events = []
        while cursor < len(stream) and stream[cursor][0] != "PHASE":
            events.append(stream[cursor])
            cursor += 1
        summaries = stream[cursor:cursor + 2]
        cursor += 2
        need(len(summaries) == 2 and all(k == "PHASE" for k, _ in summaries)
             and {r["side"] for _, r in summaries} == sides, "missing " + phase)
        end = int(summaries[0][1]["end"])
        need(end > start and (phase != "INITIAL" or end == 55)
             and (phase != "BLOCKED" or end - start == 110), "duration " + phase)
        for kind, r in events:
            side = r["side"]
            need(side in sides and r.get("phase", phase) == phase, "phase or side mismatch")
            if kind == "CARRY":
                key, age = r["id"], int(r["age"])
                need(phase == "OPEN" and key not in carries and key in launches
                     and launches[key] == (side, phase, int(r["launch"])) and int(r["wall"]) == end
                     and age >= 0 and r["fresh"] == str(int(r["launch"]) == end and age == 0).lower(),
                     "in-flight identity")
                carries[key] = r
                continue
            tick = int(r["tick"])
            need(start < tick <= end, "tick " + phase)
            if kind == "ORDER":
                need(not visible and r["target"] == "false" and r["ready"] == str(int(r["cooldown"]) <= 0).lower(),
                     "blocked order")
            elif kind == "SHOT":
                key = r["id"]
                need(visible and tick % 5 == 0 and key not in ids and r["uuid"] not in uuids
                     and (rifle or r["kind"] == "arrow"), "launch")
                ids.add(key)
                uuids.add(r["uuid"])
                launches[key] = side, phase, tick
            elif kind == "HIT":
                key = r["id"]
                late = phase == "BLOCKED"
                need((visible or late and key in carries) and r["late"] == str(late).lower()
                     and launches.get(key) == (side, "OPEN" if late else phase, int(r["launch"]))
                     and int(r["launch"]) <= tick, "unlinked impact")
                hits += 1
            elif kind == "OUTCOME":
                key = r["id"]
                need(phase == "BLOCKED" and tick == end and r["removed"] == "true" and key not in outcomes
                     and key in launches and launches[key][:2] == (side, "OPEN"), "old projectile")
                outcomes[key] = r
            else:
                need(False, "unexpected " + kind)
        if phase == "BLOCKED":
            need(set(outcomes) == set(launches), "missing old projectile")
        for _, r in summaries:
            side = r["side"]
            def count(field):
                return int(r[field])
            need(r["phase"] == phase and count("start") == start and count("end") == end
                 and r["visible"] == str(visible).lower() and 1 <= count("targetDelay") <= 5
                 and count("orders") == end // 5 - start // 5 > 0, "clock " + phase)
            orders += count("orders")
            attempts += count("attempts")
            own = [e for k, e in events if e["side"] == side and k == "ORDER"]
            fired = [int(e["tick"]) for k, e in events if e["side"] == side and k == "SHOT"]
            contacts = sum(k == "HIT" and e["side"] == side for k, e in events)
            need(count("before") == ammo[side] and count("shots") == len(fired)
                 and count("hits") + count("lateHits") == contacts, "event totals")
            if rifle:
                ammo[side] -= len(fired)
            need(count("after") == ammo[side] >= 0, "ammunition debit")
            if phase != "BLOCKED":
                need(count("lateHits") == count("lateMilli") == count("staleTicks") == 0, "unexpected carry")
            if visible:
                visible_orders += count("orders")
                need(not own and count("ready") == 0 and count("attempts") >= len(fired) > 0
                     and count("targetDelay") <= count("shotDelay") == fired[0] - start
                     and count("hits") > 0 and count("damageMilli") > 0, "acquisition " + phase)
            else:
                need([int(e["tick"]) for e in own] == list(range(start + 5, end + 1, 5))
                     and count("ready") == sum(e["ready"] == "true" for e in own) > 0
                     and count("attempts") == count("shots") == count("hits") == count("damageMilli") == 0
                     and count("shotDelay") == -1 and count("lateMilli") >= 0
                     and (count("lateMilli") == 0 or count("lateHits") > 0)
                     and (phase != "BLOCKED" or count("staleTicks") == count("targetDelay") - 1),
                     "blocked window " + phase)
        start = end
    need(cursor == len(stream) - 1, "extra records")
    need(int(last["carried"]) == sum(e["fresh"] == "true" for e in carries.values()) > 0
         and int(last["orders"]) == int(last["scans"]) == orders and int(last["localTargets"]) == visible_orders
         and int(last["joins"]) == len(launches) == int(last["shots"]) + int(last["arrows"])
         and int(last["arrows" if rifle else "shots"]) == 0 and int(last["hits"]) == hits
         and int(last["checks"]) == attempts and last["unknown"] == last["fallbacks"] == "0"
         and last["restored"] == last["released"] == last["cleaned"] == "true", "final reconciliation")
    print("BA_LANE SIGHTLINES match=" + match, "orders=" + str(orders), "linkedShots=" + str(len(launches)),
          "linkedHits=" + str(hits), "oldRemoved=" + str(len(outcomes)), "reconciled=true")

if bow:
    data = [line.split()[1:] for line in lines if line.startswith("BA_BOW ")]
    def take(kind, seq=None):
        if not data or data[0][0] != kind:
            raise SystemExit("Missing bow record " + kind)
        fields = dict(v.split("=", 1) for v in data.pop(0)[1:])
        if seq is not None and int(fields["seq"]) != seq:
            raise SystemExit("Incorrect bow sequence")
        return fields

    def check_hit(row, allowed):
        if row["type"] not in allowed or len(list(map(int, row["at"].split(",")))) != 3:
            raise SystemExit("Incomplete bow collision")
        if row["type"] == "BLOCK":
            if (len(list(map(int, row["block"].split(",")))) != 3 or not row["material"]
                    or not row["face"] or row["insideBlock"] not in ("true", "false")):
                raise SystemExit("Incomplete bow block")
        if row["type"] == "ENTITY" and int(row["entity"]) < 1:
            raise SystemExit("Incomplete bow entity")

    opening = take("START")
    x, y, z = map(int, opening["site"].split(","))
    if (x != 22 or y not in (1, 2, 3) or z not in (18, 22, 14)
            or opening["support"] != "stone" or opening["clearColumns"] != "31" or opening["height"] != "3"):
        raise SystemExit("Short bow site lacks verified support and flight space")
    if (opening["match"] in matches or int(opening["match"]) < 1 or opening["attempts"] != "16"
            or opening["window"] != "5" or len({opening[k] for k in ("shooter", "ally", "target", "spare")}) != 4):
        raise SystemExit("Invalid short bow setup")
    counts = [[0, 0, 0], [0, 0, 0]]
    arrows = set()
    for seq in range(1, 17):
        arm = (seq - 1) % 2
        if arm == 0:
            hold = take("HOLD", seq)
            if not (hold["original"] == "CLEAR" and hold["firstStep"] == "true" and hold["action"] == "WAIT"
                    and hold["reason"] in ("FRIENDLY_IN_LANE", "FRIENDLY_CROSSING")
                    and hold["blocker"] == opening["ally"] and hold["shooter"] == "0,0,0"
                    and hold["target"] == "93,0,-535" and hold["ally"] == "77,0,-1819"
                    and int(hold["arrows"]) == seq - 1):
                raise SystemExit("Missing near hold against actual ally")
        d = take("DECISION", seq)
        if not (d["original"] == "CLEAR" and d["firstStep"] == ("true", "false")[arm]
                and int(d["delay"]) == (5, 0)[arm] and (arm == 1 or int(d["tick"]) == int(hold["tick"]) + 5)):
            raise SystemExit("Unexpected first-step selection or hold duration")
        if not (d["action"] == "CLEAR" and d["reason"] == "LANE_CLEAR" and d["shooter"] == "0,0,0"
                and d["ally"] == ("1577,0,-1819", "77,0,-1819")[arm] and d["target"] == ("93,0,-535", "171,0,-985")[arm]):
            raise SystemExit("Missing exact bow geometry")
        ray = take("RAY", seq)
        check_hit(ray, ("MISS",))
        if (ray["overlap"] != ("true", "false")[arm] or ray["inside"] != "false"
                or ray["expanded300"] != ("true", "false")[arm]
                or len(list(map(int, ray["shooterBox"].split(",")))) != 6
                or len(list(map(int, ray["end"].split(",")))) != 3):
            raise SystemExit("Changed bow starting geometry")
        contacts = enemy = 0
        removed = False
        for age in range(6):
            while data and data[0][0] in ("IMPACT", "CONTACT"):
                if data[0][0] == "IMPACT":
                    hit = take("IMPACT", seq)
                    if (not age or removed or int(hit["age"]) != age or hit["id"] != arrow
                            or hit["canceled"] not in ("true", "false")):
                        raise SystemExit("Impact outside bow flight")
                    check_hit(hit, ("BLOCK", "ENTITY"))
                    if hit.get("entity") == opening["ally"]:
                        raise SystemExit("First-step guard released into ally")
                    continue
                c = take("CONTACT", seq)
                if not age or removed or int(c["age"]) != age or c["id"] != arrow:
                    raise SystemExit("Contact outside bow flight")
                if c["victim"] == opening["ally"] and c["canceled"] == "true":
                    contacts += 1
                elif c["victim"] == opening["target"] and c["canceled"] == "false":
                    enemy += 1
                elif c["victim"] != opening["shooter"] or c["canceled"] != "false":
                    raise SystemExit("Unattributed bow contact")
            f = take("FRAME", seq)
            if age == 0:
                arrow = f["id"]
                if ray["id"] != arrow or f["inGround"] != "false":
                    raise SystemExit("Incorrect bow launch ray")
                if arrow in arrows or f["velocity"] == "0,0,0" or f["removed"] != "false":
                    raise SystemExit("Missing independent live arrow")
                arrows.add(arrow)
            if not (arrow == f["id"] and int(f["age"]) == age and f["removed"] in ("true", "false")
                    and f["inGround"] in ("true", "false")
                    and (f["removed"] == "true" or not removed and int(f["ticks"]) == age)):
                raise SystemExit("Incomplete bow flight")
            removed = f["removed"] == "true"
            for field, n in (("pos", 3), ("velocity", 3), ("targetBox", 6), ("allyBox", 6)):
                if len(list(map(int, f[field].split(",")))) != n:
                    raise SystemExit("Incomplete bow pose")
        end = take("SHOT", seq)
        if not (end["id"] == arrow and end["frames"] == "6" and int(end["contacts"]) == contacts
                and int(end["enemy"]) == enemy and (int(end["damageMilli"]) > 0) == (enemy > 0)):
            raise SystemExit("Bow outcome mismatch")
        if contacts or (arm == 1 and not (enemy == 1 and int(end["damageMilli"]) > 0 and removed)):
            raise SystemExit("Friendly damage attempt or missing far target hit")
        counts[arm][0] += contacts
        counts[arm][1] += enemy
        counts[arm][2] += int(enemy > 0)
    finish = take("PASS")
    if not (finish["match"] == opening["match"] and finish["samples"] == "16" and finish["clearRays"] == "16" and not data
            and finish["holds"] == finish["retried"] == "8"
            and finish["failures"] == "0" and finish["cleaned"] == "true"
            and [int(finish[k]) for k in ("contacts", "enemy", "damaging")] == list(map(sum, zip(*counts)))):
        raise SystemExit("Bow comparison totals or cleanup failed")
    for name, (contacts, enemy, damaging) in zip(("near", "far"), counts):
        print(f"BA_BOW REVIEW arm={name} attempts=8 contacts={contacts} enemy={enemy} damaging={damaging}")
    print("BA_BOW VERIFIED shots=16 frames=96 cleaned=true")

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
