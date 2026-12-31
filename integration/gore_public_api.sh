#!/usr/bin/env bash
# Hosted compatibility evidence only. Read public signatures without loading the mod.
set -euo pipefail
[[ $# == 0 && ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
jarfile="${RUNNER_TEMP:?}/compat/gore.jar"
[[ -f "$jarfile" && ! -L "$jarfile" ]]
digest=ff2a28746a1a7b3cf465671832a931de8d69ab775cafe37450107d10b4fad05f
[[ "$(sha256sum "$jarfile" | cut -d' ' -f1)" == "$digest" ]]
entries=$(jar --list --file "$jarfile")
matches=$(printf '%s\n' "$entries" | LC_ALL=C awk '
  /^dev\/bibble\/activeragdoll\/[A-Za-z0-9_$\/]+\.class$/ &&
  tolower($0) ~ /(event|config|\/api\/|api\.class$)/ {
      sub(/\.class$/, ""); gsub("/", "."); print
  }' | LC_ALL=C sort -u)
types=()
if [[ -n "$matches" ]]; then mapfile -t types <<< "$matches"; fi
printf 'BA_GORE_API sha256=%s candidates=%d\n' "$digest" "${#types[@]}"
if (( ${#types[@]} )); then
  javap -public -classpath "$jarfile" "${types[@]}" | awk '
    /^public / { visible=1; count++ }
    visible && /^(public |  public |})/ { print "BA_GORE_SIGNATURE " $0 }
    /^}/ { visible=0 }
    END { print "BA_GORE_API publicTypes=" count+0 }'
else
  echo 'BA_GORE_API publicTypes=0'
fi
