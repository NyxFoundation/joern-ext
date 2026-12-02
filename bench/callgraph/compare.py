#!/usr/bin/env python3
"""Compare a heuristic call graph against a deterministic one.

Every other benchmark here scores findings. This one scores the GRAPH, which is what findings are
computed from: a call resolved to the wrong definition produces a confident wrong answer, and a call
not resolved at all produces silence. Neither shows up in a findings count.

The deterministic side is a CPG built from compiled bytecode, where the compiler has already
resolved every call. The heuristic side is the same code analysed from source, where resolution is
inference. Agreement between them is the measurement.

    bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-bc.tsv

Resolution is not all-or-nothing, so the score is not either. Each heuristic edge lands in one of:

  exact      the full name matches the compiler's, overload included
  method     the class and method match but the signature does not (usually
             `<unresolvedSignature>`) -- the call is pinned to a definition, just not to one
             overload of it, which is enough for reachability and not enough for dispatch
  conflict   the compiler called a method of this name from this caller and resolved it to a
             DIFFERENT definition. This is the damaging bucket: downstream analysis cannot tell it
             from `exact`, so a wrong answer is delivered with full confidence
  extra      an edge the compiler's graph has no counterpart for at all
  untyped    no receiver type, so there is nothing to agree or disagree with

Separating `conflict` from `extra` matters because the compiler is not a clean oracle. It emits the
program AFTER constant folding and dead-code elimination, so a branch guarded by a `static final
boolean` is simply absent from its graph. On the OWASP Benchmark that is 286 calls inside
`if (DatabaseHelper.hideSQLErrors)`, where the source graph is the more complete of the two. Scoring
those as errors would penalise the heuristic for being right.

Two further differences are shape, not substance, and are normalised away by name:

  * an implicit `super()`: javac writes one into every constructor; the source never had it
  * declaration site vs receiver type: the compiler attributes `x.getClass()` to `java.lang.Object`
    where it is declared, the source to the static type of `x`. The inheritance sidecar written by
    extract.sc is what makes this checkable rather than assumed

Each rule is named here rather than folded quietly into the totals, because a difference excused
without being named is how a benchmark starts flattering the tool it measures.
"""
from __future__ import annotations

import argparse, pathlib, re, sys
from collections import Counter, defaultdict

# Constructs that exist only after compilation, dropped from both graphs so neither side is credited
# or penalised for them.
DESUGARED = (
    # `a + b` on strings becomes StringBuilder.append(..).toString(), or an invokedynamic
    re.compile(r"^java\.lang\.StringBuilder\."),
    re.compile(r"^java\.lang\.StringConcatFactory\."),
    re.compile(r"^java\.lang\.invoke\."),
    re.compile(r"bootstrap\$"),
    # try-with-resources expands to close() and addSuppressed()
    re.compile(r"\.addSuppressed:"),
)

def strip_sig(full_name: str) -> str:
    """`pkg.Class.method:void(java.lang.String)` -> `pkg.Class.method`."""
    return full_name.split(":", 1)[0]


def split_method(full_name: str) -> tuple[str, str]:
    """`pkg.Class.method:sig` -> (`pkg.Class`, `method`)."""
    qualified = strip_sig(full_name)
    owner, _, name = qualified.rpartition(".")
    return owner, name


# A callee the frontend could not attach to any type. Frontends say so in their own dialects --
# `<unresolvedNamespace>.println`, `ANY.<init>`, `<operator>.alloc.<init>.setPath`,
# `time.Now.<ReturnType>.<unknown>.Add` -- but the shape is the same one every time: a marker in
# angle brackets, or the receiver EXPRESSION spliced into the owner where a type should be. The
# distinction worth keeping is between that and a real resolution, so the test is on the OWNER: a
# type name does not contain `<...>`.
MARKER = re.compile(r"<[A-Za-z]")


def is_untyped(callee: str) -> bool:
    owner, name = split_method(callee)
    return not name or owner in ("", "ANY") or bool(MARKER.search(owner))


def call_key(full_name: str) -> str:
    """What identifies the call site well enough to say two graphs resolved the SAME call differently.

    The method name does that for ordinary calls. It does not for constructors: `<init>` is the name
    of every one of them, so `new XMLMessage(s)` would read as a disagreement with any other `new`
    in the same method. The constructed type's simple name is the discriminator there -- and two
    constructors of genuinely different types still differ by it, which is the case worth catching.
    """
    owner, name = split_method(full_name)
    return f"{owner.rpartition('.')[2]}.<init>" if name == "<init>" else name


def load_types(path: pathlib.Path) -> dict[str, set[str]]:
    """Transitive supertypes per type, from the `<edges>.types` sidecar."""
    direct: dict[str, set[str]] = defaultdict(set)
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            if "\t" in line:
                child, parent = line.split("\t", 1)
                direct[child].add(parent)

    closure: dict[str, set[str]] = {}

    def ancestors(t: str, seen: frozenset[str] = frozenset()) -> set[str]:
        if t in closure:
            return closure[t]
        if t in seen:
            return set()
        out: set[str] = set()
        for p in direct.get(t, ()):
            out.add(p)
            out |= ancestors(p, seen | {t})
        closure[t] = out
        return out

    for t in list(direct):
        ancestors(t)
    return closure


def load(path: str) -> list[tuple[str, str]]:
    out = []
    for line in pathlib.Path(path).read_text(encoding="utf-8").splitlines():
        if "\t" in line:
            caller, callee = line.split("\t", 1)
            if not any(p.search(callee) for p in DESUGARED):
                out.append((caller, callee))
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--heuristic", required=True)
    ap.add_argument("--deterministic", required=True)
    ap.add_argument("--show", type=int, default=10, help="how many differences to print per bucket")
    ap.add_argument(
        "--only-caller",
        metavar="REGEX",
        help="keep only edges whose caller matches. The deterministic side often covers the whole "
        "dependency tree while the heuristic side has only the project; without this the project's "
        "graph is scored against everything the compiler compiled",
    )
    ap.add_argument(
        "--ignore",
        action="append",
        default=[],
        metavar="REGEX",
        help="drop edges whose caller or callee matches, on both sides. For constructs the two sides "
        "name so differently that no mapping exists -- Go closures are `<lambda>2` to one and `$1` to "
        "the other -- and for ones only the compiler has, such as package `init`. Repeatable; each "
        "pattern narrows what the result covers, so state them in the run, not here",
    )
    ap.add_argument(
        "--universal-supertype",
        action="append",
        default=[],
        metavar="TYPE",
        help="a type every reference type inherits from (`java.lang.Object`). Frontends record the "
        "hierarchy only as far as the sources they were given, so the root has to be stated: without "
        "it, `x.getClass()` attributed to the receiver's class reads as a conflict with the compiler "
        "attributing it to Object. Repeatable; empty by default",
    )
    args = ap.parse_args()

    heur, det = load(args.heuristic), load(args.deterministic)
    if args.only_caller:
        keep = re.compile(args.only_caller)
        heur = [e for e in heur if keep.search(e[0])]
        det = [e for e in det if keep.search(e[0])]
    for pattern in map(re.compile, args.ignore):
        heur = [e for e in heur if not (pattern.search(e[0]) or pattern.search(e[1]))]
        det = [e for e in det if not (pattern.search(e[0]) or pattern.search(e[1]))]
    supertypes = load_types(pathlib.Path(args.deterministic + ".types"))
    for t, parents in load_types(pathlib.Path(args.heuristic + ".types")).items():
        supertypes.setdefault(t, set()).update(parents)

    roots = set(args.universal_supertype)

    def related(a: str, b: str) -> bool:
        """One type declares what the other inherits: the same method, named at a different level."""
        if a == b or b in supertypes.get(a, ()) or a in supertypes.get(b, ()):
            return True
        return bool(roots & {a, b})

    def implicit_super(edge: tuple[str, str]) -> bool:
        caller, callee = edge
        owner, name = split_method(callee)
        if name != "<init>" or not callee.endswith(":void()"):
            return False
        caller_owner, caller_name = split_method(caller)
        return caller_name == "<init>" and (owner in supertypes.get(caller_owner, ()) or owner in roots)

    heur = [e for e in heur if not implicit_super(e)]
    det = [e for e in det if not implicit_super(e)]

    exact_det = set(det)
    # Callers are keyed by stripped name too: the caller's own signature can be unresolved on the
    # source side, and penalising a callee for that would measure the same failure twice.
    method_det = {(strip_sig(a), strip_sig(b)) for a, b in det}
    # What the compiler called, by caller and short method name, for telling conflict from extra.
    det_by_name: dict[tuple[str, str], set[str]] = defaultdict(set)
    for a, b in det:
        det_by_name[(strip_sig(a), call_key(b))].add(b)

    exact, method, conflict, extra, untyped = [], [], [], [], []
    # Keys of the compiler's graph this run accounted for. An edge matched through the hierarchy is
    # credited against the compiler's own key, not ours, or it would be reported as missed as well.
    covered: set[tuple[str, str]] = set()
    for edge in heur:
        caller, callee = edge
        owner, _ = split_method(callee)
        if is_untyped(callee):
            untyped.append(edge)
        elif edge in exact_det:
            exact.append(edge)
            covered.add((strip_sig(caller), strip_sig(callee)))
        elif (strip_sig(caller), strip_sig(callee)) in method_det:
            method.append(edge)
            covered.add((strip_sig(caller), strip_sig(callee)))
        else:
            rivals = det_by_name.get((strip_sig(caller), call_key(callee)), set())
            # the compiler named the method at a different level of the same hierarchy
            kin = [r for r in rivals if related(owner, split_method(r)[0])]
            if kin:
                method.append(edge)
                covered.update((strip_sig(caller), strip_sig(r)) for r in kin)
            elif rivals:
                conflict.append(edge)
            else:
                extra.append(edge)

    total = len(heur)
    missed = method_det - covered

    print(f"heuristic edges     {total:7}")
    print(f"deterministic edges {len(det):7}  ({len(method_det)} distinct class.method pairs)")
    print()
    for label, bucket in (
        ("exact", exact),
        ("method", method),
        ("conflict", conflict),
        ("extra", extra),
        ("untyped", untyped),
    ):
        print(f"  {label:9} {len(bucket):7}  {len(bucket)/total:6.1%}")
    print()
    typed = total - len(untyped)
    print(f"agreement (exact+method / typed)  {(len(exact)+len(method))/typed:.3f}")
    print(f"conflict rate (conflict / typed)  {len(conflict)/typed:.3f}")
    print(f"coverage of the compiler's graph  {len(covered)/len(method_det):.3f}  ({len(missed)} missed)")
    print()

    for label, callees in (
        ("conflict: the compiler resolved this call elsewhere", [c for _, c in conflict]),
        ("extra: no counterpart in the compiler's graph", [c for _, c in extra]),
        ("untyped: no receiver type", [c for _, c in untyped]),
        ("missed: the compiler saw it, we did not", [c for _, c in missed]),
    ):
        if not callees or not args.show:
            continue
        print(f"-- {label} --")
        for callee, n in Counter(callees).most_common(args.show):
            print(f"  {n:6}  {callee}")
        print()
    return 0


if __name__ == "__main__":
    sys.exit(main())
