# Upstream reports

Defects and proposals found while building joern-ext against Joern 4.0.695, written up so they can be
filed against [joernio/joern](https://github.com/joernio/joern). Each one carries a reproduction that
was run on a stock distribution, not on this project's build.

| Report | Component | Outcome |
| --- | --- | --- |
| [semantics-blank-line](semantics-blank-line.md) | `dataflowengineoss` | **fixed upstream**, [#6594](https://github.com/joernio/joern/issues/6594) → [PR #6599](https://github.com/joernio/joern/pull/6599). The cause was broader than reported, and widened our own workaround |
| [joern-parse-frontend-args](joern-parse-frontend-args.md) | `joern-cli` | **fixed upstream**, [#6595](https://github.com/joernio/joern/issues/6595) → [PR #6600](https://github.com/joernio/joern/pull/6600), by making the parse lenient rather than splitting the lists |
| [rust-for-loop-lowering](rust-for-loop-lowering.md) | `rust2cpg` | open, [#6596](https://github.com/joernio/joern/issues/6596) |
| [ruby-rails-dsl](ruby-rails-dsl.md) | `rubysrc2cpg` | open, [#6597](https://github.com/joernio/joern/issues/6597) |
| [solidity2cpg-proposal](solidity2cpg-proposal.md) | new frontend | **declined on maintainer capacity**, [#6598](https://github.com/joernio/joern/issues/6598); the out-of-tree arrangement here was endorsed instead |

Both merged fixes are on upstream `main` but **not in a release yet**, and this project pins
`4.0.695`. So both workarounds stay: `Pipeline.normalizeSemantics`, and invoking frontend launchers
directly instead of `joern-parse`. `SemanticsCountTest` guards the first and will fail once the
upstream fix lands in the pinned release, which is the signal to delete it.

Reading the responses was worth more than filing them. The semantics report named one trigger; the
maintainer identified three, and two of them were still live in our own workaround. That is now
fixed and tested.
