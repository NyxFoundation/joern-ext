#!/usr/bin/env python3
"""Draw one finding from a `flows.json` as a Mermaid flowchart.

    docs/examples/to-mermaid.py --flows out/flows.json

Nothing here is drawn by hand: every node is a node the tool put in the graph, and the chain between
them is the data-flow path it found. Used to generate the diagrams in the top-level README, through
`docs/examples/generate.sh`.
"""
from __future__ import annotations

import argparse, html, json, pathlib, sys


def label(text: str, limit: int = 46) -> str:
    text = " ".join(text.split())
    if len(text) > limit:
        text = text[: limit - 1] + "…"
    # Mermaid takes the label as quoted text; `"` ends it early and `#quot;` is the way back in
    return html.escape(text, quote=False).replace('"', "#quot;")


def pick(results: list[dict], index: int | None) -> dict:
    if index is not None:
        return results[index]
    # the longest path: the one that shows the most of what the analysis actually followed
    return max(results, key=lambda r: (len(r["steps"]), r["source"]["kind"] != "ENTRY_POINT"))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--flows", required=True)
    ap.add_argument("--index", type=int, default=None, help="which finding to draw (default: the longest)")
    args = ap.parse_args()

    report = json.loads(pathlib.Path(args.flows).read_text(encoding="utf-8"))
    results = report.get("results") or []
    if not results:
        print("no findings", file=sys.stderr)
        return 1
    finding = pick(results, args.index)

    lines = ["```mermaid", "flowchart TD"]
    entry = finding.get("entryPoint") or []
    previous = None
    if entry:
        lines.append(f'    EP(["🌐 {label(entry[0])}"]):::entry')
        previous = "EP"

    steps = finding["steps"]
    for i, step in enumerate(steps):
        where = f'{step["file"]}:{step["line"]}'
        if i == 0:
            kind = "source" if finding["source"]["kind"] == "SOURCE" else "entry"
            tags = ", ".join(finding["source"]["tags"])
            extra = f"<br/><small>{label(tags, 40)}</small>" if tags and kind == "source" else ""
            lines.append(f'    N{i}["{label(step["code"])}<br/><small>{where}</small>{extra}"]:::{kind}')
        else:
            lines.append(f'    N{i}["{label(step["code"])}<br/><small>{where}</small>"]:::step')
        if previous:
            lines.append(f"    {previous} --> N{i}")
        previous = f"N{i}"

    sink = finding["sink"]
    tags = ", ".join(sink["tags"])
    lines.append(
        f'    SINK["💥 {label(sink["code"])}<br/><small>{sink["file"]}:{sink["line"]} · {label(tags, 40)}</small>"]:::sink'
    )
    lines.append(f"    {previous} --> SINK")
    lines += [
        "    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff",
        "    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff",
        "    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3",
        "    classDef sink fill:#da3633,stroke:#da3633,color:#fff",
        "```",
    ]
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    sys.exit(main())
