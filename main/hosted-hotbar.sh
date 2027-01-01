#!/usr/bin/env bash
# Run from the repository root, one disposable GitHub-hosted Ubuntu job per variant.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && -n "${RUNNER_TEMP:-}" ]]
[[ "${GITHUB_REPOSITORY:-}" == anjo7778/Broken-Accord && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
[[ "${GITHUB_EVENT_NAME:-}" == push && "${GITHUB_REF:-}" == refs/heads/test/client-hud-hotbar-82550fd-hud2 ]]
[[ "${GITHUB_SHA:-}" =~ ^[0-9a-f]{40}$ && $# == 1 ]]
for selector in BA_RAGDOLL_COMBAT BA_RAGDOLLIFIED BA_SOLDIER_SKINS BA_GAIT BA_PLAYER_PACING BA_MATCH_PAUSE \
    BA_PLAYER_MOVEMENT BA_SQUAD_DEPLOY BA_ENEMY_LABELS BA_CROSSING BA_DEADLINE_MODE BA_CAPACITY BA_QUICK_TRIAL; do
  [[ -z ${!selector+x} ]] || exit 2
done
variant=${1:?expected standalone or mods}
args=()
case "$variant" in
  standalone) compat=false ;;
  mods)
    compat=true
    bash ci/mods.sh
    args+=("-PcompatDir=$RUNNER_TEMP/compat")
    ;;
  *) exit 2 ;;
esac
export BA_CLIENT_HOME BA_ISOLATED_SCENE=true BA_HOTBAR=true BA_RAGDOLL_CONTROL=false BA_LATE_OBSERVATION=false
BA_CLIENT_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-isolated-XXXXXXXX")
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
output="$PWD/evidence/client-$variant"
mkdir -p "$BA_CLIENT_HOME/frames" "$PWD/evidence"
mkdir "$output"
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

printf 'BA_HOTBAR_JOB sha=%s run=%s attempt=%s variant=%s\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$variant" > "$output/steps.log"
rc=0
(
  cd main
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --max-workers=2 -PbaClientSmoke "${args[@]}" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
/BA_CLIENT / {print substr($0,index($0,"BA_CLIENT ")); fflush()}
/OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
/\/(ERROR|FATAL)\]/ {errors++}
match($0, /[A-Za-z0-9_]+\.java:[0-9]+: error:/) {if (count++ < 15) print substr($0,RSTART)}
END {printf "BA_HOTBAR_LAUNCH oom=%d errors=%d\n",oom,errors}
' | tee -a "$output/steps.log" || rc=$?
# Publish only the driver trace and its own frames, never the save, downloaded mods or raw launcher log.
shopt -s nullglob
frames=("$BA_CLIENT_HOME"/frames/*.png)
if (( ${#frames[@]} )); then cp "${frames[@]}" "$output/"; fi
# Classify the same severity records as the packaged job, even on otherwise
# successful smoke runs. Do not infer a packaged pass from these diagnostics.
python3 -B - "$BA_CLIENT_HOME/launch.log" <<'PY'
from integration.client_failure import soak_errors
from pathlib import Path
import sys

with Path(sys.argv[1]).open(errors="replace") as stream:
    rows = soak_errors(stream)
print(f"BA_LAUNCH_DIAGNOSTICS reported={len(rows)} limit=12")
for row in rows:
    # The classifier's clock is specific to packaged jobs. Only the fixed tags apply here.
    print("BA_LAUNCH_ERROR hints=" + row.partition(" hints=")[2])
PY
[[ $rc == 0 ]]
python3 -B - "$output" "$variant" <<'PY'
from pathlib import Path
from hashlib import sha256
from os import environ as env
import re, struct, sys, uuid

root, variant = Path(sys.argv[1]), sys.argv[2]
lines = (root / 'steps.log').read_text().splitlines()
def need(ok, why):
    if not ok:
        raise SystemExit("Hotbar trial failed: " + why)

need(lines[0] == f"BA_HOTBAR_JOB sha={env['GITHUB_SHA']} run={env['GITHUB_RUN_ID']} attempt={env['GITHUB_RUN_ATTEMPT']} variant={variant}", 'wrong artifact owner')
need(lines[-1] == 'BA_HOTBAR_LAUNCH oom=0 errors=0', 'launch errors')
need(not any(l.startswith('BA_CLIENT FAIL') for l in lines), 'reported client failure')
need(sum(l.startswith('BA_CLIENT PLAYER PASS scripted=true roles=NATO,EDC ') for l in lines) == 1, 'replacement checks')
need(lines.count('BA_CLIENT HOTBAR PASS frames=30 roles=NATO,EDC respawns=2 watch=true spectator=true reentry=true') == 1, 'completion marker')
def rows(kind):
    prefix = 'BA_CLIENT HOTBAR ' + kind + ' '
    out = []
    for line in lines:
        if not line.startswith(prefix):
            continue
        fields = line[len(prefix):].split()
        row = dict(f.split('=', 1) for f in fields)
        need(len(row) == len(fields), 'duplicate field')
        out.append(row)
    return out

files = set()
def image(row, name):
    need(name == row['file'] and name not in files and re.fullmatch(r'[a-zA-Z0-9-]+\.png', name), 'file identity')
    files.add(name)
    path = root / name
    need(path.is_file() and not path.is_symlink(), 'missing ' + name)
    data = path.read_bytes()
    need(sha256(data).hexdigest() == row['sha'] and data[:8] == b'\x89PNG\r\n\x1a\n', 'digest ' + name)
    size = {'640x360': (1280,720), '320x240': (1280,960)}
    need(struct.unpack('>II', data[16:24]) == size[row['gui']], 'geometry ' + name)

frames = rows('FRAME')
inputs = rows('INPUT')
deploy = rows('DEPLOY')
edges = rows('EDGE')
need((len(frames), len(inputs), len(deploy)) == (30,10,2), 'counts')
viewer = frames[0]['viewer']
need(str(uuid.UUID(viewer)) == viewer and all(r['viewer'] == viewer for r in frames+inputs+deploy+edges), 'viewer')
cases = ['before']
for side in ('NATO', 'EDC'):
    cases += [side + '-' + stage for stage in ('on', 'off', 'respawn', 'end')]
cases += ['watch', 'SPECTATE-end', 'spectator', 'result', 'world', 'reentry']
last = 0
for i, r in enumerate(frames):
    case, size = cases[i//2], ('wide','compact')[i%2]
    name = f'{case}-{size}.png'
    image(r, name)
    need(r['gui'] == ('640x360','320x240')[i%2] and int(r['serial']) > last, 'frame order ' + name)
    last = int(r['serial'])
    play = case.startswith(('NATO-', 'EDC-')) and not case.endswith('-end')
    watching = case in ('watch','spectator')
    stage = 'ACTIVE' if play or watching else 'RESULT' if case in ('result','world') else 'SETUP'
    role = case.split('-')[0] if play else 'SPECTATE' if watching else 'NONE'
    hud = not (case.endswith('-off') or case == 'NATO-respawn')
    spectator = case in ('spectator','result')
    need(r['screen'] == ('BattleResultScreen' if case == 'result' else 'world'), 'screen ' + name)
    need((r['stage'], r['role'], r['hud'], r['spectator']) == (stage,role,str(hud).lower(),str(spectator).lower()), 'state ' + name)
    need(r['bar'] == ('1/1/0' if play else '1/0/1'), 'HOTBAR ' + name)
    need(r['chat'] == '1/0/1' and (r['health'] == '1/0/1' or spectator and r['health'] == '0/0/0'), 'chat/health ' + name)
    need(r['crosshair'] in (('1/0/1','1/1/0') if variant == 'mods' else ('1/0/1',)), 'crosshair ' + name)
    if play and not case.endswith('respawn'):
        need(int(r['selected']) == (0 if role == 'NATO' else 2), 'selected weapon ' + name)

need(deploy[0]['match'] != deploy[1]['match'], 'match identity reused')
for index, side in enumerate(('NATO','EDC')):
    d = deploy[index]
    need(d['role'] == side and d['placed'] == 'true' and min(int(d[k]) for k in ('match','tick','ns')) > 0, 'deploy ' + side)
    start = index*5
    sequence = inputs[start:start+5]
    slot = index*2
    for j, (step,r) in enumerate(zip(('before','numberAway','wheelUp','wheelDown','numberBack'), sequence)):
        need((r['role'],r['step'],r['match'],r['id']) == (side,step,d['match'],frames[2+8*index]['id']), 'input identity ' + side)
        need(r['client'] == r['server'] == str(slot+j%2), 'input slot ' + side)
        need(r['inventory'] == sequence[0]['inventory'] and r['held'] == sequence[j%2]['held'], 'inventory ' + side)
        inventory = dict(item.split('=',1) for item in r['inventory'].split(','))
        need(len(inventory) == slot+2 and inventory[r['client']] == r['held'], 'item count ' + side)
    gun, ammo = sequence[0]['held'], sequence[1]['held']
    if variant == 'mods':
        need(gun.endswith(('*1@tacz:m4a1/29/true','*1@tacz:ak47/29/true')[index])
             and ammo.endswith(('*30@tacz:556x45','*30@tacz:762x39')[index]), 'TaCZ stock')
    else:
        need((gun, ammo) == ('minecraft:bow*1','minecraft:arrow*32'), 'bow stock')

need({r['tag'] for r in edges} == {'NATO','EDC','reentry'}, 'missing transitions')
for i, tag in enumerate(('NATO','EDC','reentry')):
    group = [r for r in edges if r['tag'] == tag]
    target = frames[(6,14,28)[i]]
    need(0 < len(group) <= 240 and int(group[0]['serial']) <= int(target['serial']), 'edge bounds ' + tag)
    need(group[-1]['stage'] == target['stage'] and group[-1]['role'] == target['role'], 'stale view ' + tag)
    if i < 2:
        need(int(group[-1]['ns']) >= int(deploy[i]['ns']) and deploy[i]['id'] == target['id'], 'replacement tick ' + tag)
    for j,r in enumerate(group):
        need(int(r['seq']) == j+1 and r['id'] == target['id'] and r['hud'] == target['hud'], 'transition body ' + tag)
        if j:
            need(int(r['serial']) > int(group[j-1]['serial']) and int(r['ns']) > int(group[j-1]['ns']), 'transition order')
        need(r['level'] == 'minecraft:overworld' and r['viewDimension'] == ('-' if r['stage'] == 'UNAVAILABLE' else r['level']), 'transition world')
        if not j or r['file'] != '-':
            image(r, f"first-{tag}-{r['serial']}.png")
        need(r['bar'] == ('1/0/1' if i == 2 else '1/1/0'), f"transient hotbar {tag} serial={r['serial']} stage={r['stage']}")
need(files == {p.name for p in root.glob('*.png')}, 'unexpected image inventory')
print(f'BA_HOTBAR_INDEX variant={variant} frames=30 transitions={len(edges)} originals={len(files)} visualReview=pending')
PY
