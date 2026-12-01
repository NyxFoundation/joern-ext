#!/usr/bin/env python3
"""Score joern-ext against SmartBugs Curated.

143 annotated Solidity contracts, each vulnerability recorded with its CATEGORY and its LINES, so
unlike the webapp corpora this one localises to a line rather than a file.

Only two of its ten categories are reachability questions, and those are the only ones scored:

    unchecked_low_level_calls   a call whose return value is never checked      75
    reentrancy                  an external call made before state is settled   32

The rest - arithmetic overflow, bad randomness, access control, front-running, time manipulation -
are not questions about whether data reaches somewhere. A source-to-sink model has nothing to say
about them, and scoring them would measure the choice of corpus rather than the tool.

    bench/smartbugs/score.py --flows <flows.json> --truth <vulnerabilities.json> [--window 3]
"""
from __future__ import annotations

import argparse, json, pathlib, sys
from collections import defaultdict

SCORED = {"unchecked_low_level_calls", "reentrancy"}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--flows", required=True)
    ap.add_argument("--truth", required=True)
    ap.add_argument("--window", type=int, default=3,
                    help="lines of slack when matching a finding to an annotated line; a call and "
                         "the statement that should have checked it are not always the same line")
    args = ap.parse_args()

    truth = json.loads(pathlib.Path(args.truth).read_text())
    report = json.loads(pathlib.Path(args.flows).read_text())

    # findings by file basename -> the lines they point at
    found: dict[str, set[int]] = defaultdict(set)
    for r in report["results"]:
        for place in (r["source"], r["sink"]):
            name = pathlib.Path(place.get("file") or "").name
            line = place.get("line")
            if name and isinstance(line, (int, float)):
                found[name].add(int(line))

    stats = defaultdict(lambda: dict(hit=0, total=0, files=0))
    flagged_files, scored_files = set(), set()
    for contract in truth:
        name = pathlib.Path(contract["path"]).name
        relevant = [v for v in contract["vulnerabilities"] if v["category"] in SCORED]
        if not relevant:
            continue
        scored_files.add(name)
        lines = found.get(name, set())
        if lines:
            flagged_files.add(name)
        for v in relevant:
            cat = v["category"]
            stats[cat]["total"] += 1
            if any(abs(l - w) <= args.window for w in v["lines"] for l in lines):
                stats[cat]["hit"] += 1

    print(f"{'category':<28} {'hit':>5} {'total':>6} {'recall':>7}")
    th = tt = 0
    for cat in sorted(stats):
        c = stats[cat]
        th += c["hit"]; tt += c["total"]
        print(f"{cat:<28} {c['hit']:5} {c['total']:6} {c['hit']/c['total']:7.2f}")
    print("-" * 49)
    print(f"{'TOTAL':<28} {th:5} {tt:6} {th/tt if tt else 0:7.2f}")
    print()
    print(f"contracts carrying a scored vulnerability: {len(scored_files)}, of which flagged somewhere: {len(flagged_files)}")
    print(f"line match window: +/-{args.window}")
    print("not scored: arithmetic, bad_randomness, access_control, denial_of_service, front_running,")
    print("            time_manipulation, short_addresses - none is a reachability question")
    return 0


if __name__ == "__main__":
    sys.exit(main())
