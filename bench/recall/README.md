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
