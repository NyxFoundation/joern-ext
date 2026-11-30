# PHP: why it stays on Joern

A recurring question while building this: PHP has a mature dedicated taint engine in
[Psalm](https://psalm.dev), whose `--taint-analysis` mode is well tested on real applications. Should
PHP be routed to Psalm instead of Joern? The answer here is **no**, and this records why, with the
measurements the decision rests on.

## The number that looked bad is the wrong number

On DVWA (162 files, a96943d) `callResolutionRatio` is **0.20**, which reads like a broken frontend.
It is not what it appears to be. That ratio counts calls whose callee is a method node *with a body*
in the graph. PHP's dangerous operations are free functions in the engine — `mysqli_query`,
`system`, `eval`, `unserialize`, `include` — which have no body to link to, by construction.

The number that matters for a taint query is how many calls have a usable name:

| DVWA | |
| --- | --- |
| non-operator calls | 3310 |
| of those, with no resolvable name | 86 |
| named-callee ratio | 0.97 |
| `UNKNOWN` nodes | 0 |

Sources, sinks and semantics all match on the name, so 0.97 is the ceiling the engine actually works
against. The 86 that fail are not random: they are `$stmt->bindParam` (18), `->execute` (14),
`->prepare` (14), `->fetchArray` (8) — method calls on a PDO or mysqli object whose class lives in
the PHP engine. That is the *prepared statement* API, the safe path, so missing it costs recall on
flows that were never the dangerous ones.

## The end-to-end claim holds

`TaintEndToEndTests` runs the real pipeline over two PHP files and asserts the thing a user cares
about:

```php
// vuln.php — taint must arrive
$id = $_GET['id'];
mysqli_query($conn, "SELECT * FROM users WHERE id = '" . $id . "'");

// safe.php — taint must stop
$name  = $_GET['name'];
$clean = mysqli_real_escape_string($conn, $name);
mysqli_query($conn, "SELECT * FROM users WHERE name = '" . $clean . "'");
```

The flow reaches `mysqli_query` in `vuln.php` and does not reach it in `safe.php`. Concatenation,
the superglobal read, and the sanitizer's semantics all behave. That is the whole mechanism in
miniature, and it works.

## What Psalm would cost

- **A working install per project.** Psalm needs `composer install` to have succeeded and a
  `psalm.xml` tuned to the project. Joern parses source as found, which is what an audit of an
  unfamiliar codebase usually has.
- **A second graph that does not join.** Psalm emits its own taint report, not a CPG. Every
  downstream consumer — the SINK/SOURCE tags, the entry-point model, a cross-file reachability query
   — would need a PHP-shaped branch, and a finding in PHP could not be compared with one in Java.
- **PHP only.** The ten languages here share one query surface. Adding an engine for one of them
  trades that away.

Psalm's advantage is real where it applies: it understands modern typed PHP, docblock annotations
and framework stubs far better than any frontend will. It is the better tool for a single, typed,
composer-managed application that a team owns.

## Decision

PHP stays on Joern. Dependency intake stays available for the cases where vendor types matter
(`--with-dependencies` takes a Laravel skeleton from 113 to 6988 known methods).

Revisit if a measurement shows PHP flows that Psalm finds and this does not. The way to settle that
is a shared corpus with known-true findings, which `bench/` is the right place to grow into. Until
such a measurement exists, this is an argument from architecture, not from recall.
