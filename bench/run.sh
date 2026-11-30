#!/usr/bin/env bash
# Runs joern-ext over the corpus and collects stats.json per project into bench/results/.
#
#   bench/run.sh [--only <name>] [--language <LANG>] [--with-deps]
#
# --with-deps runs each project's "setup" command once (e.g. creating a virtualenv) and passes
# --with-dependencies to the runner; results are written as <name>+deps.json.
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
WITH_DEPS=""

while [ $# -gt 0 ]; do
  case "$1" in
    --only) ONLY="$2"; shift 2 ;;
    --language) LANG_FILTER="$2"; shift 2 ;;
    --with-deps) WITH_DEPS=1; shift ;;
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
  setup=$(echo "$project" | jq -r '.setup // empty')
  extra_args=$(echo "$project" | jq -r '(.frontendArgs // []) | map("--frontend-arg \(.)") | join(" ")')
  deps_path=$(echo "$project" | jq -r '.depsPath // empty')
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
  suffix=""
  deps_args=""
  if [ -n "$WITH_DEPS" ]; then
    suffix="+deps"
    deps_args="--with-dependencies${deps_path:+ --dependencies-path $deps_path}"
    # dependencies vendored as git submodules (Foundry's lib/): a depth-1 clone leaves them empty
    if [ -f "$checkout/.gitmodules" ] && [ ! -f "$checkout/.bench-submodules-done" ]; then
      echo "== submodules for $name"
      git -C "$checkout" submodule update --init --recursive --depth 1 --quiet && touch "$checkout/.bench-submodules-done" || echo "   submodule init failed"
    fi
    if [ -n "$setup" ] && [ ! -f "$checkout/.bench-setup-done" ]; then
      echo "== setup for $name: $setup"
      (cd "$checkout" && bash -c "$setup") && touch "$checkout/.bench-setup-done" || echo "   setup failed"
    fi
  fi
  out="$WORK/$name$suffix.out"
  rm -rf "$out"
  echo "== analysing $name ($language @ $commit)"
  start=$(date +%s)
  exclude='.*(test|tests|mocks?|node_modules|lib)/.*'
  input="$checkout/$subdir"
  # With --with-deps the frontends need the build files at the repository root (pom.xml, go.mod, composer.json,
  # foundry.toml, ...), and Solidity dependencies are sources under lib/ or node_modules/: analyse the whole
  # checkout and only exclude tests
  if [ -n "$WITH_DEPS" ]; then
    exclude='.*(test|tests|mocks?|scripts?|\.github)/.*'
    input="$checkout"
  fi
  # shellcheck disable=SC2086
  if "$RUNNER" run --in "$input" --out "$out" --language "$language" --exclude-regex "$exclude" $extra_args $deps_args 2> "$out.log"; then
    status=ok
  else
    status=failed
    echo "   failed, see $out.log"
  fi
  end=$(date +%s)
  # the findings the tagged CPG actually yields: what the whole pipeline is for, and the number that
  # moves when a source, sink or semantics rule changes
  findings=null
  if [ "$status" = ok ] && [ -f "$out/cpg.bin" ]; then
    if "$RUNNER" flows --cpg "$out/cpg.bin" --out "$out" > /dev/null 2> "$out.flows.log"; then
      findings=$(jq -r '.findings' "$out/flows.json")
    else
      echo "   flows failed, see $out.flows.log"
    fi
  fi
  if [ -f "$out/stats.json" ]; then
    jq --arg name "$name" --arg commit "$commit" --arg status "$status" --argjson seconds $((end - start)) \
      --argjson findings "$findings" \
      '. + {project: $name, commit: $commit, status: $status, seconds: $seconds, findings: $findings}' "$out/stats.json" > "$RESULTS/$name$suffix.json"
  else
    jq -n --arg name "$name" --arg commit "$commit" --arg status "$status" --arg language "$language" \
      '{project: $name, commit: $commit, status: $status, language: $language}' > "$RESULTS/$name$suffix.json"
  fi
  echo "   -> $RESULTS/$name$suffix.json"
done

echo
echo "project | language | status | files | methods | calls | call resolution | type recovery | entry points | seconds"
for f in "$RESULTS"/*.json; do
  jq -r '[.project, .language, .status, (.files // "-"), (.methods // "-"), (.callsNonOperator // "-"), (.callResolutionRatio // "-"), (.typeRecoveryRatio // "-"), (.entryPoints // "-"), (.seconds // "-")] | join(" | ")' "$f"
done
