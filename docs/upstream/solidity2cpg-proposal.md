# Proposal: a Solidity frontend for Joern

- **Component**: new frontend, `solidity2cpg`
- **Status**: implemented and in use here; this is the case for upstreaming it.
- **Filed**: [joernio/joern#6598](https://github.com/joernio/joern/issues/6598)
- **Outcome**: **declined, and the out-of-tree arrangement endorsed instead** (2026-11-30).

## Why

Joern has no Solidity frontend. Smart contracts are a domain where a code property graph pays off
unusually well: contracts are small, fully available as source, and the bug classes that matter
(reentrancy, unchecked low-level calls, access control, delegatecall) are reachability questions over
a call graph and a data-flow graph. A previous `solidity2cpg` existed in the ShiftLeft tree and was
removed; nothing replaced it.

## What is implemented

A frontend in the usual x2cpg shape, built on a standalone AST producer:

- **`solidity-astgen`** — a Bun-compiled standalone binary wrapping `@solidity-parser/parser`, which
  parses tolerantly and so does not need a compiler, a specific `pragma`, or resolvable imports. It
  emits one JSON file per source file with the usual astgen envelope
  (`fullName`, `relativeName`, `loc`, `ast`), and reports unparsable files rather than failing the
  run. Binaries for linux, linux-arm, macos, macos-arm and windows.
- **`solidity2cpg`** — `X2CpgFrontend` + `AstCreatorBase`, lowering contracts to `TYPE_DECL`,
  modifiers to methods, events and custom errors to stubs, state variables to `this.x` member
  accesses, and generating the implicit getter of a public state variable. Builtins are named
  `<builtin>.<name>`, address members `<builtin>.address.<name>`, ABI functions `<builtin>.abi.<name>`
  and inline-assembly instructions `<yul>.<name>`, so a semantics file or a query can match them
  without guessing. Inheritance is resolved across files, including `using ... for` directives, by
  picking the library that actually declares the member.

## Measured result

Joern 4.0.695, no dependency ingestion, `callResolutionRatio` = resolved non-operator calls over all
non-operator calls:

| Project | files | calls | call resolution | type recovery | unknown nodes |
| --- | --- | --- | --- | --- | --- |
| solmate | 23 | 484 | 1.00 | 0.92 | 0 |
| uniswap-v2-core | 12 | 136 | 0.99 | 0.94 | 0 |
| openzeppelin-contracts | 152 | 3708 | 0.94 | 0.94 | 0 |
| damn-vulnerable-defi | 53 | 675 | 0.74 | 0.88 | 0 |

`damn-vulnerable-defi` is the floor rather than the typical case: it imports from `forge-std` and
from npm packages that are not present without dependency ingestion. With its submodules checked out
the same project reaches 0.98 over 1298 files. **No Solidity project in the corpus produces a single
`UNKNOWN` node**, which was the acceptance bar set for the lowering.

## What upstreaming would involve

- The astgen binary is an extra artifact to release per platform, the same arrangement
  `jssrc2cpg`/`csharpsrc2cpg` already have.
- The lowering has no dependency on anything outside `x2cpg` and `codepropertygraph`.
- A semantics file for the Solidity builtins ships with it.

Happy to open it as a PR against `joern` in whatever shape the maintainers prefer — as a frontend
module, or first as an out-of-tree frontend referenced from the docs.


## Outcome

Declined, on maintainer capacity rather than on the frontend's merits. The maintainer called the
zero-`UNKNOWN`-nodes result "impressive work", and the reason given was specific: every in-tree
frontend needs ongoing upkeep — per-platform astgen releases, CI, keeping up with `x2cpg` and
`codepropertygraph` changes, and triage — and they cannot commit to that for a new language right
now. They offered to revisit if capacity changes.

The proposal's second option was taken instead: **keep solidity2cpg as an out-of-tree frontend in
joern-ext**, which the maintainer explicitly said "fits better".

That settles a question this repository had left open rather than closing off a path. The no-fork,
out-of-tree strategy is now the arrangement upstream prefers, not a holding position until Solidity
is accepted.
