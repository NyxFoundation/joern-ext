#!/usr/bin/env python3
"""Turn `golang.org/x/tools/cmd/callgraph` output into the TSV that compare.py reads.

    go run golang.org/x/tools/cmd/callgraph@latest -algo=static \
      -format='{{.Caller}}\t{{.Callee}}' ./... \
      | bench/callgraph/from-go-callgraph.py --module github.com/you/yourmod > cg-go.tsv

The two sides name the same function differently, and the differences are spelling, not meaning:

  * x/tools writes a method's receiver as a parenthesised type, `(*pkg.T).M` or `(pkg.T).M`;
    gosrc2cpg writes `pkg.T.M`
  * gosrc2cpg names the module's root package `main`, as the source does; x/tools names it by its
    import path

Anything this script cannot map it leaves alone, so a mismatch shows up in the comparison as a
difference rather than being silently absorbed.
"""
from __future__ import annotations

import argparse, re, sys

RECEIVER = re.compile(r"^\((\*?)([^)]+)\)\.")


def normalise(name: str, module: str | None) -> str:
    m = RECEIVER.match(name)
    if m:
        name = f"{m.group(2)}.{name[m.end():]}"
    if module and name.startswith(module + "."):
        name = "main." + name[len(module) + 1 :]
    return name


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--module", help="module path, mapped onto `main` for the root package")
    args = ap.parse_args()
    for line in sys.stdin:
        if "\t" not in line:
            continue
        caller, callee = line.rstrip("\n").split("\t", 1)
        print(f"{normalise(caller, args.module)}\t{normalise(callee, args.module)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
