#!/usr/bin/env python3
"""Score joern-ext against the OWASP Benchmark.

The recall harness in bench/recall measures recall and says plainly that it cannot measure
precision, because a bug-fix corpus has no negative cases. This one does: the OWASP Benchmark ships
2740 test cases, each labelled `real vulnerability` true or false, so the safe variants are the
control group that makes a false positive countable.

    bench/owasp/score.py --flows <flows.json> --expected <expectedresults-1.2.csv>

Scoring is per test case, at file granularity, which is how the Benchmark itself scores a SAST tool:
a case counts as flagged when any finding's source or sink lands in its file.

Only the categories this project models are scored. The Benchmark also covers weak randomness, weak
hashing, insecure cookies and broken crypto, none of which are reachability questions, and counting
them would say more about the scoring than about the tool.
"""
from __future__ import annotations

import argparse, csv, json, pathlib, re, sys
from collections import defaultdict

# Benchmark category -> the joern-ext finding categories that answer it
SCORED = {
    "cmdi": {"command"},
    "pathtraver": {"file"},
    "sqli": {"sql"},
    "xss": {"xss"},
    "ldapi": {"ldap"},
    "xpathi": {"xpath", "code"},
    "trustbound": {"request", "xss"},
}
NOT_MODELLED = {"crypto", "hash", "securecookie", "weakrand"}

TEST = re.compile(r"(BenchmarkTest\d+)")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--flows", required=True)
    ap.add_argument("--expected", required=True)
    ap.add_argument("--by-category", action="store_true")
    ap.add_argument("--any-category", action="store_true",
                    help="count a case as flagged whatever category we gave it; our taxonomy and the "
                         "Benchmark's do not line up 1:1 and the strict score understates that")
    args = ap.parse_args()

    expected = {}
    with open(args.expected) as fh:
        for row in csv.reader(fh):
            if not row or row[0].startswith("#"):
                continue
            name, category, real = row[0].strip(), row[1].strip(), row[2].strip().lower() == "true"
            expected[name] = (category, real)

    report = json.loads(pathlib.Path(args.flows).read_text())
    flagged: dict[str, set[str]] = defaultdict(set)
    for r in report["results"]:
        for place in (r["source"], r["sink"]):
            m = TEST.search(place.get("file") or "")
            if m:
                flagged[m.group(1)].add(r.get("category") or "")

    rows = defaultdict(lambda: dict(tp=0, fp=0, fn=0, tn=0))
    for name, (category, real) in expected.items():
        if category in NOT_MODELLED:
            continue
        wanted = SCORED.get(category)
        if wanted is None:
            continue
        found = flagged.get(name, set())
        hit = bool(found) if args.any_category else bool(found & wanted)
        key = "tp" if (hit and real) else "fp" if (hit and not real) else "fn" if real else "tn"
        rows[category][key] += 1

    def line(label: str, c: dict[str, int]) -> str:
        tp, fp, fn, tn = c["tp"], c["fp"], c["fn"], c["tn"]
        prec = tp / (tp + fp) if tp + fp else float("nan")
        rec = tp / (tp + fn) if tp + fn else float("nan")
        f1 = 2 * prec * rec / (prec + rec) if prec and rec and prec + rec else float("nan")
        # the Benchmark's own headline: how far above guessing the tool is
        youden = rec - (fp / (fp + tn) if fp + tn else 0)
        return (f"{label:<14} {tp:>5} {fp:>5} {fn:>5} {tn:>5}   {prec:5.2f} {rec:5.2f} {f1:5.2f} "
                f"{youden:6.2f}")

    print(f"{'category':<14} {'TP':>5} {'FP':>5} {'FN':>5} {'TN':>5}   {'prec':>5} {'rec':>5} {'F1':>5} {'score':>6}")
    total = dict(tp=0, fp=0, fn=0, tn=0)
    for category in sorted(rows):
        print(line(category, rows[category]))
        for k in total:
            total[k] += rows[category][k]
    print("-" * 66)
    print(line("TOTAL", total))
    print()
    print("score is the Benchmark's own: recall minus false-positive rate. 0.00 is guessing, 1.00 is perfect.")
    print(f"not scored: {', '.join(sorted(NOT_MODELLED))} - none of them is a reachability question")
    return 0


if __name__ == "__main__":
    sys.exit(main())
