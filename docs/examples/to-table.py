#!/usr/bin/env python3
"""One markdown row per finding: where it comes in, what flows, where it ends.

    docs/examples/to-table.py --language Go --flows out/flows.json

The same `flows.json` the diagrams are drawn from, read as a line instead. Used by
`docs/examples/generate.sh` to build the table in the top-level README.
"""
from __future__ import annotations

import argparse, json, pathlib, sys


# label, background, and the simple-icons slug shields.io draws the mark from
BADGES = {
    "solidity": ("Solidity", "363636", "solidity", "white"),
    "java": ("Java", "437291", "openjdk", "white"),
    "go": ("Go", "00ADD8", "go", "white"),
    "python": ("Python", "3776AB", "python", "white"),
    "javascript": ("JavaScript", "F7DF1E", "javascript", "black"),
    "typescript": ("TypeScript", "3178C6", "typescript", "white"),
    "kotlin": ("Kotlin", "7F52FF", "kotlin", "white"),
    "php": ("PHP", "777BB4", "php", "white"),
    "c": ("C", "A8B9CC", "c", "black"),
    "rust": ("Rust", "000000", "rust", "white"),
}


def badge(language: str, link: str) -> str:
    label, colour, slug, ink = BADGES.get(language, (language.title(), "555555", "", "white"))
    logo = f"&logo={slug}&logoColor={ink}" if slug else ""
    return f"[![{label}](https://img.shields.io/badge/{label}-{colour}?style=flat-square{logo})]({link})"


def code(text: str, limit: int = 34) -> str:
    text = " ".join(text.split())
    if len(text) > limit:
        text = text[: limit - 1] + "…"
    return "`" + text.replace("|", "\\|").replace("`", "'") + "`"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--language", required=True)
    ap.add_argument("--flows", required=True)
    ap.add_argument("--file", required=True, help="the example this came from, linked from the row")
    args = ap.parse_args()

    report = json.loads(pathlib.Path(args.flows).read_text(encoding="utf-8"))
    results = report.get("results") or []
    if not results:
        print(f"| {badge(args.language, args.file)} | — | — | — |")
        return 0
    finding = max(results, key=lambda r: (len(r["steps"]), r["source"]["kind"] != "ENTRY_POINT"))
    entry = (finding.get("entryPoint") or ["—"])[0]
    source = finding["source"]
    sink = finding["sink"]
    tag = (sink["tags"] or ["—"])[0]
    print(
        f"| {badge(args.language, args.file)} | `{entry}` | "
        f"{code(source['code'])} → … → {code(sink['code'])} | `{tag}` |"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
