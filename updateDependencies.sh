#!/usr/bin/env bash
# Bumps joernVersion (latest Joern release on Maven Central) and the matching cpgVersion in build.sbt.
#   ./updateDependencies.sh [--non-interactive]
set -euo pipefail

NON_INTERACTIVE=${1:-}
latest_joern=$(curl -sSf https://repo1.maven.org/maven2/io/joern/x2cpg_3/maven-metadata.xml | grep '<latest>' | sed 's/[ ]*<latest>\(.*\)<\/latest>/\1/')
current_joern=$(grep 'val joernVersion' build.sbt | sed 's/.*"\(.*\)"/\1/')

if [ "$latest_joern" == "$current_joern" ]; then
  echo "joern: unchanged ($current_joern)"
  exit 0
fi

cpg=$(curl -sSf "https://raw.githubusercontent.com/joernio/joern/v${latest_joern}/build.sbt" | grep 'val cpgVersion' | sed 's/.*"\(.*\)"/\1/')
echo "joern: $current_joern -> $latest_joern (cpg $cpg)"
if [ "$NON_INTERACTIVE" != "--non-interactive" ]; then
  read -r -p "apply? [Y/n] " answer
  if [ -n "$answer" ] && [ "$answer" != "y" ] && [ "$answer" != "Y" ]; then exit 1; fi
fi
sed -i.bak "s/val joernVersion = \".*\"/val joernVersion = \"$latest_joern\"/" build.sbt
sed -i.bak "s/val cpgVersion   = \".*\"/val cpgVersion   = \"$cpg\"/" build.sbt
rm -f build.sbt.bak
echo "updated build.sbt"
