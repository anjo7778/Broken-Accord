#!/usr/bin/env bash
# From repository root in one clean, isolated hosted job per variant.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted ]]
variant=${1:?expected baseline, lithium, targeting or both}
case "$variant" in baseline|lithium|targeting|both) ;; *) exit 2 ;; esac
dest="$RUNNER_TEMP/ba-profile-$variant"
mkdir "$dest"
# Keep gameplay dependencies identical in all four jobs.
bash ci/mods.sh
cp "$RUNNER_TEMP/compat/tacz.jar" "$RUNNER_TEMP/compat/gore.jar" "$dest/"
(cd performance && bash gradlew --no-daemon --max-workers=2 profileJar jar)
cp performance/build/profile/ba-integrated-profile.jar "$dest/"
if [[ "$variant" == targeting || "$variant" == both ]]; then
    cp performance/build/libs/brokenaccord-performance-1.0.0.jar "$dest/"
fi
trial=${BA_OPTIONAL_OPTIMIZER:-none}
if [[ "$trial" != none && "$variant" != baseline ]]; then
    echo "Run renderer or memory trials on the unoptimized gameplay stack only" >&2
    exit 2
fi
if [[ "$variant" == lithium || "$variant" == both ]]; then trial=lithium; fi
case "$trial" in
    none) ;;
    lithium) [[ "$variant" == lithium || "$variant" == both ]] || exit 2
        project=gvQqBUqZ; version=RXHf27Wv ;;
    sodium) project=AANobbMI; version=Pb3OXVqC ;;
    immediatelyfast) project=5ZwdcRci; version=xcQYt0Uy ;;
    entityculling) project=NNAgCjsB; version=p1xJ9gcC ;;
    ferritecore) project=uXXizFIs; version=CnpoQxCx ;;
    *) exit 2 ;;
esac
if [[ "$trial" != none ]]; then
    metadata="$RUNNER_TEMP/$trial-$version.json"
    fetch() {
        curl --fail --silent --show-error --location --proto '=https' --retry 3 --max-time 180 \
            --user-agent 'Broken-Accord/CI (https://github.com/anjo7778/Broken-Accord)' "$1" -o "$2"
    }
    fetch "https://api.modrinth.com/v2/version/$version" "$metadata"
    jq -e --arg ver "$version" --arg project "$project" '.id==$ver and .project_id==$project and
        (.game_versions|index("1.21.1")!=null) and (.loaders|index("neoforge")!=null)' "$metadata" >/dev/null
    url=$(jq -er '.files[] | select(.primary) | .url' "$metadata")
    hash=$(jq -er '.files[] | select(.primary) | .hashes.sha512' "$metadata")
    [[ "$url" == "https://cdn.modrinth.com/data/$project/versions/$version/"*.jar ]]
    [[ "$hash" =~ ^[0-9a-f]{128}$ ]]
    fetch "$url" "$dest/$trial.jar"
    (cd "$dest" && printf '%s  %s.jar\n' "$hash" "$trial" | sha512sum -c -)
fi
sha256sum "$dest"/*.jar
printf 'BA_PROFILE_DIR=%s\nBA_VARIANT=%s\n' "$dest" "$variant" >> "$GITHUB_ENV"
