#!/usr/bin/env bash
# A title-screen check only. Keep binaries, game files and raw logs on the disposable runner.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ ${GITHUB_REPOSITORY:-} == anjo7778/Broken-Accord && ${GITHUB_REF:-} == refs/heads/integration/next ]]
dir=$(bash provider-trial/fetch.sh)
[[ -d "$dir" && ! -L "$dir" && "$dir" == "${RUNNER_TEMP:?}"/ba-ragdollified.???????? ]]
python3 -B - "$dir" <<'PY'
from pathlib import Path
import re
import sys
import tomllib
import zipfile

folder = Path(sys.argv[1])
if {p.name for p in folder.rglob("*.jar")} != {"ragdollified.jar", "tacz.jar"}:
    sys.exit("Unexpected provider inputs")
for mod in ("ragdollified", "tacz"):
    path = folder / (mod + ".jar")
    if path.is_symlink() or not path.is_file():
        sys.exit("Missing pinned input")
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if names.count("META-INF/neoforge.mods.toml") != 1:
            sys.exit("Ambiguous NeoForge metadata")
        meta = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode())
        if [m["modId"] for m in meta["mods"]] != [mod]:
            sys.exit("Unexpected direct mod inventory")
        required = sorted(d["modId"] for d in meta.get("dependencies", {}).get(mod, [])
                          if d.get("type", "required") == "required")
        if any(not re.fullmatch("[a-z][a-z0-9_]{1,63}", name) for name in required):
            sys.exit("Invalid dependency ID")
        print("BA_PROVIDER ARCHIVE", "id=" + mod, "required=" + (",".join(required) or "none"),
              "nested=" + str(sum(p.endswith(".jar") for p in names)),
              "native=" + str(sum(p.endswith((".so", ".dll", ".dylib")) for p in names)))
PY
export BA_PROVIDER_HOME
BA_PROVIDER_HOME=$(mktemp -d "$RUNNER_TEMP/ba-client-provider-XXXXXXXX")
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
printf '%s\n' version:3955 onboardAccessibility:false pauseOnLostFocus:false maxFps:30 enableVsync:false > "$BA_PROVIDER_HOME/options.txt"
log="$BA_PROVIDER_HOME/launch.log"
(
  cd main
  timeout -k 30s 12m xvfb-run -a -s '-screen 0 1920x1080x24' bash gradlew --no-daemon \
    --console=plain --max-workers=2 -I ../integration/provider.init.gradle "-PcompatDir=$dir" runClient
) 2>&1 | tee "$log" | awk '
  match($0, /BA_PROVIDER TITLE ticks=20 main=0\.1\.0 tacz=[[:alnum:]._+-]+ ragdollified=[[:alnum:]._+-]+ gore=false trauma=false world=false$/) {
    print substr($0, RSTART); titles++
  }
  /BA_PROVIDER FAIL / {
    if (!failed && match($0, /BA_PROVIDER FAIL (home|profile|client_state|overlay_timeout|title_timeout)$/))
      print substr($0, RSTART)
    failed=1
  }
  END {
    if (titles != 1) print "BA_PROVIDER valid_titles=" (titles+0)
    exit !(titles == 1 && !failed)
  }
'
printf 'BA_PROVIDER STARTUP sha=%s attempt=%s gameplay=unverified\n' "$GITHUB_SHA" "$GITHUB_RUN_ATTEMPT"
