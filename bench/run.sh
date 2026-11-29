#!/usr/bin/env bash
# Runs joern-ext over the corpus and collects stats.json per project into bench/results/.
#
#   bench/run.sh [--only <name>] [--language <LANG>]
#
# Requires: git, jq, a staged runner (sbt runner/stage) and, for non-Solidity projects, JOERN_HOME.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
RUNNER=${RUNNER:-$ROOT/runner/target/universal/stage/bin/joern-ext}
WORK=${WORK:-$HERE/work}
RESULTS=${RESULTS:-$HERE/results}
ONLY=""
LANG_FILTER=""

while [ $# -gt 0 ]; do
  case "$1" in
    --only) ONLY="$2"; shift 2 ;;
    --language) LANG_FILTER="$2"; shift 2 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done

command -v jq >/dev/null || { echo "jq is required" >&2; exit 1; }
[ -x "$RUNNER" ] || { echo "runner not found at $RUNNER; run 'sbt runner/stage' first" >&2; exit 1; }
mkdir -p "$WORK" "$RESULTS"

jq -c '.projects[]' "$HERE/corpus.json" | while read -r project; do
  name=$(echo "$project" | jq -r .name)
  language=$(echo "$project" | jq -r .language)
  url=$(echo "$project" | jq -r .url)
  ref=$(echo "$project" | jq -r .ref)
  subdir=$(echo "$project" | jq -r .subdir)
  [ -n "$ONLY" ] && [ "$ONLY" != "$name" ] && continue
  [ -n "$LANG_FILTER" ] && [ "$LANG_FILTER" != "$language" ] && continue

  checkout="$WORK/$name"
  if [ ! -d "$checkout/.git" ]; then
    echo "== cloning $name ($ref)"
    if ! git clone --quiet --depth 1 --branch "$ref" "$url" "$checkout"; then
      echo "   clone failed, skipping"
      jq -n --arg name "$name" --arg language "$language" '{project: $name, status: "clone-failed", language: $language}' > "$RESULTS/$name.json"
      continue
    fi
  fi
  commit=$(git -C "$checkout" rev-parse HEAD)
  out="$WORK/$name.out"
  rm -rf "$out"
  echo "== analysing $name ($language @ $commit)"
  start=$(date +%s)
  if "$RUNNER" run --in "$checkout/$subdir" --out "$out" --language "$language" --exclude-regex '.*(test|tests|mocks?|node_modules|lib)/.*' 2> "$out.log"; then
    status=ok
  else
    status=failed
    echo "   failed, see $out.log"
  fi
  end=$(date +%s)
  if [ -f "$out/stats.json" ]; then
    jq --arg name "$name" --arg commit "$commit" --arg status "$status" --argjson seconds $((end - start)) \
      '. + {project: $name, commit: $commit, status: $status, seconds: $seconds}' "$out/stats.json" > "$RESULTS/$name.json"
  else
    jq -n --arg name "$name" --arg commit "$commit" --arg status "$status" --arg language "$language" \
      '{project: $name, commit: $commit, status: $status, language: $language}' > "$RESULTS/$name.json"
  fi
  echo "   -> $RESULTS/$name.json"
done

echo
echo "project | language | status | files | methods | calls | call resolution | type recovery | entry points | seconds"
for f in "$RESULTS"/*.json; do
  jq -r '[.project, .language, .status, (.files // "-"), (.methods // "-"), (.callsNonOperator // "-"), (.callResolutionRatio // "-"), (.typeRecoveryRatio // "-"), (.entryPoints // "-"), (.seconds // "-")] | join(" | ")' "$f"
done
