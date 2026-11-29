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
| `callNamedRatio` | non-operator calls whose callee is at least known by full name (library stubs count, `<unresolvedNamespace>`/`<unknownFullName>` do not) |
| `callsNonOperatorUnresolved` | calls that still carry `<unresolvedNamespace>` / `<unresolvedSignature>` |
| `typeRecoveryRatio` | identifiers with a type other than `ANY` |
| `unknownNodes` | constructs the frontend could not lower |
| `entryPoints` | methods tagged `ENTRY_POINT` by the framework models |

Rules:

- Only public code goes into the corpus. Never add client repositories or anything covered by an
  engagement (ISMS / 防衛省 projects).
- Pin a tag or commit for every project so that two runs are comparable. `master` refs in the list
  are placeholders to be replaced with a tag once a baseline is recorded.
- `results/*.json` are not committed; summarise them in this file or a report.

## Baseline (2026-11-29, Joern 4.0.695, joern-ext 0.2.0, no dependency download)

| project | language | files | methods | calls | call resolution | type recovery | entry points | sec |
| ------- | -------- | ----: | ------: | ----: | --------------: | ------------: | -----------: | --: |
| openzeppelin-contracts v5.1.0 | SOLIDITY | 165 | 1624 | 3755 | 0.89 | 0.94 | 286 | 6 |
| solmate v7 | SOLIDITY | 23 | 169 | 496 | 0.91 | 0.91 | 59 | 2 |
| uniswap-v2-core v1.0.1 | SOLIDITY | 12 | 112 | 136 | 0.72 | 0.92 | 15 | 2 |
| damn-vulnerable-defi v4.1.0 | SOLIDITY | 54 | 608 | 681 | 0.69 | 0.86 | 126 | 4 |
| railsgoat main | RUBYSRC | 97 | 390 | 868 | 0.12 | 0.55 | 68 | 8 |
| pygoat v3.0.0 | PYTHONSRC | 114 | 854 | 3098 | 0.09 | 0.63 | 194 | 4 |
| webgoat v2023.8 | JAVASRC | 258 | 1363 | 4584 | 0.35 | 0.98 | 180 | 20 |
| nodegoat v1.4 | JSSRC | 18 | 117 | 298 | 0.01 | 0.47 | 21 | 5 |
| webgoat.net master | CSHARPSRC | 151 | 403 | 2068 | 0.14 | 0.89 | 90 | 10 |
| rustlings v6.5.0 | RUST | 24 | 332 | 2016 | 0.20 | 0.98 | 0 | 9 |

Reading: the upstream frontends recover types well for Java, C# and Rust but resolve few calls
without the project's dependencies (framework and library calls stay stubs). Ruby and Python are
weakest on both axes, which matches the maturity upstream reports (Medium-Low / High) and is the
reason the Joern plan starts with the Ruby frontend. Rust has no web framework model yet, hence 0
entry points.

## Dependencies (2026-11-29, `--with-dependencies`)

| project | mode | effect |
| ------- | ---- | ------ |
| laravel skeleton | PHP `--download-dependencies` (composer, Packagist) | known library methods 113 to 6988 (typed stubs); calls to bodies unchanged (0.01), since the packages are parsed as stubs |
| axum examples | Rust `--expand-proc-macros` (cargo) | +66 derived methods, but unknown nodes 70 to 827 and named-callee ratio 0.99 to 0.85: the expanded code hits constructs rust2cpg does not lower yet. Not worth it today |
| pygoat | Python venv parsed as input (`--with-dependencies=.venv`) | CPG grows to 5389 files / 121k methods, 4 min and 12 GB heap; for the project's own files call resolution 0.09 to 0.10, type recovery 0.63 to 0.59. Marginal |

Conclusion: dependency intake is cheap for PHP and Java (stubs with real signatures, which the
data-flow engine's semantics can use) and expensive with little return for Python today. For Rust the
lever is the frontend's macro support, an upstream topic. `stats.json` carries a `projectOnly` section
with the numbers for the project's own files whenever dependencies are part of the CPG.
