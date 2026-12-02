# Examples

One small program per language, each with a path an outsider can walk from a route to something
dangerous. The diagrams and the table in the top-level README are generated from these — nothing in
either is drawn or written by hand.

```sh
sbt runner/stage
docs/examples/generate.sh > /tmp/gallery.md     # table rows, mermaid, and the SVGs in docs/assets/
```

| | the example | what it shows |
| --- | --- | --- |
| Solidity | [`solidity/Vault.sol`](solidity) | a `public` function sending ether before the balance settles |
| Java | [`java/Search.java`](java) | a Spring request parameter concatenated into SQL |
| Go | [`go/main.go`](go) | a query parameter into `os/exec`, and its output back into the response |
| Python | [`python/app.py`](python) | a Flask form field into `subprocess` |
| JavaScript | [`javascript/app.js`](javascript) | an Express query parameter into `child_process` |
| PHP | [`php/index.php`](php) | a superglobal reaching output |
| C | [`c/server.c`](c) | `argv` through two frames into `system()` |
| Rust | [`rust/src/main.rs`](rust) | a route parameter into `Command` |

## The scripts

| | |
| --- | --- |
| [`generate.sh`](generate.sh) | runs the CLI over each example and calls the three below |
| [`to-table.py`](to-table.py) | one markdown row per example: entry point, what flows, where it arrives |
| [`to-mermaid.py`](to-mermaid.py) | the whole path as a mermaid flowchart, every step a node |
| [`to-svg.py`](to-svg.py) | the same path as a thumbnail, for the grid at the top of the README |

All three read the same `flows.json`, so they cannot disagree with each other or with the tool. If a
change to the analysis moves a path, regenerating moves the README with it — which is the point of
not drawing them.

## Writing another one

Add a directory with the smallest program that has a real entry point and a real sink, add it to the
loop in `generate.sh`, and run it. If the tool finds nothing, `flows.json` says which kind of
nothing — no source tagged, no sink tagged, no entry point, or no path between them — and that is
usually the thing to fix in the models rather than in the example.
