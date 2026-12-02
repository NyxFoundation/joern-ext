#!/bin/sh
# Rebuild the diagrams in the top-level README from the examples in this directory.
#
#   docs/examples/generate.sh > docs/examples/gallery.md
#
# Needs a built runner (`sbt runner/stage`) and, for PHP, a `php` on PATH. Every diagram in the
# README comes from here: the graph is the tool's, not a drawing of what it ought to find.
set -e
RUNNER=${RUNNER:-runner/target/universal/stage/bin/joern-ext}
OUT=${OUT:-$(mktemp -d)}
HERE=$(dirname "$0")

for pair in solidity:SOLIDITY java:JAVASRC go:GOLANG python:PYTHONSRC \
            javascript:JSSRC php:PHP c:NEWC rust:RUST; do
  lang=${pair%%:*}
  frontend=${pair##*:}
  "$RUNNER" run -i "$HERE/$lang" --language "$frontend" -o "$OUT/$lang" >/dev/null
  "$RUNNER" flows --cpg "$OUT/$lang/cpg.bin" --out "$OUT/$lang" >/dev/null
  printf '## %s\n\n' "$lang"
  "$HERE/to-table.py" --language "$lang" --flows "$OUT/$lang/flows.json" --file "docs/examples/$lang"
  printf '\n'
  "$HERE/to-mermaid.py" --flows "$OUT/$lang/flows.json"
  printf '\n'
  "$HERE/to-svg.py" --flows "$OUT/$lang/flows.json" --out "$HERE/../assets/flow-$lang.svg"
done
