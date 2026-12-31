#!/usr/bin/env bash
# Dedicated hosted discovery job only. Never enter another home or upload saves.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted &&
   ${RUNNER_OS:-} == Linux && ${BA_CITYWORLD:-} == true ]]
root=${RUNNER_TEMP:?}
compat="$root/compat"
[[ ! -e "$compat" && ! -L "$compat" && ! -v BA_CLIENT_HOME ]]
[[ -z ${BA_ISOLATED_SCENE:-} && -z ${BA_QUICK_TRIAL:-} && -z ${BA_PLAYER_MOVEMENT:-} &&
   -z ${BA_PLAYER_PACING:-} && -z ${BA_CAPACITY_SEARCH:-} ]]
out="$PWD/evidence/cityworld"
mkdir -p "$PWD/evidence"
mkdir "$out" "$out/frames" "$out/settings"
bash ci/mods.sh
stage=$(mktemp -d "$root/ba-city-pin-XXXXXXXX")
curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
  --retry 3 --max-time 180 --max-filesize 4408931 \
  'https://github.com/Sablednah/CityWorld-ReForged/releases/download/v8.1.0/cityworld-8.1.0%2Bmc1.21.1.jar' \
  -o "$stage/cityworld.jar"
[[ $(stat -c %s "$stage/cityworld.jar") == 4408931 ]]
digest=68f8e159f7b4fa458d61eb9d075af93780ae16295c4118685581bbe02ef58770
[[ "$(sha256sum "$stage/cityworld.jar" | cut -d' ' -f1)" == "$digest" ]]
cp "$stage/cityworld.jar" "$compat/cityworld.jar"
shopt -s dotglob nullglob
jars=("$compat"/*.jar)
[[ ${#jars[@]} == 3 ]]
for mod in tacz gore cityworld; do
  [[ -s "$compat/$mod.jar" && ! -L "$compat/$mod.jar" ]]
done
(cd "$compat" && sha256sum tacz.jar gore.jar cityworld.jar) > "$out/pins.txt"
printf 'BA_CITYWORLD_PIN asset=950154088 bytes=4408931 sha256=%s\n' "$digest"

export BA_CLIENT_HOME LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "$root/ba-client-city-XXXXXXXX")
mkdir "$BA_CLIENT_HOME/frames"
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
lang:en_us
OPTIONS
rc=0
(
  cd main
  timeout -k 30s 22m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon \
    --console=plain --max-workers=2 -PbaClientSmoke "-PcompatDir=$compat" runClient
) 2>&1 | tee "$BA_CLIENT_HOME/launch.log" | awk '
  /BA_CLIENT / {
    row=substr($0, index($0,"BA_CLIENT "))
    # Never echo arbitrary game exceptions, exported file paths or unrelated traces.
    if (row ~ /^BA_CLIENT (FAIL|DEATH)( |$)/) {
      print "BA_CLIENT FAIL reason=client_or_player"
      bad=1
    } else if (row ~ /^BA_CLIENT CITY(WORLD|_[A-Z_]+) /) {
      if (row !~ /^[A-Za-z0-9 _.:=,+%-]+$/ || length(row)>4096) {
        print "BA_CLIENT FAIL reason=unsafe_city_record"
        bad=1
      } else print row
    }
    fflush()
  }
  /OutOfMemoryError|GC overhead limit|Cannot allocate memory/ {oom=1}
  match($0, /[A-Za-z0-9_]+\.java:[0-9]+(: error:)?/) {if (errors++ < 16) print substr($0,RSTART,RLENGTH)}
  END {printf "BA_CITYWORLD_LAUNCH oom=%d\n", oom; if (bad) exit 1}
' | tee "$out/steps.log" || rc=$?
printf 'BA_CITYWORLD_EXIT code=%d\n' "$rc" | tee -a "$out/steps.log"
# Keep partial captures on failure. Accept only files within this session.
for frame in "$BA_CLIENT_HOME"/frames/*.png; do
  # The smoke driver's step remains TITLE in discovery. Its abort image is not a planned view.
  if [[ ${frame##*/} == 0-TITLE.png ]]; then
    [[ -f "$frame" && "$(realpath "$frame")" == "$frame" ]]
    if grep -Eq '^BA_CLIENT CITYWORLD abort=CAMERA phase=(FIRST|RECOVERY|CONTROL) screen=none ' "$out/steps.log"; then
      mkdir "$out/diagnostic"
      cp -- "$frame" "$out/diagnostic/0-TITLE.png"
    fi
    continue
  fi
  if (( rc != 0 )) && [[ ${frame##*/} != city-* ]]; then continue; fi
  [[ -f "$frame" && "$(realpath "$frame")" == "$frame" &&
     ${frame##*/} =~ ^city-(FIRST|RECOVERY|CONTROL)-(spawn|overhead|s[12]-(objective|(NATO|EDC)-[12]-[0-5]))[.]png$ ]]
  cp -- "$frame" "$out/frames/"
done
for phase in first recovery control; do
  folder="$BA_CLIENT_HOME/config/cityworld/exports/ba-$phase"
  [[ -d "$folder" ]] || continue
  [[ "$(realpath "$folder")" == "$folder" ]]
  mkdir "$out/settings/$phase"
  (cd "$folder" && find . -type f -name '*.json' -exec cp --parents -- '{}' "$out/settings/$phase/" +)
done
java -Djava.awt.headless=true ci/CityViews.java
python3 -B integration/cityworld.py --exports
[[ $rc == 0 ]]
grep -Fxq 'BA_CITYWORLD_LAUNCH oom=0' "$out/steps.log"
! grep -q '^BA_CLIENT FAIL ' "$out/steps.log" || exit 1
for phase in first recovery control; do
  [[ -d "$out/settings/$phase" && -n "$(find "$out/settings/$phase" -type f -name '*.json' -print -quit)" ]]
done
captures=("$out"/frames/*.png)
[[ ${#captures[@]} -gt 0 ]]
grep -Fxq 'BA_CLIENT CITYWORLD PASS identities=3 recovered=true cleaned=true' "$out/steps.log"
