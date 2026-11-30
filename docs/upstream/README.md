# Upstream reports

Defects and proposals found while building joern-ext against Joern 4.0.695, written up so they can be
filed against [joernio/joern](https://github.com/joernio/joern). Each one carries a reproduction that
was run on a stock distribution, not on this project's build.

| Report | Component | Kind |
| --- | --- | --- |
| [semantics-blank-line](semantics-blank-line.md) | `dataflowengineoss` | defect — a blank line after a mapping silently deletes the next semantics entry |
| [joern-parse-frontend-args](joern-parse-frontend-args.md) | `joern-cli` | defect — `--frontend-args` are also handed to the post-processing passes, which then throw |
| [rust-for-loop-lowering](rust-for-loop-lowering.md) | `rust2cpg` | defect — the calls a `for` loop is lowered to are left unresolved |
| [ruby-rails-dsl](ruby-rails-dsl.md) | `rubysrc2cpg` | defect + gaps — generic superclass dropped, no-argument call becomes a field access, DSL block parameters untyped |
| [solidity2cpg-proposal](solidity2cpg-proposal.md) | new frontend | proposal — upstream the Solidity frontend built here |

The first two are worked around inside joern-ext, in `Pipeline.normalizeSemantics` and by invoking
frontend launchers directly instead of `joern-parse`. The workarounds stay until an upstream release
carries the fix, and `SemanticsCountTest` guards the first.

None of these have been filed yet.
