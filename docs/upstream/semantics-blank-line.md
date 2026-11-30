# Semantics parser silently drops an entry when a blank line follows a mapping

- **Component**: `dataflowengineoss` — `FullNameSemanticsParser`
- **Affects**: Joern 4.0.695 (and every earlier version with this grammar)
- **Severity**: silent wrong result. No warning, no error; a sanitizer simply stops working.
- **Filed**: [joernio/joern#6594](https://github.com/joernio/joern/issues/6594)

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

## Suggested fix

Either make the lexer emit a newline token so a mapping cannot span a blank line, or require the
optional argument name to be adjacent to its index. A cheaper mitigation that would have caught this
immediately: warn when an entry parses with zero mappings but the next source line starts with `"`.

## Workaround in use here

`Pipeline.normalizeSemantics` replaces every blank line with `#` before parsing, which keeps a single
newline in the token stream, and `SemanticsCountTest` asserts that no declared entry is lost.
