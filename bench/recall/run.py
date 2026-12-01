#!/usr/bin/env python3
"""Measure localisation recall against known, advisory-backed vulnerabilities.

The corpus is NyxFoundation/oss-bugfixes: one row per bug-fix commit. The row says which files the
fix touched, so the commit's *parent* is a code state with a known vulnerability in known files.
This checks out that parent, runs joern-ext over it, and asks whether any finding lands in one of
those files.

What this measures, and what it does not:

  * It measures RECALL at file granularity: of N known vulnerabilities, how many does the tool point
    at the right file for.
  * It does NOT measure precision. A finding outside the fixed files is not proven wrong -- nothing
    in the corpus says whether it is a different real bug or a false positive.

Only commits carrying a CVE or GHSA id are used, so the label is external evidence rather than this
project's own classifier agreeing with itself.

    bench/recall/run.py --repo zulip/zulip        # one repo
    bench/recall/run.py                           # everything in cases.json
"""
from __future__ import annotations

import argparse, json, os, pathlib, shutil, subprocess, sys, time

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent.parent
RUNNER = os.environ.get("RUNNER", str(ROOT / "runner/target/universal/stage/bin/joern-ext"))
WORK = pathlib.Path(os.environ.get("RECALL_WORK", HERE / "work"))

# A fix usually touches its own test alongside the code. A finding in a test file is not the
# vulnerability, so those paths do not count as a hit.
TEST_MARKERS = ("test/", "tests/", "spec/", "_test.", "_spec.", ".test.", ".spec.", "fixtures/")

# Analysing a whole Rails application is not possible at any budget worth spending: discourse is 9275
# Ruby files, and upstream's RubyTypeRecovery had not finished its first iteration after 36 minutes.
# Scoped to the application's own code it completes in 14. Every Ruby file these advisories touch is
# inside that scope, so the targets are still reachable -- but the confound is real and is recorded
# on each result, because a scoped run and a whole-tree run are not the same measurement.
SCOPES = {"discourse/discourse": ["app", "lib"]}


def is_source(path: str) -> bool:
    low = path.lower()
    return not any(m in low for m in TEST_MARKERS)


def run(cmd: list[str], **kw) -> subprocess.CompletedProcess:
    # an explicit cwd: these git calls delete and recreate the work tree, and a subprocess that
    # inherits a deleted cwd fails with "Unable to read current working directory"
    kw.setdefault("cwd", str(ROOT))
    return subprocess.run(cmd, capture_output=True, text=True, **kw)


def mirror(repo: str) -> pathlib.Path:
    """One bare mirror per repo, reused across its commits."""
    path = WORK / "mirrors" / repo.replace("/", "__")
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        print(f"   mirroring {repo} (once)", flush=True)
        r = run(["git", "clone", "--bare", "--filter=blob:none", f"https://github.com/{repo}", str(path)])
        if r.returncode != 0:
            shutil.rmtree(path, ignore_errors=True)
            raise RuntimeError(f"clone failed: {r.stderr[-300:]}")
    return path


def checkout(repo: str, sha: str, into: pathlib.Path) -> None:
    shutil.rmtree(into, ignore_errors=True)
    into.mkdir(parents=True)
    bare = mirror(repo)
    if run(["git", "--git-dir", str(bare), "cat-file", "-e", f"{sha}^{{commit}}"]).returncode != 0:
        run(["git", "--git-dir", str(bare), "fetch", "origin", sha])
    r = run(["git", "--git-dir", str(bare), "--work-tree", str(into), "checkout", "-f", sha, "--"])
    if r.returncode != 0:
        raise RuntimeError(f"checkout {sha[:12]} failed: {r.stderr[-300:]}")


def analyse(src: pathlib.Path, out: pathlib.Path, language: str, timeout: int) -> dict | None:
    shutil.rmtree(out, ignore_errors=True)
    build = run([RUNNER, "run", "--in", str(src), "--out", str(out), "--language", language], timeout=timeout)
    if not (out / "cpg.bin").exists():
        out.mkdir(parents=True, exist_ok=True)
        (out / "build.log").write_text((build.stdout or "") + (build.stderr or ""))
        tail = [l for l in (build.stderr or "").splitlines() if l.strip()][-1:] or ["no output"]
        print(f"   build failed: {tail[0][:160]}")
        shutil.copy(out / "build.log", WORK / "last-build-failure.log")
        return None
    run([RUNNER, "flows", "--cpg", str(out / "cpg.bin"), "--out", str(out)], timeout=timeout)
    flows = out / "flows.json"
    return json.loads(flows.read_text()) if flows.exists() else None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", help="only this repo")
    ap.add_argument("--limit", type=int)
    ap.add_argument("--timeout", type=int, default=1800)
    ap.add_argument("--out", default=str(HERE / "results.json"))
    ap.add_argument("--cases", default=str(HERE / "cases.json"), help="case file; tier B lives in its own")
    args = ap.parse_args()

    cases = json.loads(pathlib.Path(args.cases).read_text())["cases"]
    if args.repo:
        cases = [c for c in cases if c["repo"] == args.repo]
    if args.limit:
        cases = cases[: args.limit]
    if not cases:
        print("no cases match", file=sys.stderr)
        return 2

    WORK.mkdir(parents=True, exist_ok=True)
    results = []
    for i, c in enumerate(cases, 1):
        wanted = [f for f in c["files"] if is_source(f)]
        print(f"[{i}/{len(cases)}] {c['id']}  {c['advisory']}  {c['cwe']}  ({c['language']})", flush=True)
        if not wanted:
            print("   skipped: the fix touched only tests or fixtures")
            results.append({**c, "outcome": "skipped-tests-only"})
            continue
        src, out = WORK / "src", WORK / "out"
        scope = SCOPES.get(c["repo"]) if c["language"] == "RUBYSRC" else None
        started = time.time()
        try:
            checkout(c["repo"], c["parent"], src)
            analysed_root = src
            if scope:
                scoped = WORK / "scoped"
                shutil.rmtree(scoped, ignore_errors=True)
                scoped.mkdir(parents=True)
                for d in scope:
                    if (src / d).exists():
                        shutil.copytree(src / d, scoped / d)
                analysed_root = scoped
                print(f"   scoped to {'/'.join(scope)} (see SCOPES)")
            report = analyse(analysed_root, out, c["language"], args.timeout)
        except subprocess.TimeoutExpired:
            print("   timed out")
            results.append({**c, "outcome": "timeout"})
            continue
        except Exception as e:  # clone/checkout problems are data problems, not results
            print(f"   {e}")
            results.append({**c, "outcome": "error", "error": str(e)[:200]})
            continue
        if report is None:
            results.append({**c, "outcome": "build-failed", "seconds": round(time.time() - started)})
            continue

        sink_files = {r["sink"]["file"] for r in report["results"]}
        hit_files = sink_files | {r["source"]["file"] for r in report["results"]}

        def matched(where: set[str]) -> list[str]:
            # the CPG reports paths relative to the input root, the corpus relative to the repo root
            return sorted({w for w in wanted if any(h == w or h.endswith("/" + w) or w.endswith("/" + h) for h in where)})

        hits, sink_hits = matched(hit_files), matched(sink_files)
        # Without this a "hit" is uninterpretable: pointing at 1 file in 30 is a result, pointing at
        # 1 in 2 is not. `selectivity` is the share of the analysed tree the findings touch at all,
        # i.e. roughly the chance of hitting the right file by accident.
        analysed = json.loads((out / "stats.json").read_text()).get("files") if (out / "stats.json").exists() else None
        selectivity = round(len(hit_files) / analysed, 4) if analysed else None
        # A run that parsed nothing is not a miss. "We looked and found nothing" and "we never
        # looked" are different answers, and scoring the second as the first would flatter the
        # denominator rather than the numerator -- but it would still be a lie about what happened.
        if not analysed:
            outcome = "nothing-analysed"
        elif hits:
            outcome = "hit"
        else:
            outcome = "miss"
        print(f"   {outcome}: {len(report['results'])} findings in {len(hit_files)}/{analysed} files "
              f"(selectivity {selectivity}), wanted {wanted}")
        results.append({
            **c, "outcome": outcome, "matched_files": hits, "matched_at_sink": sink_hits,
            "wanted_files": wanted, "findings": len(report["results"]),
            "files_with_findings": len(hit_files), "files_analysed": analysed, "selectivity": selectivity,
            "note": report.get("note"), "scope": scope, "seconds": round(time.time() - started),
        })
        json.dump(results, open(args.out, "w"), indent=2)

    json.dump(results, open(args.out, "w"), indent=2)
    counts: dict[str, int] = {}
    for r in results:
        counts[r["outcome"]] = counts.get(r["outcome"], 0) + 1
    scored = counts.get("hit", 0) + counts.get("miss", 0)
    unmeasured = sum(v for k, v in counts.items() if k not in ("hit", "miss"))
    if unmeasured:
        print(f"not measurable: {unmeasured} (timeouts, build failures, empty parses) -- excluded from the ratio")
    print("\n" + "=" * 60)
    print("outcomes:", counts)
    if scored:
        hits = counts.get("hit", 0)
        print(f"file-level localisation recall: {hits}/{scored} = {hits / scored:.2f}")
        at_sink = sum(1 for r in results if r.get("matched_at_sink"))
        print(f"  of which the vulnerable file holds a sink: {at_sink}")
        sel = [r["selectivity"] for r in results if r.get("selectivity") is not None]
        if sel:
            print(f"  findings touch {sum(sel) / len(sel):.1%} of the analysed files on average "
                  "(the rate a wrong answer would hit by accident)")
    print(f"written to {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
