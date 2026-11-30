# Semantics parser silently drops an entry when a blank line follows a mapping

- **Component**: `dataflowengineoss` — `FullNameSemanticsParser`
- **Affects**: Joern 4.0.695 (and every earlier version with this grammar)
- **Severity**: silent wrong result. No warning, no error; a sanitizer simply stops working.
- **Filed**: [joernio/joern#6594](https://github.com/joernio/joern/issues/6594)
- **Outcome**: confirmed and **fixed upstream** in
  [#6599](https://github.com/joernio/joern/pull/6599), merged 2026-11-30. Not yet in a release, so
  the workaround here stays until one carries it.

## What happens

The grammar lets a mapping's destination carry an optional argument name in quotes:

```
dst: argIdx ("(" argName ")")?   // roughly — the name is a quoted string
```

and the lexer folds consecutive newlines into skippable whitespace rather than emitting a newline
token. A **blank line directly after a mapping line** therefore leaves nothing between that mapping
and the next entry, so the parser reads the next entry's quoted name as the previous mapping's
argument name, and that entry disappears.

## Minimal reproduction

```scala
import io.joern.dataflowengineoss.semanticsloader.FullNameSemanticsParser

val withBlank = "\"trim\" 1->-1\n\n\"htmlspecialchars\"\n"
val noBlank   = "\"trim\" 1->-1\n\"htmlspecialchars\"\n"

new FullNameSemanticsParser().parse(withBlank).map(_.methodFullName)
new FullNameSemanticsParser().parse(noBlank).map(_.methodFullName)
```

Observed on 4.0.695:

```
WITH BLANK -> List(trim)
NO BLANK   -> List(trim, htmlspecialchars)
MAPPINGS   -> List((trim, List(FlowMapping(ParameterNode(1,None), ParameterNode(-1,Some(htmlspecialchars))))))
```

The third line is the mechanism made visible: `htmlspecialchars` was absorbed as the argument name of
the destination parameter of `trim`'s mapping.

## Why it matters

Semantics files are written for humans and get blank lines between sections. A sanitizer declared
after a blank line is not merely ignored — it is consumed, so taint keeps flowing through it and the
report fills with flows that the sanitizer already stopped. Three entries of this project's
`solidity.semantics` were lost this way from its first release until the cause was found, with no
diagnostic of any kind.

## What the maintainer found, which was broader

The report above blamed blank lines. The actual cause is wider: `WHITESPACE` contained `\n`, so **any
line break followed by further whitespace** was consumed as one skippable token. That covers three
shapes, not one:

| shape | entry lost? |
| --- | --- |
| a blank line after a mapping | yes |
| trailing whitespace after a mapping, even one space or tab | yes |
| an indented next entry | yes |

The fix removes `\n` from `WHITESPACE` so a mapping can no longer span a line break, with tests for
blank lines in LF and CRLF, trailing whitespace, indented entries and comment lines.

This matters here because **joern-ext's own workaround only covered the blank line**. It was widened
to trim every line after reading this; `SemanticsCountTest` now asserts all five shapes, and also
asserts that the raw parse still loses an entry, so the workaround can be deleted with evidence once
a release carries the upstream fix. The semantics files shipped here were checked and had no trailing
whitespace or indented entries, so no released version lost an entry this way — only a user-supplied
`--semantics` file could have.

## Suggested fix

Either make the lexer emit a newline token so a mapping cannot span a blank line, or require the
optional argument name to be adjacent to its index. A cheaper mitigation that would have caught this
immediately: warn when an entry parses with zero mappings but the next source line starts with `"`.

## Workaround in use here

`Pipeline.normalizeSemantics` replaces every blank line with `#` before parsing, which keeps a single
newline in the token stream, and `SemanticsCountTest` asserts that no declared entry is lost.
