#!/usr/bin/env bash
# Run from repository root. Keep the synthetic map preview in its own unchanged job.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${GITHUB_SHA:-} =~ ^[0-9a-f]{40}$ ]]
export BA_CLIENT_HOME LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_CLIENT_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-client-map-XXXXXXXX")
work=$(mktemp -d "$RUNNER_TEMP/greene-src-XXXXXXXX")
stage="$work/map-preview/src/clientSmoke/java/org/brokenaccord"
export BA_GREENE_LAYOUT=${BA_GREENE_LAYOUT:-greene}
[[ $BA_GREENE_LAYOUT == greene || $BA_GREENE_LAYOUT == city ]]
out="$PWD/evidence/$BA_GREENE_LAYOUT"
mkdir -p "$PWD/evidence" "$stage" "$work/main"
mkdir "$out"
cp -R main/{build.gradle,gradle,gradle.properties,gradlew,settings.gradle,src} "$work/main/"
cp maps/src/main/java/org/brokenaccord/{BreakthroughCity,CityBlocks,CityBuildings,CityDistrict,CityLayout,CityQuarter,CityQuays}.java "$stage/"
cp maps/preview/{GreeneStreet,SohoStreet,CityFurnishing,CityInteriors}.java "$stage/"
# Register under the existing client mod only in the disposable preview copy.
sed 's/^@Mod("citywalk")$/@Mod(value="brokenaccord", dist=net.neoforged.api.distmarker.Dist.CLIENT)/' maps/preview/CityWalk.java > "$stage/CityWalk.java"
grep -q '^@Mod(value="brokenaccord"' "$stage/CityWalk.java"
touch "$BA_CLIENT_HOME/citywalk.private"
cat > "$BA_CLIENT_HOME/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
pauseOnLostFocus:false
fullscreen:false
lang:en_us
guiScale:3
renderDistance:12
simulationDistance:8
maxFps:30
enableVsync:false
tutorialStep:none
OPTIONS
printf 'commit=%s run=%s attempt=%s job=%s\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$GITHUB_JOB" > "$out/steps.log"
(cd "$stage" && sha256sum *.java) >> "$out/steps.log"
rc=0
(
  cd "$work/main"
  timeout -k 30s 16m xvfb-run -a -s '-screen 0 2048x1152x24' bash gradlew --no-daemon --max-workers=2 -PbaMapPreview runClient
) 2>&1 | tee "$work/client.log" | awk '
  match($0, /GREENE_(PLAN|ENTRY|READBACK|FRAME) .+$|CITY_(BLOCK|CANDIDATE) .+$|CITY_WALK_READY revision=[0-9]+ layout=(city|greene) .+$/) {print substr($0,RSTART); fflush()}
  /CityWalk.java:|SohoStreet.java:|GreeneStreet.java:|CityFurnishing.java:|Exception: |error: |OutOfMemoryError/ {print substr($0,1,320)}
' | tee -a "$out/steps.log" || rc=$?
for i in {0..11}; do
  file="$BA_CLIENT_HOME/walk-$i.png"
  if [[ -s $file && ! -L $file ]]; then cp "$file" "$out/"; fi
done
(( rc == 0 )) || exit "$rc"
grep -q '^GREENE_ENTRY address=62 Greene .*opened=true restored=true' "$out/steps.log"
grep -q '^GREENE_READBACK lots=21 .*counts={minecraft=[0-9]*} fallback=\[' "$out/steps.log"
if [[ $BA_GREENE_LAYOUT == city ]]; then
  grep -q '^CITY_WALK_READY revision=11 layout=city ' "$out/steps.log"
  [[ $(grep -c '^CITY_BLOCK ' "$out/steps.log") == 9 ]]
  [[ $(grep -c '^GREENE_READBACK ' "$out/steps.log") == 9 ]]
  [[ $(grep '^CITY_CANDIDATE ' "$out/steps.log" | cut -d' ' -f2 | sort -u | wc -l) == 11 ]]
else
  grep -q '^CITY_WALK_READY revision=11 layout=greene ' "$out/steps.log"
fi
java -Djava.awt.headless=true maps/preview/GreeneReview.java "$out" | tee -a "$out/steps.log"
echo "$BA_GREENE_LAYOUT vanilla capture finished. Human visual review and gameplay checks pending." >> "$GITHUB_STEP_SUMMARY"
