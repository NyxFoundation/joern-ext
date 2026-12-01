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

## Baseline (2026-12-01, Joern 4.0.695, joern-ext 0.10.0+, no dependency download)

Every frontend here now runs **in-process**, with no Joern distribution. That was worth checking rather
than assuming: re-running the whole corpus against the in-process frontends produced **identical methods
and call counts on all nineteen projects**. The graph is the same one the distribution built; only the
findings column moved, and that was the precision work recorded below, not the frontend change.

| project | language | files | methods | calls | call resolution | named | type recovery | linked by name | entry points | sources | sinks | findings | sec |
| ------- | -------- | ----: | ------: | ----: | --------------: | ----: | ------------: | -------------: | -----------: | ------: | ----: | -------: | --: |
| openzeppelin-contracts v5.1.0 | SOLIDITY | 152 | 1634 | 3708 | 0.94 | 0.99 | 0.94 | 8 | 296 | 47 | 26 | 49 | 6 |
| solmate v7 | SOLIDITY | 23 | 195 | 484 | 1.00 | 1.00 | 0.92 | 0 | 85 | 81 | 7 | 4 | 4 |
| uniswap-v2-core v1.0.1 | SOLIDITY | 12 | 132 | 136 | 0.99 | 0.99 | 0.94 | 9 | 35 | 16 | 2 | 4 | 2 |
| damn-vulnerable-defi v4.1.0 | SOLIDITY | 53 | 711 | 675 | 0.74 | 0.75 | 0.88 | 14 | 229 | 169 | 6 | 5 | 3 |
| mongoose 7.24 | NEWC | 875 | 12987 | 42913 | 0.38 | 1.00 | 0.72 | 0 | 110 | 43 | 616 | 105 | 19 |
| igoat-swift v1.0 | SWIFTSRC | 52 | 312 | 608 | 0.19 | 0.86 | 0.74 | 1 | 2 | 11 | 13 | 4 | 4 |
| vapor-api-template master | SWIFTSRC | 8 | 21 | 38 | 0.03 | 0.76 | 0.89 | 0 | 5 | 3 | 0 | 0 | 2 |
| railsgoat main | RUBYSRC | 97 | 390 | 814 | 0.11 | 0.70 | 0.55 | 0 | 47 | 106 | 99 | 23 | 10 |
| pygoat v3.0.0 | PYTHONSRC | 114 | 854 | 2605 | 0.12 | 0.85 | 0.63 | 3 | 194 | 175 | 106 | 22 | 5 |
| fastapi-template 0.12.0 | PYTHONSRC | 28 | 165 | 497 | 0.04 | 0.98 | 0.77 | 0 | 23 | 0 | 23 | 7 | 3 |
| webgoat v2023.8 | JAVASRC | 257 | 1363 | 4215 | 0.44 | 0.78 | 0.98 | 54 | 180 | 234 | 114 | 49 | 20 |
| nodegoat v1.4 | JSSRC | 19 | 117 | 261 | 0.08 | 0.66 | 0.47 | 18 | 20 | 28 | 46 | 89 | 4 |
| webgoat.net main | CSHARPSRC | 85 | 403 | 1776 | 0.18 | 0.62 | 0.89 | 28 | 90 | 19 | 171 | 26 | 13 |
| rustlings v6.5.0 | RUST | 24 | 332 | 1833 | 0.19 | 0.99 | 0.98 | 0 | 0 | 0 | 86 | 0 | 7 |
| axum-examples axum-v0.8.9 | RUST | 60 | 545 | 7239 | 0.02 | 0.99 | 0.99 | 0 | 100 | 78 | 13 | 9 | 20 |
| actix-examples main | RUST | 16 | 84 | 547 | 0.04 | 0.99 | 1.00 | 0 | 17 | 0 | 9 | 0 | 21 |
| ktor-samples main | KOTLIN | 125 | 1598 | 3132 | 0.11 | 0.21 | 0.48 | 206 | 121 | 159 | 209 | 98 | 18 |
| dvwa 2.5 | PHP | 162 | 343 | 3310 | 0.20 | 0.97 | 0.69 | 4 | 90 | 593 | 466 | 100 | 4 |
| laravel-skeleton v13.11.0 | PHP | 25 | 58 | 447 | 0.01 | 1.00 | 0.98 | 0 | 1 | 0 | 4 | 0 | 4 |

Reading: `named` is the share of calls whose callee is known by full name (library stubs included);
`call resolution` counts callees with a body (by full name or by a CALL edge) or a known built-in.
Operators and the nameless or `<synthetic>` calls a frontend emits for its own lowering (pysrc2cpg's
decorator application and constructor dispatch, rust2cpg's `<tmp>N.into_iter()`/`next()` for `for`
loops) are not counted as calls.
The upstream frontends name most callees for Rust, PHP, Python and Java, but without the project's
dependencies only a small share has a body. Ruby and JavaScript are weakest on both axes, which
matches the maturity upstream reports. Entry points come from the framework models; `rustlings` has
no web framework, hence 0.

**`unknownNodes` is the column missing from that table, and for C it is the one that matters.**
mongoose has **10093** of them, 9426 being `CASTProblemDeclaration`: Eclipse CDT, which c2cpg uses as
its parser, could not parse those declarations. mongoose is an embedded library built out of macros
and platform conditionals, and CDT sees it without the preprocessor defines and include paths a real
build would supply. So the 1.00 named-callee ratio is true of the code that was lowered, and a
meaningful part of the file set was not. Read the C numbers with that in mind; the other projects
with a nonzero count are far smaller (webgoat.net 150, rustlings 78, axum 70, pygoat 60, igoat 56).

Two languages are new to this corpus, because until now neither could be analysed without a Joern
distribution and neither had any rules:

- **C/C++** (`mongoose`, a real embedded web server) is the largest project here by a wide margin at
  875 files and 12987 methods, and the only one with a named-callee ratio of 1.00 — C has no dynamic
  dispatch to lose. 616 sinks is the memory-safety set doing its job on a codebase that copies
  buffers for a living, and the 110 entry points are `main` plus the fuzz harnesses it ships.
- **Swift** appears twice on purpose, because two unrelated kinds of program are written in it.
  `vapor-api-template` is a server: 5 routes recognised, no dangerous call anywhere, which is what a
  clean CRUD template should look like. `igoat-swift` is OWASP's deliberately vulnerable iOS app,
  where the entry points are the app lifecycle rather than routes.

`vapor-api-template` also paid for itself immediately: it reported **zero** entry points at first,
because the Vapor model only knew `app.get(...)` and that template uses the older `router.get(...)`
spelling, along with the `use:` form where the handler is a method reference rather than a closure.
Both are handled now, and a test covers them.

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

Neither changes what the pass links, and the overlay tests still pass. The fix was enough for every
other project in the corpus to complete with its dependencies, which is how the table below exists at
all. It was **not** enough for the Python one: what remains there is upstream, `pysrc2cpg`'s
`PythonTypeRecovery` at 233 s per iteration on a 13k-file venv, iterating. That run still does not
finish inside 45 minutes.

## Dependencies — `--with-dependencies` (2026-11-30)

Every project in the corpus, run twice. `findings` is what `joern-ext flows`
reports, so this measures the thing the pipeline is for rather than only the
graph it builds.

| project | language | files | named | call resolution | findings | sec |
| ------- | -------- | ----: | ----: | --------------: | -------: | --: |
| damn-vulnerable-defi | SOLIDITY | 53 → 1298 | 0.75 → **0.99** | 0.74 → **0.98** | 5 → **464** | 48 |
| ktor-samples | KOTLIN | 125 | 0.21 → **0.97** | 0.11 → 0.13 | 98 → **248** | 232 |
| axum-examples | RUST | 60 → 143 | 0.99 → 1.00 | 0.02 → **0.24** | 9 → 8 | 69 |
| actix-examples | RUST | 16 → 154 | 0.99 → 1.00 | 0.04 → 0.04 | 0 → **11** | 80 |
| webgoat | JAVASRC | 257 → 278 | 0.78 → 0.83 | 0.44 → 0.37 | 81 → 99 | 25 |
| openzeppelin-contracts | SOLIDITY | 152 → 194 | 0.99 → 0.99 | 0.94 → 0.98 | 49 → 52 | 9 |
| railsgoat | RUBYSRC | 97 → 98 | 0.70 → 0.71 | 0.11 → 0.12 | 66 → 72 | 9 |
| nodegoat | JSSRC | 19 → 25 | 0.66 → 0.71 | 0.08 → 0.07 | 109 → 109 | 5 |
| dvwa | PHP | 162 → 156 | 0.97 → 0.97 | 0.20 → 0.20 | 111 → 111 | 8 |
| laravel-skeleton | PHP | 25 | 1.00 → 1.00 | 0.01 → 0.01 | 0 → 0 | 9 |
| solmate, uniswap-v2-core | SOLIDITY | unchanged | unchanged | unchanged | unchanged | 2 |
| rustlings, webgoat.net | RUST, CSHARPSRC | unchanged | unchanged | unchanged | unchanged | 15, 10 |
| fastapi-template | PYTHONSRC | **did not finish** | | | | >2700 |

Where it pays, and why:

- **Solidity is the clearest case and costs nothing to fetch.** Foundry's `lib/`
  and Hardhat's `node_modules/` are already sources; the only thing needed is
  not excluding them. `damn-vulnerable-defi` goes from 5 findings to 464 because
  without `forge-std` and its npm imports most of the project does not resolve
  at all.
- **Kotlin is the biggest single jump in graph quality**: named-callee ratio
  0.21 → 0.97 once Gradle resolves the artifacts, and findings 98 → 248. Of
  every language here this is the one where analysing without dependencies is
  closest to useless.
- **Rust gains resolution but not findings.** `axum-examples` call resolution
  0.02 → 0.24 and `actix-examples` goes 0 → 11 findings, because the extractor
  types that mark a handler's parameters only resolve with the crates present.
  Call resolution stays low either way, which is the `for`-loop lowering defect
  filed upstream, not a dependency question.
- **Java and Ruby move a little**; PHP, C# and the self-contained Solidity
  projects do not move at all. For PHP the packages arrive as typed stubs with
  no bodies, which is why `named` stays flat and `call resolution` cannot move.
- **Python does not finish.** `fastapi-template` with its virtualenv is 13k
  files; upstream `PythonTypeRecovery` alone takes 233 s per iteration and
  iterates, and the whole run was still going at a 45-minute cutoff. The
  no-dependency result for that project is in the baseline table and is the one
  to use. This is the one language where dependency intake is not usable today.

Note on reading `call resolution` here: it can *fall* while the graph improves
(`webgoat` 0.44 → 0.37, `nodegoat` 0.08 → 0.07) because the denominator grows
with the dependency code, which is mostly stubs. `named` and `findings` are the
honest columns when dependencies are in the CPG; `stats.json` also carries a
`projectOnly` section with the numbers for the project's own files.

## Cutting 18% of findings without losing one (2026-11-30)

A finding costs a reviewer attention, so the count only means something if each one is worth opening.
Reading them showed two classes that were not.

**Flows that start from a parameter which cannot carry attacker input.** Every parameter of an
externally reachable method was treated as a possible flow start. That is right for a handler's
request arguments and wrong for the object itself, or for the response and continuation a web
framework passes alongside it. The top four parameter names starting flows across the corpus were
`this` (55), `res` (38), `self` (37) and `next` (9) — **139 of 594 findings**, and a flow from `res`
into `res.render(...)` says nothing at all.

`SourcesAndSinks.isPlumbingParameter` now skips them, with one guard that keeps it safe: a parameter
that already carries its own `SOURCE` tag is never skipped, so a Spring `@RequestParam String
response` still counts.

**A name that means two unrelated things.** The Ruby file-sink rule matched `require`, which caught
`params.require(:field)` — Rails Strong Parameters, not a file read. That was every false positive
the rule produced on railsgoat. `CallRule` gained an `excludePattern`, because a positive pattern
cannot express "every `require` except that one".

| | findings |
| --- | --: |
| before | 594 |
| after | **485** |
| railsgoat alone | 66 → 23 |
| webgoat | 81 → 49 |
| nodegoat | 109 → 89 |
| dvwa | 111 → 100 |

**Nothing known was lost.** Checked against the deliberate vulnerabilities these corpora exist to
carry: WebGoat still reports `@RequestParam String password_login` reaching `statement.executeQuery()`
(20 findings from `@RequestParam` in total), NodeGoat still reports its 9 `eval` flows, DVWA still
reports its 8 `mysqli_query` flows, and the Solidity projects are unchanged. The only Ruby file sink
left on railsgoat is `send_file`, which is the real one.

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
