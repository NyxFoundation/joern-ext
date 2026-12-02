#!/usr/bin/env python3
"""Score joern-ext against the Juliet Test Suite.

Juliet needs no manifest: the ground truth is in the function name. Every test case ships a `_bad`
function that contains the flaw and one or more `_good*` functions that do not, so a finding inside
a `_bad` function is a true positive and one inside a `_good*` function is a false positive. That
makes precision measurable, at function granularity.

    bench/juliet/score.py --flows <flows.json> --src <directory of .c files>

Only the CWEs a source-to-sink model can answer should be passed in. Juliet's buffer-size families
(CWE121 and friends) are not among them: there is no untrusted input in those tests at all, just a
destination smaller than its source, which is a question about sizes rather than about reachability.
"""
from __future__ import annotations

import argparse, json, pathlib, re, sys
from collections import defaultdict

FUNC = re.compile(r"^\s*(?:static\s+)?[A-Za-z_][\w \t\*]*\b(\w+_(bad|good\w*))\s*\(", re.M)


def functions_by_line(path: pathlib.Path) -> list[tuple[int, str, bool]]:
    """(start line, name, is_bad) for every test function, in order."""
    text = path.read_text(encoding="utf-8", errors="replace")
    out = []
    for m in FUNC.finditer(text):
        line = text.count("\n", 0, m.start()) + 1
        out.append((line, m.group(1), m.group(2) == "bad"))
    return sorted(out)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--flows", required=True)
    ap.add_argument("--src", required=True)
    args = ap.parse_args()

    index: dict[str, list[tuple[int, str, bool]]] = {}
    for p in pathlib.Path(args.src).rglob("*.c"):
        funcs = functions_by_line(p)
        if funcs:
            index[p.name] = funcs

    def owning(name: str, line: int) -> tuple[str, bool] | None:
        """The test function a line falls inside: the last one starting at or before it."""
        best = None
        for start, fn, is_bad in index.get(name, []):
            if start <= line:
                best = (fn, is_bad)
            else:
                break
        return best

    report = json.loads(pathlib.Path(args.flows).read_text())
    flagged: set[str] = set()
    for r in report["results"]:
        for place in (r["source"], r["sink"]):
            name, line = pathlib.Path(place.get("file") or "").name, place.get("line")
            if name in index and isinstance(line, (int, float)):
                owner = owning(name, int(line))
                if owner:
                    flagged.add(owner[0])

    tp = fp = fn = tn = 0
    for funcs in index.values():
        for _, name, is_bad in funcs:
            hit = name in flagged
            if is_bad and hit: tp += 1
            elif is_bad: fn += 1
            elif hit: fp += 1
            else: tn += 1

    prec = tp / (tp + fp) if tp + fp else float("nan")
    rec = tp / (tp + fn) if tp + fn else float("nan")
    f1 = 2 * prec * rec / (prec + rec) if prec and rec and prec + rec else float("nan")
    fpr = fp / (fp + tn) if fp + tn else 0.0
    print(f"files {len(index)}   bad {tp + fn}   good {fp + tn}")
    print(f"TP {tp}  FP {fp}  FN {fn}  TN {tn}")
    print(f"precision {prec:.2f}  recall {rec:.2f}  F1 {f1:.2f}  score {rec - fpr:.2f}")
    print("score is recall minus false-positive rate: 0.00 is guessing, 1.00 is perfect.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
