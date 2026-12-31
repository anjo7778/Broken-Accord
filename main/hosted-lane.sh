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
  match($0, /BA_LANE_PAIR (START|HOLD|RECHECK|REPLACED|RESULT|CLEAN|DELAY|RECIPROCAL|CONTACT|UNKNOWN|AUDIT|NEAR|NEAR_DAMAGE|NEAR_END|NEAR_IMPACT|OVERLAP|HISTORY|HISTORY_END|HISTORIES|LIFETIME|LATER) [A-Za-z0-9_= ,-]+$/) {print substr($0,RSTART); fflush()}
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
    arms = ("false", "true") if rifle else ("false", "true", "true")
    if [len(starts), len(results), len(clean)] != [len(arms)] * 3:
        raise SystemExit("Incomplete matched lane comparison")
    for i, guarded in enumerate(arms):
        start, row, end = starts[i], results[i], clean[i]
        if not (start["extended"] == str(i == 2).lower() and start["guarded"] == row["guarded"] == end["guarded"] == guarded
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
    ctrl = results[0]
    for live in results[1:]:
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
        histories, endings, totals = take("HISTORY"), take("HISTORY_END"), take("HISTORIES")
        if guarded and not rifle:
            total, = totals
            if not (int(total["started"]) == int(total["ended"]) == int(audit["spawned"])
                    and int(total["rows"]) == len(histories)
                    and int(total["emitted"]) == len(endings) == len(unique)
                    and total["remaining"] == total["overflow"] == "0"):
                raise SystemExit("Lost or overflowed guarded arrow history")
            first = {hit["projectile"]: hit for hit in contacts if hit["distinct"] == "true"}
            by_id = {key: [] for key in first}
            for event in histories:
                by_id[event["projectile"]].append(event)
            closed = {end["projectile"]: end for end in endings}
            if closed.keys() != by_id.keys():
                raise SystemExit("Unlinked history release")
            lifetime, extra = take("LIFETIME"), take("LATER")
            life = {e["projectile"]: e for e in lifetime}
            if len(lifetime) != len(first) or life.keys() != first.keys():
                raise SystemExit("Missing or duplicate guarded lifetime")
            by_arrow = {key: [] for key in first}
            for e in extra:
                by_arrow[e["projectile"]].append(e)
            grouped = {key: [] for key in first}
            for hit in contacts:
                grouped[hit["projectile"]].append(hit)
            def longest(values):
                run = best = 0
                previous = -2
                for tick in sorted(set(values)):
                    run = run + 1 if tick == previous + 1 else 1
                    best = max(best, run)
                    previous = tick
                return best
            for key, first_hit in first.items():
                obs, finish = life[key], closed[key]
                hits, damage = grouped[key], by_arrow[key]
                ticks = [int(h["tick"]) for h in hits]
                victims = {}
                for hit in hits:
                    if any(hit[k] != first_hit[k] for k in ("launch", "shooter", "target", "seq")):
                        raise SystemExit("Guarded arrow identity changed")
                    victims.setdefault(hit["victim"], []).append(int(hit["tick"]))
                stop, age = int(finish["tick"]), int(obs["actorAge"])
                if not (ticks == sorted(ticks) and ticks[-1] <= stop and obs["seq"] == first_hit["seq"]
                        and obs["cause"] == finish["cause"] and obs["stop"] == finish["tick"]
                        and 0 <= int(obs["firstActorAge"]) <= int(obs["lastActorAge"]) <= age
                        and int(obs["first"]) == ticks[0] and int(obs["last"]) == ticks[-1]
                        and int(obs["events"]) == len(hits) <= 5000 and int(obs["ticks"]) == len(set(ticks))
                        and int(obs["victims"]) == len(victims) <= 32 and int(obs["streak"]) == longest(ticks)
                        and int(obs["sameVictim"]) == max(map(longest, victims.values()))
                        and obs["closed"] in ("true", "false") and obs["removed"] in ("true", "false")
                        and (obs["removed"] == "false") == (obs["reason"] == "NONE")
                        and obs["path"] in ("AUDIT_END", "UNKNOWN", "ARROW_ENTITY", "BATTLE_EXPIRY", "BATTLE_RELEASE")
                        and (obs["path"] == "AUDIT_END") == (finish["cause"] == "END")
                        and (obs["path"] != "BATTLE_EXPIRY" or age > 100)
                        and int(obs["later"]) == len(damage) <= 16):
                    raise SystemExit("Guarded arrow lifetime mismatch")
                last_event, last_age, last_contact = ticks[0], int(obs["firstActorAge"]), 1
                for i, d in enumerate(damage, 1):
                    tick, actor_age, seen = int(d["tick"]), int(d["actorAge"]), int(d["contacts"])
                    if not (d["seq"] == obs["seq"] and int(d["index"]) == i and last_event <= tick <= stop
                            and last_age <= actor_age <= age and last_contact <= seen <= len(ticks)
                            and ticks[seen - 1] <= tick and (seen == len(ticks) or tick <= ticks[seen])
                            and d["victim"] not in victims and d["victim"] != first_hit["shooter"]
                            and d["intended"] == str(d["victim"] == first_hit["target"]).lower()
                            and d["sourceMatches"] in ("true", "false") and int(d["milli"]) >= 0):
                        raise SystemExit("Invalid damage after guarded cancellation")
                    last_event, last_age, last_contact = tick, actor_age, seen
                if (sum(int(d["milli"]) for d in damage) != int(obs["milli"])
                        or sum(d["intended"] == "true" for d in damage) != int(obs["intended"])):
                    raise SystemExit("Missing post-cancel enemy damage")
            for key, events in by_id.items():
                hit, end = first[key], closed[key]
                origin, stop = int(hit["launch"]), int(end["tick"])
                elapsed = int(hit["tick"]) - origin
                if not (0 < len(events) == int(end["count"]) <= 16 and end["seq"] == hit["seq"]
                        and end["cause"] in ("LEAVE", "END") and stop >= int(hit["tick"])
                        and events[0]["kind"] == "JOIN" and events[0]["pos"] == hit["muzzle"]
                        and events[0]["velocity"] == hit["velocity"] and int(events[0]["age"]) == 0):
                    raise SystemExit("Guarded arrow history boundary")
                prev = origin
                posts, impacts, positive, cancel = [], [], [], None
                for i, e in enumerate(events, 1):
                    age, tick, kind = int(e["age"]), int(e["tick"]), e["kind"]
                    if not (e["seq"] == hit["seq"] and int(e["index"]) == i
                            and prev <= tick <= stop and age == tick - origin
                            and (0 <= age <= 2 or kind == "CANCEL")
                            and all(len([int(n) for n in e[f].split(",")]) == 3 for f in ("pos", "velocity"))):
                        raise SystemExit("Invalid arrow event")
                    prev = tick
                    if kind == "POST":
                        posts.append(age)
                    elif kind == "IMPACT":
                        if not (e["type"] in ("BLOCK", "ENTITY") and e["canceled"] in ("true", "false")
                                and (e["entity"] != "null") == (e["type"] == "ENTITY")
                                and (e["block"] != "na") == (e["type"] == "BLOCK")
                                and len([int(n) for n in e["at"].split(",")]) == 3):
                            raise SystemExit("Malformed impact identity")
                        if cancel is None:
                            impacts.append(e)
                    elif kind == "DAMAGE":
                        if int(e["milli"]) < 0 or e["victim"] == hit["victim"]:
                            raise SystemExit("Damage on canceled ally or malformed amount")
                        if cancel is None:
                            positive.append(e)
                    elif kind == "INCOMING":
                        if e["canceled"] not in ("true", "false") or int(e["milli"]) < 0:
                            raise SystemExit("Invalid incoming portion")
                    elif kind == "CANCEL":
                        if not (cancel is None and tick == int(hit["tick"]) and e["pos"] == hit["directPos"]
                                and e["victim"] == hit["victim"] and e["canceled"] == "true"):
                            raise SystemExit("Missing unique first allied cancellation")
                        cancel = e
                    elif i != 1 or kind != "JOIN":
                        raise SystemExit("Unrecognized arrow observation")
                if cancel is None or posts != sorted(set(posts)):
                    raise SystemExit("Lost cancellation or duplicate frame")
                # Absence of an earlier impact is evidence only of an absent observation.
                prior = [e for e in impacts if int(e["age"]) < elapsed]
                def earlier(event):
                    return int(event["index"]) < int(cancel["index"])
                def index_of(event):
                    return int(event["index"])
                ally = [e for e in impacts if e["entity"] == hit["victim"]
                        and int(e["age"]) == elapsed and e["canceled"] == "false"]
                incoming = [e for e in events if e["kind"] == "INCOMING" and earlier(e)
                            and int(e["age"]) == elapsed and e["victim"] == hit["victim"]
                            and e["canceled"] == "true"]
                linked = (elapsed <= 2 and all(t in posts for t in range(elapsed))
                          and len(ally) == len(incoming) == 1 and index_of(ally[0]) < index_of(incoming[0]))
                post = {int(e["age"]): e for e in events if e["kind"] == "POST"}
                ordered = (linked and elapsed == 2 and len(prior) == 1 and int(prior[0]["age"]) == 1
                           and index_of(post[0]) < index_of(prior[0]) < index_of(post[1]) < index_of(ally[0]))
                direction, ratio = "UNKNOWN", "UNKNOWN"
                if ordered:
                    # Observed vector change only. Preserve gravity, drag and rounding in the raw rows.
                    u = list(map(int, prior[0]["velocity"].split(",")))
                    v = list(map(int, post[1]["velocity"].split(",")))
                    uu, vv = sum(x * x for x in u), sum(y * y for y in v)
                    if uu and vv:
                        dot = sum(x * y for x, y in zip(u, v))
                        direction = "OPPOSING" if dot < 0 else "ALIGNED" if dot > 0 else "ORTHOGONAL"
                        ratio = str(round(1000 * (vv / uu) ** 0.5))
                print("BA_LANE_PAIR HISTORY_REVIEW match=" + row["match"], "seq=" + hit["seq"],
                      "age=" + str(elapsed), "posts=" + (",".join(map(str, posts)) or "UNKNOWN"),
                      "earlyImpact=" + (prior[0]["type"] if prior else "UNKNOWN"),
                      "allyWindow=" + ("LINKED" if linked else "UNKNOWN"),
                      "orderedWindow=" + ("OBSERVED" if ordered else "UNKNOWN"),
                      "direction=" + direction, "speedRatioMilli=" + ratio,
                      "observedPositiveBefore=" + str(len(positive)))
        elif histories or endings or totals or take("LIFETIME") or take("LATER"):
            raise SystemExit("Unexpected arrow history in control or rifle arm")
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
        # Reconstruct both directed waits from the original hold groups independently.
        held = {}
        for group in delays:
            for tick in range(int(group["first"]), int(group["last"]) + 1, 5):
                key = (group["sector"], tick, group["shooter"], group["blocker"])
                if key in held:
                    raise SystemExit("Duplicate directed delay")
                held[key] = group["target"]
        mutual = {k: v for k, v in held.items() if (k[0], k[1], k[3], k[2]) in held}
        seen_pairs = {}
        ids_seen = set()
        for rec in take("RECIPROCAL"):
            key = (rec["sector"], int(rec["tick"]), rec["shooter"], rec["blocker"])
            seq = int(rec["seq"])
            if (key in seen_pairs or mutual.get(key) != rec["target"] or rec["side"] not in ("NATO", "EDC")
                    or not 0 <= int(rec["slot"]) < 8 or not 0 < seq <= int(row["attempts"]) or seq in ids_seen
                    or rec["verdict"] != "WAIT" or rec["reason"] not in ("FRIENDLY_IN_LANE", "FRIENDLY_CROSSING")
                    or rec["cover"] != "false" or rec["repath"] != "false"
                    or any(rec[k] not in ("true", "false") for k in ("requested", "accepted", "navDone", "firstStep"))
                    or rec["requested"] == "false" and rec["accepted"] != "false"
                    or int(rec["node"]) < -1 or (rec["navGoal"] == "none") != (int(rec["node"]) == -1)):
                raise SystemExit("Invalid reciprocal wait evidence")
            if rec["firstStep"] == "true":
                if rifle or row["match"] != results[-1]["match"] or (rec["direct"], rec["directReason"]) != ("CLEAR", "LANE_CLEAR"):
                    raise SystemExit("Unobserved first-step verdict")
            elif rec["direct"] != "WAIT" or rec["directReason"] != rec["reason"]:
                raise SystemExit("Missing direct verdict")
            for field in ("feet", "velocity", "muzzle", "end", "aim", "lower", "upper", "blockerMotion", "destination", "navGoal"):
                if field == "navGoal" and rec[field] == "none":
                    continue
                rec[field] = tuple(int(n) for n in rec[field].split(","))
                if len(rec[field]) != 3:
                    raise SystemExit("Missing reciprocal movement vector")
            if any(lo >= hi for lo, hi in zip(rec["lower"], rec["upper"])):
                raise SystemExit("Missing blocker bounds")
            seen_pairs[key] = rec
            ids_seen.add(seq)
        if seen_pairs.keys() != mutual.keys():
            raise SystemExit("Lost reciprocal wait observations")
        for (sector, tick, shooter, blocker), rec in seen_pairs.items():
            peer = seen_pairs[sector, tick, blocker, shooter]
            if rec["world"] != peer["world"] or rec["side"] != peer["side"] or rec["slot"] == peer["slot"]:
                raise SystemExit("Opposite waits crossed orders or sides")
        same = sum(v == mutual[(k[0], k[1], k[3], k[2])] for k, v in mutual.items())
        print("BA_LANE_PAIR RECIPROCAL_REVIEW match=" + row["match"], "directed=" + str(len(mutual)),
              "sameTarget=" + str(same), "requested=" + str(sum(r["requested"] == "true" for r in seen_pairs.values())),
              "accepted=" + str(sum(r["accepted"] == "true" for r in seen_pairs.values())))
        overlap, = take("OVERLAP")
        near, damage = take("NEAR"), take("NEAR_DAMAGE")
        expanded = row is results[-1] and not rifle
        if rifle and (near or damage):
            raise SystemExit("Unexpected first-step rifle evidence")
        checks = extra = 0
        ids, launches = set(), {}
        for event in near:
            seq = int(event["seq"])
            tick = int(event["tick"])
            direct, final = event["direct"], event["final"]
            checked = expanded and direct == "CLEAR" and event["expanded300"] == "true"
            fired = event["fired"] == "true"
            if not (event["expanded300"] == "true" and event["inside"] in ("true","false")
                    and event["overlap"] in ("true","false") and 0 < seq <= int(row["attempts"]) and seq not in ids and 0 <= tick <= 1400
                    and event["shooter"] != event["target"] and event["checked"] == str(checked).lower()
                    and direct in (("CLEAR", "WAIT") if guarded else ("NONE",))
                    and (final in ("WAIT", "CLEAR") if checked else final == direct)
                    and event["fired"] == str(final != "WAIT").lower()
                    and (event["projectile"] != "null") == fired):
                raise SystemExit("First-step eligibility or discharge mismatch")
            ids.add(seq)
            muzzle, lower, upper = ([int(v) for v in event[k].split(",")] for k in ("muzzle","lower","upper"))
            # Published vectors are rounded to millimeters. Java compares full precision before sampling.
            if any(len(v) != 3 for v in (muzzle, lower, upper)) or any(
                    lo >= hi or not lo - 301 <= x <= hi + 301 for x,lo,hi in zip(muzzle,lower,upper)):
                raise SystemExit("Muzzle not in expanded target")
            checks += checked
            extra += checked and final == "WAIT"
            if fired:
                if event["projectile"] in launches:
                    raise SystemExit("Duplicate near projectile")
                launches[event["projectile"]] = event
            else:
                if event["blocker"] in ("null", event["shooter"]) or not any(
                        d["shooter"] == event["shooter"] and d["target"] == event["target"]
                        and d["blocker"] == event["blocker"] and int(d["first"]) <= tick <= int(d["last"])
                        and (tick - int(d["first"])) % 5 == 0 for d in delays):
                    raise SystemExit("Near wait missing its delay group")
        victims = {}
        for hit in damage:
            key = hit["projectile"]
            launch = launches.get(key)
            if not (launch and launch["seq"] == hit["seq"] and int(hit["tick"]) >= int(launch["tick"])
                    and int(hit["milli"]) >= 0 and hit["distinct"] == str(key not in victims).lower()
                    and hit["intended"] == str(launch["target"] == hit["victim"]).lower()):
                raise SystemExit("Broken near damage link")
            victims.setdefault(key, hit["intended"] == "true")
        tally = (len(near), len(launches), checks, extra, sum(victims.values()),
                 len(victims) - sum(victims.values()), len(launches) - len(victims))
        if tally != tuple(int(overlap[k]) for k in ("near","fired","checked","extraHolds","intended","other","noDamage")):
            raise SystemExit("Broken near summary")
        ends = {}
        blocked, impacted, canceled = set(), set(), 0
        for end in take("NEAR_END"):
            key = end["projectile"]
            if not (key in launches and key not in ends and launches[key]["seq"] == end["seq"]
                    and end["cause"] in ("LEAVE", "END") and int(end["age"]) >= 0
                    and int(end["tick"]) - int(launches[key]["tick"]) == int(end["age"])
                    and end["damaging"] == str(key in victims).lower()):
                raise SystemExit("Unresolved near removal history")
            ends[key] = int(end["tick"])
        if set(ends) != set(launches):
            raise SystemExit("Missing near terminal event")
        for impact in take("NEAR_IMPACT"):
            key = impact["projectile"]
            if not (key in launches and launches[key]["seq"] == impact["seq"]
                    and int(impact["tick"]) <= ends[key] and int(impact["age"]) >= 0
                    and int(impact["tick"]) - int(launches[key]["tick"]) == int(impact["age"])
                    and impact["type"] in ("BLOCK", "ENTITY", "MISS") and impact["canceled"] in ("true","false")):
                raise SystemExit("Invalid near impact")
            if impact["canceled"] == "true":
                canceled += 1
            elif impact["type"] == "BLOCK":
                blocked.add(key)
            elif impact["type"] == "ENTITY":
                impacted.add(key)
        affected = [hit for hit in contacts if hit["projectile"] in launches]
        if any(launches[hit["projectile"]]["seq"] != hit["seq"] for hit in affected):
            raise SystemExit("Broken near friendly link")
        print("BA_LANE_PAIR EXPOSURE match=" + row["match"], "expanded=" + str(expanded).lower(),
              "eligible=" + str(checks), "extraHolds=" + str(extra), "nearLaunches=" + str(len(launches)),
              "nearFriendly=" + str(len({h["projectile"] for h in affected})),
              "nearIntendedDamage=" + str(sum(victims.values())),
              "nearNoDamage=" + str(len(launches) - len(victims)),
              "blockNoDamage=" + str(len(blocked - set(victims))),
              "entityNoDamage=" + str(len(impacted - blocked - set(victims))),
              "unresolved=" + str(len(set(launches) - blocked - impacted - set(victims))),
              "canceledImpacts=" + str(canceled),
              "review=" + ("NO_EXTENSION_TRIGGER" if expanded and checks == 0 else "REQUIRED"))
        def p95(samples):
            return sorted(samples)[(95 * len(samples) - 1) // 100] if samples else -1
        print("BA_LANE_PAIR PACING match=" + row["match"], "waits=" + str(count),
              "repeat=" + str(count - len(delays)), "clearP95Ticks=" + str(p95(to_clear)),
              "shotP95Ticks=" + str(p95(to_shot)), "noShot=" + str(len(terminal)),
              "noShotP95Ticks=" + str(p95(terminal)), "linkedContacts=" + str(len(contacts)),
              "uniqueProjectiles=" + str(len(unique)), "unknown=" + str(len(unknown)))
    active = {r["match"] for r in results[1:]} if not rifle else set()
    if any(r["match"] not in {arm["match"] for arm in results[1:]} for r in records("RECIPROCAL")):
        raise SystemExit("Foreign reciprocal observation")
    for kind in ("HISTORY", "HISTORY_END", "HISTORIES", "LIFETIME", "LATER"):
        if any(e["match"] not in active for e in records(kind)):
            raise SystemExit("Foreign arrow history")
    if len(records("AUDIT")) != len(arms) or len(records("OVERLAP")) != len(arms):
        raise SystemExit("Missing or duplicate lane audits")
    check_arm(ctrl, False)
    for live in results[1:]:
        check_arm(live, True)
    print("BA_LANE_PAIR PASS independent=true guarded=true cleaned=true")
PY
