# Recall against known vulnerabilities

`bench/README.md` measures the graph and counts what the tool reports. It cannot say whether those
reports are *right*, because nothing in that corpus says where the bugs are. This measures the one
thing a labelled corpus can settle: **of a set of real, advisory-backed vulnerabilities, how many
does the tool point at the right file for.**

```bash
sbt runner/stage
bench/recall/run.py --repo zulip/zulip     # one repo
bench/recall/run.py                        # every case
```

## Where the labels come from

[NyxFoundation/oss-bugfixes](https://github.com/NyxFoundation/oss-bugfixes) mines bug-fix commits
out of open-source repositories. One row per commit, recording the files the fix touched. A fix
commit therefore names a code state that *had* a known bug, in known files: its parent.

`cases.json` is the filtered subset, vendored so this does not depend on a 95 MB parquet:

| filter | kept |
| --- | --- |
| `domains/webapp`, all commits | 413,492 |
| `is_security_fix` | 53,633 |
| **and carries a CVE or GHSA id** | 372 |
| **and `impact_class` contains `injection`** | 49 |
| and written in a language joern-ext models, parent known | **46 commits, 22 distinct advisories** |

The second filter is the one that matters. `is_security_fix` is produced by a classifier, and
scoring ourselves against another tool's opinion would be marking our own homework. A CVE or GHSA id
is evidence from outside both tools. It costs two orders of magnitude of sample size, and it is
worth it.

## What the number means

For each case: check out the parent commit, run `joern-ext run` and `joern-ext flows` over the whole
tree, and ask whether any finding's source or sink lands in one of the files the fix touched. Test
and fixture paths in the fix are not counted — a finding in a test is not the vulnerability.

**This is recall at file granularity. It is not precision.** A finding outside the fixed files is
not proven wrong: nothing in the corpus says whether it is a different real bug or a false positive.
Precision needs every finding adjudicated by hand, which no public corpus provides.

`selectivity` is reported alongside, and the recall figure should not be read without it: it is the
share of the analysed tree that the findings touch at all, which is roughly the rate at which a tool
answering at random would land on the right file. A recall of 0.56 against a selectivity of 0.025 is
a real signal; the same recall against a selectivity of 0.5 would be noise.

## Where it stands

| repo | mostly | before | after |
| --- | --- | --- | --- |
| `TryGhost/Ghost` | JSSRC | 2 miss, 1 timeout | 2 hit, 1 miss |
| `directus/directus` | JSSRC | 1 hit | 1 hit |
| `discourse/discourse` | RUBYSRC | 5 miss, 5 timeout, 3 nothing-analysed | *not re-run* |
| `grafana/grafana` | GOLANG | 4 hit, 1 miss | 4 hit, 1 miss |
| `oauth2-proxy/oauth2-proxy` | GOLANG | 1 hit | 1 hit |
| `open-policy-agent/opa` | GOLANG | 1 hit | 1 hit |
| `zulip/zulip` | PYTHONSRC | 5 hit, 4 miss | 7 hit, 2 miss |

Six of the seven were re-measured after the call-graph work in
[`bench/callgraph/`](../callgraph/README.md); on those, **12 of 20 became 16 of 20**. Two repositories
moved and the rest did not:

- **zulip** 5 → 7. `pysrc2cpg` leaves `AST_PARENT_FULL_NAME` empty, so the call linker's table of
  methods-by-type was empty and a receiver's type could never decide a call. Deriving the owner from
  the method's own full name fixed it for every frontend that leaves it unset.
- **Ghost** 0 → 2, one of them a case that previously timed out.

`discourse` was not re-run. It is the Ruby repository whose frontend does not finish — five of its
thirteen cases are timeouts and three analysed nothing — and at twenty minutes a case, re-measuring
it costs hours to turn timeouts into timeouts. Its rows are carried over, and the overall figure
below includes them, so read it as a floor.

**16 of 30 scored cases**, selectivity around 0.03–0.06 — the share of the tree the findings touch
at all, which is roughly what guessing would score.

## Known limits

- **Not every security fix is a taint-reachability bug.** This domain's largest OWASP category is
  broken access control, which a source-to-sink model does not address at all. Filtering to
  `injection` is what makes the comparison fair, and it is most of why only 46 cases survive.
- **File granularity, not line.** The corpus records changed files; matching a finding to a changed
  *line* would need the diff, and a taint path legitimately starts in a different file from the one
  the fix edited.
- **One commit per bug, sometimes several.** A backported fix appears once per branch, so 46 commits
  carry 22 distinct advisories. Report both.
- **Dependencies are not analysed**, so a flow that only exists through library code is invisible
  here, as it is everywhere else in this project.
