#!/usr/bin/env python3
"""Draw one finding from a `flows.json` as a small SVG, for the grid in the top-level README.

    docs/examples/to-svg.py --flows out/flows.json --out docs/assets/flow-go.svg

A thumbnail has to stay legible at about 200px, so the path is shown as its ends and its length --
where it comes in, where it arrives, and how many steps the analysis walked between them. The
diagram with every step is the mermaid one from `to-mermaid.py`; this is the same finding, read from
the same file.

SVG rather than a rendered image because it stays sharp when GitHub scales it down, and because a
diff of it is readable.
"""
from __future__ import annotations

import argparse, html, json, pathlib, sys

W, PAD, BOX, GAP = 300, 10, 34, 16
INK = {"entry": "#1f6feb", "source": "#9e6a03", "step": "#30363d", "sink": "#da3633"}


def clip(text: str, limit: int) -> str:
    text = " ".join(text.split())
    return html.escape(text if len(text) <= limit else text[: limit - 1] + "…")


def box(y: int, kind: str, title: str, subtitle: str) -> str:
    fill = INK[kind]
    text = "#ffffff" if kind != "step" else "#e6edf3"
    return (
        f'<rect x="{PAD}" y="{y}" width="{W - 2 * PAD}" height="{BOX}" rx="6" fill="{fill}"/>'
        f'<text x="{W / 2}" y="{y + 15}" fill="{text}" font-size="12" font-family="ui-monospace,SFMono-Regular,Menlo,monospace" text-anchor="middle">{clip(title, 36)}</text>'
        f'<text x="{W / 2}" y="{y + 27}" fill="{text}" font-size="9.5" font-family="ui-monospace,SFMono-Regular,Menlo,monospace" opacity="0.8" text-anchor="middle">{clip(subtitle, 44)}</text>'
    )


def arrow(y: int, label: str) -> str:
    mid = W / 2
    return (
        f'<line x1="{mid}" y1="{y}" x2="{mid}" y2="{y + GAP - 4}" stroke="#8b949e" stroke-width="1.5"/>'
        f'<polygon points="{mid - 4},{y + GAP - 5} {mid + 4},{y + GAP - 5} {mid},{y + GAP}" fill="#8b949e"/>'
        f'<text x="{mid + 9}" y="{y + GAP - 5}" fill="#8b949e" font-size="9.5" font-family="ui-monospace,SFMono-Regular,Menlo,monospace">{clip(label, 24)}</text>'
    )


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--flows", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    report = json.loads(pathlib.Path(args.flows).read_text(encoding="utf-8"))
    results = report.get("results") or []
    if not results:
        print("no findings", file=sys.stderr)
        return 1
    finding = max(results, key=lambda r: (len(r["steps"]), r["source"]["kind"] != "ENTRY_POINT"))

    source, sink, steps = finding["source"], finding["sink"], finding["steps"]
    entry = (finding.get("entryPoint") or [None])[0]
    parts, y = [], PAD
    if entry:
        parts.append(box(y, "entry", entry, "reachable from outside"))
        y += BOX
        parts.append(arrow(y, ""))
        y += GAP
    kind = "source" if source["kind"] == "SOURCE" else "entry"
    parts.append(box(y, kind, source["code"], f'{source["file"]}:{source["line"]}'))
    y += BOX
    between = max(len(steps) - 2, 0)
    parts.append(arrow(y, f"{between} step{'' if between == 1 else 's'}"))
    y += GAP
    parts.append(box(y, "sink", sink["code"], ", ".join(sink["tags"])))
    y += BOX + PAD

    svg = (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {y}" width="{W}" height="{y}" role="img">'
        + "".join(parts)
        + "</svg>\n"
    )
    pathlib.Path(args.out).write_text(svg, encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
