# Data-flow semantics

One file per language describing how taint moves through calls whose body Joern cannot see: built-ins,
standard libraries, framework APIs. Without them the engine over-approximates every external call,
and a report fills with flows that an `htmlspecialchars()` already stopped.

| File | Language | Matched how |
| ---- | -------- | ----------- |
| `solidity.semantics` | `SOLIDITY` | exact names: solidity2cpg emits `<builtin>.require`, `<yul>.sload`, ... |
| `php.semantics` | `PHP` | exact names: php2cpg names built-ins plainly (`mysqli_query`) |
| `javasrc.semantics` | `JAVASRC` | regular expressions: names carry a signature that differs per overload |
| `pythonsrc.semantics` | `PYTHONSRC` | regular expressions: names carry the module path the import resolved to |

The runner applies the file matching the CPG's language automatically, after Joern's own
`DefaultSemantics`. Add more with `joern-ext run --semantics my.semantics` (repeatable); later files
win.

## Format

Joern's semantics DSL, one entry per line:

```
"<method full name>" <src>-><dst> ...
```

- Argument indices are 1-based. `0` is the receiver of an instance method, `-1` the return value.
- `PASSTHROUGH` maps every argument to the return value.
- **A name with no mapping stops taint.** That is how a sanitizer is declared, and it is the single
  most effective entry in these files.
- A line starting with `#` is a comment.

joern-ext adds one thing to the DSL: **a name that starts with `^` or ends with `$` is matched as a
regular expression** against the method full name. Library names carry signatures and module paths
that differ per call site, so an exact name is only useful for a language's built-ins.

```
"htmlspecialchars"                                   # sanitizer: taint stops here
"trim" 1->-1                                         # the result carries the argument's taint
"str_replace" 1->-1 2->-1 3->-1
"^java\.lang\.String\.(trim|toLowerCase):.*$" PASSTHROUGH
```

## Why sinks are not declared here

These files describe sanitizers and value-carrying helpers. They deliberately say nothing about
dangerous calls such as `mysqli_query` or `eval`, because declaring one makes it *harder* to find.

An entry with no mappings means "nothing flows through this call". Joern's reaching-def pass reads
that as "no argument of this call is used", and drops the data-flow edges **into** the arguments as
well, so a query can no longer see taint arrive. Measured on a two-file PHP project, declaring
`mysqli_query` cut flows into its arguments from 14 to 2.

Dangerous calls are marked with the `SINK` tag instead, in
[`SourcesAndSinks.scala`](../overlays/src/main/scala/io/nyxfoundation/joernext/overlays/SourcesAndSinks.scala).
That is what a reachability query starts from, and it costs the data-flow engine nothing. The same
applies to a sanitizer that is also a sink: declare it here only for the taint it stops.

## Finding the names a frontend uses

Names differ per frontend, so read them off a real CPG rather than guessing:

```scala
joern> cpg.call.nameExact("executeQuery").methodFullName.l.distinct
res0: List[String] = List("java.sql.Statement.executeQuery:java.sql.ResultSet(java.lang.String)")
```

For solidity2cpg the shapes are fixed and documented in [`docs/solidity2cpg.md`](../docs/solidity2cpg.md):
built-ins are `<builtin>.<name>`, address members `<builtin>.address.<name>`, ABI functions
`<builtin>.abi.<name>`, Yul instructions `<yul>.<name>`.

## A grammar trap to know about

Joern's grammar lets a mapping's destination carry an optional argument name in quotes, and its lexer
folds two consecutive newlines into skippable whitespace. A **blank line directly after a mapping
line** therefore leaves nothing between that mapping and the next entry, and the parser reads the
next entry's quoted name as an argument name — the entry is silently lost. Three entries of
`solidity.semantics` were being dropped this way before it was found.

The runner replaces blank lines with comments before parsing, so files here can stay readable and any
file passed with `--semantics` is safe too. `SemanticsCountTest` asserts that no entry is lost.
