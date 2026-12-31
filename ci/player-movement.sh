#!/usr/bin/env bash
# Run once in a fresh hosted job, from the repository root, before the movement launcher.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
profile=${BA_PLAYER_MOVEMENT:?expected base or movement}
[[ "$profile" == base || "$profile" == movement ]]
compat="${RUNNER_TEMP:?}/compat"
[[ ! -e "$compat" && ! -L "$compat" ]]
bash ci/mods.sh

# Keep the ordinary two pins identical. Never load unverified files into the game.
shopt -s nullglob dotglob
jars=("$compat"/*.jar)
[[ ${#jars[@]} == 2 && -s "$compat/tacz.jar" && -s "$compat/gore.jar" ]]
if [[ "$profile" == movement ]]; then
  stage=$(mktemp -d "$RUNNER_TEMP/ba-movement-pins-XXXXXXXX")
  fetch_movement_pin() {
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
      --retry 3 --max-time 180 "https://edge.forgecdn.net/files/$1" -o "$stage/$2"
  }
  fetch_movement_pin '8661/706/%5BTACZ%5D%20Movement-mc1.21.1-1.0.3.jar' movement.jar
  fetch_movement_pin '7389/814/player-animation-lib-forge-2.0.4%2B1.21.1.jar' playeranimator.jar
  (cd "$stage" && sha256sum -c <<'PINS'
38d7df6ef4912283c2271f180d8f34918ba456b589648f48295e77c6715ff498  movement.jar
dbe5de45f5cd60c0e5e47af14e6d564534a98456e973cf670cb881f6938eee92  playeranimator.jar
PINS
  )
  cp "$stage/movement.jar" "$stage/playeranimator.jar" "$compat/"
  jars=("$compat"/*.jar)
  [[ ${#jars[@]} == 4 ]]
fi
printf 'BA_MOVEMENT_PINS profile=%s files=%d\n' "$profile" "${#jars[@]}"
(cd "$compat" && sha256sum -- *.jar)
