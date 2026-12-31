set -euo pipefail
mkdir -p "$RUNNER_TEMP/compat"
cd "$RUNNER_TEMP/compat"
fetch() { curl --fail --silent --show-error --location --proto '=https' --retry 3 --max-time 180 "$1" -o "$2"; }
fetch https://api.modrinth.com/v2/version/ynVt8gti version.json
url=$(jq -er '.files[] | select(.primary and .filename=="tacz-neoforge-1.21.1-1.2.0-hotfix2.jar") | .url' version.json)
[[ "$url" == https://cdn.modrinth.com/* ]]
fetch "$url" tacz.jar
fetch https://edge.forgecdn.net/files/10667/466/gore-ragdoll-0.6.1-neoforge-mc1.21.1.jar gore.jar
sha256sum -c <<'SUM'
b7e1ce718ae38d62fa20d50708038265128350c1f9b363c21ca084613c8d6ce1  tacz.jar
ff2a28746a1a7b3cf465671832a931de8d69ab775cafe37450107d10b4fad05f  gore.jar
SUM
