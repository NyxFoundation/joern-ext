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

The reaching-def pass treats **an argument that no mapping names as unused**, and drops the data-flow
edges into it. So an entry with no mappings deletes the sink entirely, and an entry that names the
wrong argument deletes the flows you were looking for.

Measured on DVWA (162 PHP files) with `joern-ext flows`:

| `mysqli_query`, `file_get_contents`, ... declared as | findings |
| --- | --- |
| not declared at all | 111 |
| an entry with no mappings | the call's arguments become unreachable; the sink disappears |
| entries naming the argument that looked dangerous | 104, of which 5 were real and lost |
| the same entries after correcting one argument index | 109, still 13 short |

The 5 that vanished first were `file_get_contents($url, false, $context)`, where the attacker's data
is in argument 3 and the obvious declaration names argument 1. Correcting it moved the loss rather
than removing it.

Not declaring them costs 3 false positives out of 111: a dangerous call then over-approximates as a
passthrough, so taint can leak through a shared connection handle into a later call. Three visible
false positives beat any number of silent false negatives, so dangerous calls are marked with the
`SINK` tag instead, in
[`SourcesAndSinks.scala`](../overlays/src/main/scala/io/nyxfoundation/joernext/overlays/SourcesAndSinks.scala).
`joern-ext flows` reports which arguments each flow arrived at, so a consumer can discard the ones
that land on a handle rather than on a query or a command.

The same applies to a sanitizer that is also a sink: declare it here only for the taint it stops.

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
puts `\n` inside the whitespace token. **Any line break followed by further whitespace** is therefore
one skippable token, leaving nothing between a mapping and the next entry: the parser reads that
entry's quoted name as an argument name and the entry is silently lost. Three shapes do it:

- a blank line after a mapping
- trailing whitespace after a mapping, even a single space or tab
- an indented next entry

Three entries of `solidity.semantics` were being dropped by the first of these before it was found.

The runner trims every line and replaces blank ones with comments before parsing, so files here can
stay readable and any file passed with `--semantics` is safe too. `SemanticsCountTest` asserts all
three shapes survive, and also asserts that a raw parse still loses an entry — so when that test
starts failing, the upstream fix has landed and the workaround can go.

Reported as [joernio/joern#6594](https://github.com/joernio/joern/issues/6594) and fixed in
[#6599](https://github.com/joernio/joern/pull/6599), which removes `\n` from the whitespace token.
Not in a release yet, so the workaround stays.
