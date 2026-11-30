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

## How upstream actually works

Read off the issue and pull-request history on 2026-11-30, not from a policy document, because most of
this is not written down anywhere. Each claim below was checked against the source named.

**They ship daily, automatically.** `.github/workflows/release.yml` runs on a `0 7 * * *` cron and
tags a new version if `HEAD` has none. 60 releases in the 65 days to 2026-11-28, weekends included.
`contributing-docs/08_pull_requests.md` states it plainly: *"A release is created automatically once
per day, so a merged PR is released soon after."* So a workaround for an upstream defect has a
lifetime measured in days. That is why the guards in `SemanticsCountTest` cancel rather than fail —
see the note there.

**A good bug report gets fixed faster than a good pull request gets merged.** Both defects reported
here were confirmed and fixed by a maintainer within hours, neither needing a PR from us. By
contrast, a large engine PR from an outside contributor ([#6436]) was declined with
*"The purpose and overall goal are unclear… For a change of this scope we need a proper write-up"*,
and the maintainer redirected it: *"You may open an issue and let us discuss first."* The reliable
route into this project is a minimal reproduction in an issue, not a patch.

**A new language frontend is declined on principle right now, and it is not about the frontend.**
Our Solidity proposal was not a one-off judgement. [PR #6581], an Erlang/OTP frontend of 2173 lines
across 38 files from an unrelated contributor, was closed the same day with near-identical wording:
*"We're short on maintainers. Every new frontend needs ongoing upkeep: per-platform astgen releases,
CI, keeping up with x2cpg / codepropertygraph changes, and triage."* The difference in our reply is
worth noting: they told that contributor to *"keep it as an out-of-tree frontend in your own fork"*,
and told us to keep it **in joern-ext** by name. A working out-of-tree arrangement got the better
version of the same answer.

**"Medium maturity" is not an acceptance bar.** The maturity table on the docs homepage is a
descriptive status list. No criteria for a level, and no minimum required to merge a frontend, are
defined anywhere in the Joern sources. Earlier wording here implied otherwise; it was wrong and has
been corrected.

**Which subsystem a bug touches decides who fixes it, and that is the whole game.** Core, `joern-cli`,
`x2cpg` and the dataflow engine are fixed by a maintainer, usually the same day, and they say not to
send a patch: both our reports got *"There's no need for a separate PR."* A frontend bug is handed
back. On a `gosrc2cpg` report the answer was *"without any active developer working on the gosrc2cpg
frontend we more or less rely on community contributions. Please feel free to submit a PR."*

Our own five reports are the controlled experiment, filed within minutes of each other by one person
at one level of detail:

| report | subsystem | outcome |
| --- | --- | --- |
| #6594 | `dataflowengineoss` | root-caused beyond what we reported and fixed by a maintainer, ~8 h |
| #6595 | `joern-cli` | fixed by a maintainer, ~8 h |
| #6598 | new frontend | declined on capacity, under a day |
| #6596 | `rust2cpg` | no reply |
| #6597 | `rubysrc2cpg` | no reply |

Someone else's batch of eight reports shows the same split from the outside: filed on one day in the
same format, the single `javasrc2cpg` one was closed by a fix PR within days, while five
`kotlin2cpg`, one `pysrc2cpg` and a second `javasrc2cpg` report still have **zero comments** seven
weeks on. Report quality was not the variable.

So the realistic expectation for our two open frontend issues is that nobody upstream will pick them
up. If either matters enough, the route is a pull request from us, built to the checklist below.
Neither currently blocks anything here: the Rust lowering costs call-resolution on loops, and the
Ruby gaps are why Rails DSL calls stay unresolved, both already measured in `bench/README.md`.

**If we ever do send a PR**, `contributing-docs/08_pull_requests.md` is the binding checklist, not the
website's older contribution guide: a `[module] Imperative title`, a description that is not empty,
**a unit test that fails without the fix**, `sbt "scalafmt ; Test/scalafmt"`, a clean scalafix diff,
and a `changelog/` note for a breaking change. PRs are squashed on merge. There is no CLA and no DCO.

**Nothing documents how an out-of-tree frontend registers with `joern-parse` or `importCode`.** That
path needs in-tree edits to `console/.../cpgcreation/`. It is the reason this project's runner invokes
frontend launchers directly and applies post-processing itself, rather than shelling out to
`joern-parse` — a constraint, not a preference.

[#6436]: https://github.com/joernio/joern/pull/6436
[PR #6581]: https://github.com/joernio/joern/pull/6581
