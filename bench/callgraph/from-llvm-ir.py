#!/usr/bin/env python3
"""Turn LLVM IR into the TSV that compare.py reads.

    clang -O0 -g0 -S -emit-llvm -o out.ll file.c
    bench/callgraph/from-llvm-ir.py out/*.ll > cg-c.tsv

Pass `--demangle=rust` for IR emitted by rustc, whose symbols carry the fully qualified path.

`-O0` is what makes this a fair deterministic side: nothing is inlined, so every call the source
wrote is still a call, and the only transformation left is the one that matters here -- the
preprocessor has run.

Indirect calls (`call ... %reg(...)`) are dropped: the IR knows no more about them than the source
does, so counting them would measure neither side.

Intrinsics that stand in for a library function the source did call are mapped back to it -- clang
turns `memcpy(a, b, n)` into `llvm.memcpy.p0.p0.i64`, and dropping that would make the source look
like it had invented the call. The rest of `llvm.*` is compiler bookkeeping and is dropped.
"""
from __future__ import annotations

import re, sys

# Rust's legacy symbol mangling is deliberately Itanium-shaped: `_ZN` then length-prefixed segments,
# then a `17h<hash>` disambiguator, with punctuation escaped as `$..$`. Decoding it here rather than
# shelling out to a demangler keeps the deterministic side a pure function of the IR.
ESCAPES = {
    "$LT$": "<", "$GT$": ">", "$RF$": "&", "$BP$": "*", "$C$": ",", "$LP$": "(", "$RP$": ")",
    "$u20$": " ", "$u27$": "'", "$u5b$": "[", "$u5d$": "]", "$u7b$": "{", "$u7d$": "}",
    "$u3b$": ";", "$SP$": "@", "$u7e$": "~",
}
SEGMENT = re.compile(r"(\d+)")


def demangle_rust(symbol: str) -> str:
    if not symbol.startswith("_ZN"):
        return symbol
    rest, parts = symbol[3:], []
    while rest and rest[0].isdigit():
        m = SEGMENT.match(rest)
        n = int(m.group(1))
        parts.append(rest[m.end() : m.end() + n])
        rest = rest[m.end() + n :]
    # the trailing `h<hash>` segment names the instantiation, not the function
    if parts and parts[-1].startswith("h") and len(parts[-1]) == 17:
        parts.pop()
    decoded = []
    for part in parts:
        for escaped, plain in ESCAPES.items():
            part = part.replace(escaped, plain)
        # the mangler prefixes `_` to a segment that would otherwise start with punctuation
        if len(part) > 1 and part[0] == "_" and not (part[1].isalnum() or part[1] == "_"):
            part = part[1:]
        decoded.append(part)
    return "::".join(decoded).replace("..", "::").replace("$u7c$", "|")

DEFINE = re.compile(r"^define\b.*?@\"?([^\s(\"]+)\"?\(")
# intrinsics clang substitutes for a call the source wrote
INTRINSIC_FOR = ("memcpy", "memset", "memmove", "va_start", "va_end", "va_copy")
# `call`/`invoke`, optionally tail/musttail/notail, then eventually `@name(`
CALL = re.compile(r"\b(?:call|invoke)\b[^@%]*@\"?([^\s(\",]+)\"?\(")


def main() -> int:
    args = sys.argv[1:]
    rust = "--demangle=rust" in args
    paths = [a for a in args if not a.startswith("--")]
    edges: set[tuple[str, str]] = set()
    for path in paths:
        caller = None
        with open(path, encoding="utf-8", errors="replace") as fh:
            for line in fh:
                if line.startswith("define"):
                    m = DEFINE.match(line)
                    caller = m.group(1) if m else None
                elif line.startswith("}"):
                    caller = None
                elif caller:
                    m = CALL.search(line)
                    if not m:
                        continue
                    callee = m.group(1)
                    if callee.startswith("llvm."):
                        bare = callee.split(".")[1]
                        if bare not in INTRINSIC_FOR:
                            continue
                        callee = bare
                    edges.add((caller, callee))
    if rust:
        edges = {(demangle_rust(a), demangle_rust(b)) for a, b in edges}
    for caller, callee in sorted(edges):
        print(f"{caller}\t{callee}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
