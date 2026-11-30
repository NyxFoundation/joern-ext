# Bench: measuring the frontends

`corpus.json` lists open source projects per language; `run.sh` analyses each one with the runner and
collects the `stats.json` it writes into `results/`. The numbers answer the first question of the
Joern plan: how good are `rust2cpg`, `rubysrc2cpg`, `csharpsrc2cpg` and our own `solidity2cpg` on
real code.

```bash
sbt runner/stage
export JOERN_HOME=/path/to/joern-cli       # only for non-Solidity projects
bench/run.sh                                # everything
bench/run.sh --language SOLIDITY            # one language
bench/run.sh --only uniswap-v2-core         # one project
```

Metrics (see `runner/.../Stats.scala`):

| field | meaning |
| ----- | ------- |
| `callResolutionRatio` | non-operator calls whose callee is a method with a body in the CPG or a known built-in (`<builtin>`, `<yul>`); stubs do not count |
| `callsLinkedByName` | calls linked by the name-based linker (tag `CALL_LINKED_BY_NAME`); they count as resolved |
| `topUnresolved` | the most frequent unresolved callees (`name -> methodFullName`), the place to look for the next precision fix |
| `callNamedRatio` | non-operator calls whose callee is at least known by full name (library stubs count, `<unresolvedNamespace>`/`<unknownFullName>` do not) |
| `callsNonOperatorUnresolved` | calls that still carry `<unresolvedNamespace>` / `<unresolvedSignature>` |
| `typeRecoveryRatio` | identifiers with a type other than `ANY` |
| `unknownNodes` | constructs the frontend could not lower |
| `entryPoints` | methods tagged `ENTRY_POINT` by the framework models |
| `sources`, `sinks` | nodes tagged `SOURCE` / `SINK` by the per-language taint rules |
| `findings` | what `joern-ext flows` reports: paths from a source or an entry-point parameter to a sink argument. The number the whole pipeline exists to produce |

Rules:

- Only public code goes into the corpus. Never add client repositories or anything covered by an
  engagement (ISMS / 防衛省 projects).
- Pin a tag or commit for every project so that two runs are comparable. `master` refs in the list
  are placeholders to be replaced with a tag once a baseline is recorded.
- `results/*.json` are not committed; summarise them in this file or a report.

## Baseline (2026-11-30, Joern 4.0.695, joern-ext 0.9.0, no dependency download)

| project | language | files | methods | calls | call resolution | named | type recovery | linked by name | entry points | sources | sinks | findings | sec |
| ------- | -------- | ----: | ------: | ----: | --------------: | ----: | ------------: | -------------: | -----------: | ------: | ----: | -------: | --: |
| openzeppelin-contracts v5.1.0 | SOLIDITY | 152 | 1634 | 3708 | 0.94 | 0.99 | 0.94 | 8 | 296 | 47 | 26 | 49 | 5 |
| solmate v7 | SOLIDITY | 23 | 195 | 484 | 1.00 | 1.00 | 0.92 | 0 | 85 | 81 | 7 | 4 | 3 |
| uniswap-v2-core v1.0.1 | SOLIDITY | 12 | 132 | 136 | 0.99 | 0.99 | 0.94 | 9 | 35 | 16 | 2 | 4 | 2 |
| damn-vulnerable-defi v4.1.0 | SOLIDITY | 53 | 711 | 675 | 0.74 | 0.75 | 0.88 | 14 | 229 | 169 | 6 | 5 | 3 |
| railsgoat main | RUBYSRC | 97 | 390 | 814 | 0.11 | 0.70 | 0.55 | 0 | 47 | 106 | 105 | 66 | 6 |
| pygoat v3.0.0 | PYTHONSRC | 114 | 854 | 2605 | 0.12 | 0.85 | 0.63 | 3 | 194 | 175 | 106 | 22 | 4 |
| fastapi-template 0.12.0 | PYTHONSRC | 28 | 165 | 497 | 0.04 | 0.98 | 0.77 | 0 | 23 | 0 | 23 | 7 | 2 |
| webgoat v2023.8 | JAVASRC | 257 | 1363 | 4215 | 0.44 | 0.78 | 0.98 | 54 | 180 | 234 | 114 | 81 | 21 |
| nodegoat v1.4 | JSSRC | 19 | 117 | 261 | 0.08 | 0.66 | 0.47 | 18 | 20 | 28 | 46 | 109 | 3 |
| webgoat.net main | CSHARPSRC | 85 | 403 | 1776 | 0.18 | 0.62 | 0.89 | 28 | 90 | 19 | 171 | 29 | 9 |
| rustlings v6.5.0 | RUST | 24 | 332 | 1833 | 0.19 | 0.99 | 0.98 | 0 | 0 | 0 | 86 | 0 | 8 |
| axum-examples axum-v0.8.9 | RUST | 60 | 545 | 7239 | 0.02 | 0.99 | 0.99 | 0 | 100 | 78 | 13 | 9 | 18 |
| actix-examples main | RUST | 16 | 84 | 547 | 0.04 | 0.99 | 1.00 | 0 | 17 | 0 | 9 | 0 | 20 |
| ktor-samples main | KOTLIN | 125 | 1598 | 3132 | 0.11 | 0.21 | 0.48 | 206 | 121 | 159 | 209 | 98 | 13 |
| dvwa 2.5 | PHP | 162 | 343 | 3310 | 0.20 | 0.97 | 0.69 | 4 | 90 | 593 | 466 | 111 | 6 |
| laravel-skeleton v13.11.0 | PHP | 25 | 58 | 447 | 0.01 | 1.00 | 0.98 | 0 | 1 | 0 | 4 | 0 | 3 |

Reading: `named` is the share of calls whose callee is known by full name (library stubs included);
`call resolution` counts callees with a body (by full name or by a CALL edge) or a known built-in.
Operators and the nameless or `<synthetic>` calls a frontend emits for its own lowering (pysrc2cpg's
decorator application and constructor dispatch, rust2cpg's `<tmp>N.into_iter()`/`next()` for `for`
loops) are not counted as calls.
The upstream frontends name most callees for Rust, PHP, Python and Java, but without the project's
dependencies only a small share has a body. Ruby and JavaScript are weakest on both axes, which
matches the maturity upstream reports. Entry points come from the framework models; `rustlings` has
no web framework, hence 0.

`findings` is what `joern-ext flows` reports: paths from a source or an entry-point parameter to a
sink argument. Three projects produce none, and each for a reason worth knowing: `rustlings` and
`actix-examples` have no tagged sources at all, and `laravel-skeleton` is a framework skeleton with
one entry point and no application code. A deliberately vulnerable application produces a lot
(`dvwa` 111, `nodegoat` 109), and a well-audited library still produces some (`openzeppelin-contracts`
49) because a library's external calls are reachable from its own public API by construction. The
number is a measure of what the pipeline surfaces for review, not a count of vulnerabilities.

solidity2cpg (0.1.0 to 0.5.0): `using L for T` lowered to static library calls, calls on contract-
and interface-typed receivers resolved to their declarations (so `IERC20(x).transfer` has a typed
signature), `super.f()` resolved along the whole base chain, `bytes.concat`/`string.concat` and
user-defined value types lowered, state variables inherited from other files treated as `this.x`,
and compiler-style getters generated for public state variables (they are entry points). Call
resolution went from 0.69-0.91 to 0.73-0.98 without dependencies, 0.99 with them.

Name-based call linking (0.5.0) adds the `linked by name` column: Java +54 and C# +28 calls on
receivers of unknown type, JavaScript +18 through property-assigned handlers. Python and Ruby already
get this from Joern's post-processing (`NaiveCallLinker`), which the metric now counts.

## Two quadratic passes, found by a benchmark that would not finish (2026-11-30)

`fastapi-template --with-dependencies` parses the project's virtualenv, and the run sat in
`NameBasedCallLinkerPass` for over twenty minutes without finishing. Two causes, both ours:

- `ModelSupport.functionsAssignedToProperties` called `cpg.method.fullNameExact(...)` inside a loop
  over every assignment in the graph. That is a full scan of every method per assignment. It is now
  one `groupBy(_.fullName)` index built once.
- The linker walked a receiver type's inheritance closure once per call site, and filtered that
  type's methods by name once per call site. Both are now memoised per type.

Neither changes what the pass links, and the overlay tests still pass. What remains on that project
is upstream: `pysrc2cpg`'s `PythonTypeRecovery` takes 233 s per iteration on a 13k-file venv, and it
iterates. The conclusion in the table below stands — a Python virtualenv is not worth parsing today.

## Dependencies (2026-11-29, `--with-dependencies`)

| project | mode | effect |
| ------- | ---- | ------ |
| laravel skeleton | PHP `--download-dependencies` (composer, Packagist) | known library methods 113 to 6988 (typed stubs); calls to bodies unchanged (0.01), since the packages are parsed as stubs |
| axum examples | Rust `--expand-proc-macros` (cargo) | +66 derived methods, but unknown nodes 70 to 827 and named-callee ratio 0.99 to 0.85: the expanded code hits constructs rust2cpg does not lower yet. Not worth it today |
| webgoat | Java `--fetch-dependencies` (Maven, whole checkout so that `pom.xml` is seen) | named-callee ratio 0.78 to 0.83 and type recovery 0.98 to 0.99 in 64 s; library methods get real signatures but no bodies, so `call resolution` does not move |
| pygoat | Python venv parsed as input (`--with-dependencies=.venv`) | CPG grows to 5389 files / 121k methods, 4 min and 12 GB heap; for the project's own files call resolution 0.09 to 0.10, type recovery 0.63 to 0.59. Marginal |

Conclusion: dependency intake is cheap for PHP and Java (stubs with real signatures, which the
data-flow engine's semantics can use) and expensive with little return for Python today. For Rust the
lever is the frontend's macro support, an upstream topic. `stats.json` carries a `projectOnly` section
with the numbers for the project's own files whenever dependencies are part of the CPG.

## Source and sink rule review (2026-11-30)

The rules match on names and code patterns, so the only way to know they are right is to read what
they matched. `joern-ext tags --cpg <cpg.bin> --tag SINK --samples 2` prints every tag value with
sample sites; these are the defects that review found and what was done about them.

| Finding | Where | Fix |
| ------- | ----- | --- |
| `mstore`/`mstore8` tagged as a sink, 69 of 108 Solidity sinks on OpenZeppelin | every assembly block writes memory; it is not a sink by itself | rule removed, `sstore` kept as `solidity:storage:yul-sstore` |
| The same external call tagged twice, as `call:external-call` and `call:yul` | the Yul rule had an unrestricted pattern | the Yul rule is anchored on the `<yul>.` prefix solidity2cpg emits |
| `FileTemplateResolver` tagged as a file sink, 20 of 48 on WebGoat | the pattern matched `File` anywhere in the name | anchored on the declaring class (`(^\|\.)(File\|Files\|Paths\|...)\.`) |
| `res.render(...)` tagged as a file sink, 23 of 46 on NodeGoat | `render` was in the `fs` set | moved to `javascript:xss:html`, where a template render belongs |
| Every ActiveRecord model tagged as a Rails entry point, 21 of 68 on railsgoat | the controller base set contained the bare `Base`, which matches `ActiveRecord::Base` | only `ApplicationController` and `ActionController::Base`/`::API` count |
| One PHP entry point per superglobal *occurrence*, 296 on DVWA | a script reading `$_GET` ten times was ten entry points | one per file and superglobal, so DVWA reports 90 |

After the review the Solidity sinks on OpenZeppelin are 26 and every one is an external call, a Yul
call or a raw storage write. The counts in the table above are the post-review numbers.

Two things the review deliberately did not change: a sink tag is a *candidate*, not a finding, so
`redirect(url_for("dashboard"))` with a constant argument stays tagged and the taint query decides;
and FastAPI and actix report no `SOURCE` tags because their input arrives as typed parameters, which
a query reaches through `entryPoint.parameter` rather than a tag.
