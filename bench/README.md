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
