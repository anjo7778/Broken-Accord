#!/usr/bin/env bash
# Isolated inputs for Lead's GitHub-hosted comparison. Never stage both providers.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
[[ -d "${RUNNER_TEMP:?}" && "$RUNNER_TEMP" == /* ]]
dir=$(mktemp -d "$RUNNER_TEMP/ba-ragdollified.XXXXXXXX")
cd "$dir"
fetch() {
  curl --fail --silent --show-error --proto '=https' --retry 2 --max-time 180 --max-filesize 134217728 "$1" -o "$2"
}
fetch https://api.modrinth.com/v2/version/ynVt8gti version.json
url=$(jq -er '.files[] | select(.primary and .filename=="tacz-neoforge-1.21.1-1.2.0-hotfix2.jar") | .url' version.json)
[[ "$url" == https://cdn.modrinth.com/* ]]
fetch "$url" tacz.jar
echo 'b7e1ce718ae38d62fa20d50708038265128350c1f9b363c21ca084613c8d6ce1  tacz.jar' | sha256sum -c - >&2
fetch https://cdn.modrinth.com/data/PMOR9v1z/versions/HtQi00F1/ragdollified-1.21.1-1.1.0-RELEASE.jar ragdollified.jar
echo '0b9ac416822eb4e6386f07220d94f69357168555813249b487dea995668bbb0d3af940c21d168bd6e65f6b2e433f5c9bbf2817d0d08819cc5e27c854b6066608  ragdollified.jar' | sha512sum -c - >&2
[[ $(stat -c %s ragdollified.jar) == 9469360 ]]
unzip -p ragdollified.jar META-INF/neoforge.mods.toml > provider.toml
python3 - <<'PY'
import sys, tomllib
with open("provider.toml", "rb") as src:
    info = tomllib.load(src)
ids = [mod["modId"] for mod in info["mods"]]
if "ragdollified" not in ids or "activeragdoll" in ids:
    sys.exit("Unexpected provider ID. Review metadata before launch.")
for dependency in info.get("dependencies", {}).get("ragdollified", []):
    print(dependency["modId"], dependency.get("type"), dependency.get("versionRange"), file=sys.stderr)
PY
printf '%s\n' "$dir"
