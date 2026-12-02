# Calling joern-ext from another tool

joern-ext is a CLI that writes files. Integrating it means running one container and reading two JSON
files, with no library dependency and no Scala on the calling side.

## The contract

```bash
docker run --rm \
  -v "$SRC":/src:ro \
  -v "$OUT":/out \
  ghcr.io/nyxfoundation/joern-ext@sha256:<digest> \
  run --in /src --out /out --language auto
```

then

```bash
docker run --rm -v "$OUT":/out ghcr.io/nyxfoundation/joern-ext@sha256:<digest> \
  flows --cpg /out/cpg.bin --out /out
```

| File | Written by | Contents |
| --- | --- | --- |
| `cpg.bin` | `run` | the enriched graph, loadable by stock Joern |
| `stats.json` | `run` | counts and ratios, including how much of the code actually resolved |
| `flows.json` | `flows` | the findings: source-to-sink paths |

Every command writes its JSON to stdout **and** to the output directory. Log lines go to stderr, so
`... flows --cpg /out/cpg.bin | jq .` works. The exit code is 0 on success, 1 on an internal error, 2
on a bad command line.

### Reading the resolution numbers in `stats.json`

`callNamedRatio` counts calls whose callee the frontend claimed to name, and a frontend can claim
wrongly. Go never admits an unresolved call: it invents a plausible name, so a CPG can report
`callsUnresolved: 0` and `callNamedRatio: 1.0` while thousands of calls point at methods that do not
exist. Read **`callsInventedCallee`** alongside them — callees named on a type the project declares,
which that type does not have, where a body of that name does exist to be reached. Non-zero means
calls are landing on stubs instead of code, and data flowing through them is invisible.

`callResolutionRatio` is the one that counts bodies rather than names, so it is the honest number
for "how much of this program can actually be followed". For JVM languages, `--classpath` is what
moves it. See [`bench/callgraph/`](../bench/callgraph/README.md) for how both are checked against a
compiler's own graph.

## `flows.json`

Each finding carries an `entryPoint`: the route or handler that makes it reachable from outside, or
an empty list when the flow is internal to the program. That is the difference between "this code
can be reached by anyone" and "this code can be reached", and it is worth reading before the rest.

```json
{
  "language": "PHP",
  "joernVersion": "4.0.695",
  "joernExtVersion": "0.8.0",
  "sources": 593,
  "entryPointParameters": 5,
  "sinks": 466,
  "findings": 111,
  "truncated": false,
  "results": [
    {
      "category": "sql",
      "source": {
        "kind": "SOURCE",
        "tags": ["php:request:superglobal"],
        "file": "login.php", "line": 12,
        "method": "login.php:<global>",
        "code": "$_POST[\"user\"]"
      },
      "sink": {
        "name": "mysqli_query",
        "arguments": [2],
        "tags": ["php:sql:query"],
        "file": "login.php", "line": 18,
        "method": "login.php:<global>",
        "code": "mysqli_query($conn, $sql)"
      },
      "steps": [ { "file": "...", "line": 12, "method": "...", "code": "..." } ]
    }
  ]
}
```

Fields worth knowing:

- **`category`** is the middle field of the sink's tag: `sql`, `command`, `code`, `file`,
  `deserialize`, `ssrf`, `xss`, `redirect`, `xxe`, `ldap`, and `call`/`selfdestruct` for Solidity.
- **`sink.arguments`** are the argument positions the data was found to reach, 1-based, with 0 for
  the receiver. This is the field to filter on, but read it per category rather than with one rule.
  For a SQL or command sink the finding is the flow into the query or command string, and a flow
  into a connection handle usually is not. For a Solidity external call the receiver *is* the
  finding: argument 0 is the address being called. Several positions can appear for one call,
  because a call with no declared data-flow semantics over-approximates and taint at one argument
  marks the others.
- **`source.kind`** is `SOURCE` for a tagged expression and `ENTRY_POINT` for a parameter of a method
  a framework model identified as externally reachable. The second is the weaker signal: it says the
  value *can* be attacker-controlled, not that it is.
- **`truncated`** means `--max-flows` was hit and the list is partial. Raise it or narrow the input.
- **`note`** is present only when there are no findings, and it says *which* kind of empty result this
  is. They are not equivalent, and only one of them is informative:

  | situation | what it means |
  | --- | --- |
  | nothing tagged at all | no question could be asked; the result says nothing about the code |
  | sinks but no source or entry point | nowhere for a flow to start, usually no framework model matched |
  | sources but no sink | nowhere for a flow to end |
  | entry points but no tagged source | a search ran, but no specific input read was recognised: "nothing obvious", not "clean" |
  | sources, entry points and sinks, no flow | the only genuinely informative empty result, and still subject to the dependency caveat below |

  Never report an empty `results` as "no vulnerabilities" without reading this field.
- `results` are deduplicated per source location, sink location and sink argument, keeping the
  shortest path.

A finding is evidence to review, not a vulnerability. The reachability is computed; the judgement is
not.

## Pin the image by digest

`latest` moves, and so does a tag when a release is rebuilt. For an audit that has to be reproducible,
resolve the digest once and record it next to the findings:

```bash
docker buildx imagetools inspect ghcr.io/nyxfoundation/joern-ext:v0.9.0 | awk '/^Digest:/{print $2; exit}'
```

The digest that command prints is the one to put after `@sha256:` in the run commands above.

`flows.json` carries `joernVersion` and `joernExtVersion`, so a stored result can always be traced
back to the code that produced it.

## Security notes for the caller

- **The default run does not execute the analysed code.** Frontends parse; they do not build or run
  the project. The container needs no network for a default run.
- **`--with-dependencies` does execute the project's build tooling**: composer for PHP, Maven or
  Gradle for the JVM, cargo for Rust, NuGet for C#. That is running third-party build scripts from
  the code under audit. Use it only on code you have decided to trust that far, in a sandbox, and
  keep it off by default.
- **Mount the source read-only** (`-v "$SRC":/src:ro`). Nothing in a run needs to write to it.
- **The output directory holds the whole graph**, which includes source text. It is as sensitive as
  the source and should be handled the same way.

## Querying the CPG directly instead

`flows.json` answers one question. For anything else, the same `cpg.bin` opens in stock Joern with the
tags intact:

```bash
docker compose run --rm --entrypoint joern joern-ext /out/cpg.bin
joern> cpg.method.where(_.tag.nameExact("ENTRY_POINT")).name.l
```

See the README for the query surface the tags give you.
