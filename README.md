<div align="center">

# joern-ext

**Code property graphs that know your framework.**

A [Joern](https://joern.io) distribution with a Solidity frontend, entry-point and taint models for
twelve languages, and one command that turns source code into a queryable, tagged CPG.

[![CI](https://github.com/NyxFoundation/joern-ext/actions/workflows/ci.yml/badge.svg)](https://github.com/NyxFoundation/joern-ext/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/NyxFoundation/joern-ext?sort=semver&color=success)](https://github.com/NyxFoundation/joern-ext/releases/latest)
[![ghcr.io](https://img.shields.io/badge/ghcr.io-joern--ext-2496ed?logo=docker&logoColor=white)](https://github.com/NyxFoundation/joern-ext/pkgs/container/joern-ext)
[![Joern](https://img.shields.io/badge/Joern-4.0.695-5c6bc0)](https://github.com/joernio/joern/releases/tag/v4.0.695)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

[Quick start](#quick-start) · [What it adds](#what-it-adds-to-joern) · [Languages](#languages) ·
[Install](#install) · [Accuracy](bench/README.md) · [Solidity frontend](docs/solidity2cpg.md) ·
[Integrating](docs/integration.md)

<br/>

<table>
  <tr>
    <td align="center"><a href="docs/examples/java"><img src="docs/assets/flow-java.svg" width="215"/></a><br/><sub><b>Java</b> · Spring → JDBC</sub></td>
    <td align="center"><a href="docs/examples/solidity"><img src="docs/assets/flow-solidity.svg" width="215"/></a><br/><sub><b>Solidity</b> · public fn → external call</sub></td>
    <td align="center"><a href="docs/examples/go"><img src="docs/assets/flow-go.svg" width="215"/></a><br/><sub><b>Go</b> · net/http → os/exec</sub></td>
    <td align="center"><a href="docs/examples/python"><img src="docs/assets/flow-python.svg" width="215"/></a><br/><sub><b>Python</b> · Flask → subprocess</sub></td>
  </tr>
  <tr>
    <td align="center"><a href="docs/examples/javascript"><img src="docs/assets/flow-javascript.svg" width="215"/></a><br/><sub><b>JavaScript</b> · Express → child_process</sub></td>
    <td align="center"><a href="docs/examples/php"><img src="docs/assets/flow-php.svg" width="215"/></a><br/><sub><b>PHP</b> · superglobal → echo</sub></td>
    <td align="center"><a href="docs/examples/c"><img src="docs/assets/flow-c.svg" width="215"/></a><br/><sub><b>C</b> · argv → system()</sub></td>
    <td align="center"><a href="docs/examples/rust"><img src="docs/assets/flow-rust.svg" width="215"/></a><br/><sub><b>Rust</b> · route → Command</sub></td>
  </tr>
</table>

<sub>Every path above was found by running this tool over the file it links to. <a href="docs/examples">Regenerate them →</a></sub>

</div>

---

## Quick start

No install, no JDK. One command turns a codebase into a CPG with the base layers, data flow,
entry-point tags and taint tags already applied:

```bash
docker run --rm -v "$PWD/contracts:/src:ro" -v "$PWD/out:/out" \
  ghcr.io/nyxfoundation/joern-ext:latest run --in /src --out /out
```

```
out/
├── cpg.bin       a normal Joern CPG, enriched and tagged
├── stats.json    counts and ratios: call resolution, type recovery, entry points, sources, sinks
├── report.json   files processed and non-fatal problems
├── flows.json    source-to-sink findings, once you run `flows` (see below)
└── export/       graphs you asked for with --export (pdg, cpg14, ddg, ...)
```

Ask it the question straight away, as JSON:

```bash
docker run --rm -v "$PWD/out:/out" ghcr.io/nyxfoundation/joern-ext:latest \
  flows --cpg /out/cpg.bin --out /out
```

Or open it with the Joern console that ships in the same image:

```bash
docker run --rm -it -v "$PWD/out:/out" --entrypoint joern \
  ghcr.io/nyxfoundation/joern-ext:latest /out/cpg.bin
```

## What a tagged CPG buys you

Take this contract:

```solidity
contract Bank {
    mapping(address => uint) balances;
    function withdraw(address payable to, uint amount) external {
        (bool ok, ) = to.call{value: amount}("");
        require(ok);
        balances[msg.sender] -= amount;
    }
}
```

Stock Joern gives you the syntax. joern-ext also tells you which methods an attacker can reach and
which calls are dangerous, so the taint question is three lines instead of a project-specific hunt:

```scala
joern> cpg.method.where(_.tag.nameExact("ENTRY_POINT")).name.l
res0: List[String] = List("withdraw")

joern> cpg.tag.nameExact("SINK").value.l.distinct
res1: List[String] = List("solidity:call:external-call", "solidity:call:yul")

joern> val sources = cpg.method.where(_.tag.nameExact("ENTRY_POINT")).parameter
joern> val sinks   = cpg.call.where(_.tag.nameExact("SINK")).argument
joern> sinks.reachableByFlows(sources).size
res2: Int = 1
```

Or skip the console: `joern-ext flows --cpg out/cpg.bin` writes those paths as JSON findings, each
with the source, the dangerous call, which arguments the data reaches, and the steps between. When it
finds nothing it says which kind of nothing, because "no source was tagged" and "no flow was found"
are different answers and only one of them is about your code.

The same two tag names work across all twelve languages. Tag values say *why*
(`solidity:public:payable`, `spring:GET /users/{id}`, `python:command:subprocess`), so a report can
quote the reason instead of a node id.

## The same question, eight languages

| | Reachable from | What flows | Arrives at |
|---|---|---|---|
| [![Java](https://img.shields.io/badge/Java-437291?style=flat-square&logo=openjdk&logoColor=white)](docs/examples/java) | `spring:GET /search` | `HttpServletRequest request` → … → `stmt.execute("SELECT * FROM produ…` | `java:sql:jdbc` |
| [![Solidity](https://img.shields.io/badge/Solidity-363636?style=flat-square&logo=solidity&logoColor=white)](docs/examples/solidity) | `solidity:public:nonpayable` | `address payable to` → … → `to.call{value: amount}("")` | `solidity:call:external-call` |
| [![Go](https://img.shields.io/badge/Go-00ADD8?style=flat-square&logo=go&logoColor=white)](docs/examples/go) | `go-web:HandleFunc /ping` | `r.URL.Query()` → … → `w.Write(out)` | `go:xss:template` |
| [![Python](https://img.shields.io/badge/Python-3776AB?style=flat-square&logo=python&logoColor=white)](docs/examples/python) | `flask:POST /convert` | `request.form` → … → `subprocess.check_output("convert …` | `python:command:subprocess` |
| [![JavaScript](https://img.shields.io/badge/JavaScript-F7DF1E?style=flat-square&logo=javascript&logoColor=black)](docs/examples/javascript) | `express:GET /lookup` | `req` → … → `exec('whois ' + domain, (err, std…` | `javascript:command:child_process` |
| [![PHP](https://img.shields.io/badge/PHP-777BB4?style=flat-square&logo=php&logoColor=white)](docs/examples/php) | `php:script $_GET` | `$_GET["page"]` → … → `echo render($page)` | `php:xss:output` |
| [![C](https://img.shields.io/badge/C-A8B9CC?style=flat-square&logo=c&logoColor=black)](docs/examples/c) | `c:entry:main` | `char **argv` → … → `system(cmd)` | `c:command:exec` |
| [![Rust](https://img.shields.io/badge/Rust-000000?style=flat-square&logo=rust&logoColor=white)](docs/examples/rust) | `rust-web:GET /archive/{name}` | `name: String` → … → `Command::new("sh") .arg("-c") .ar…` | `rust:command:process` |

No row there is written by hand: `docs/examples/generate.sh` runs this tool over the file each row
links to and prints what came back. And the middle column is a path through the graph, not a
summary of one — here is the Java row drawn out, blue for the way in, red for where it ends up, and
every box between them a node the analysis walked through.

```mermaid
flowchart TD
    EP(["🌐 spring:GET /search"]):::entry
    N0["HttpServletRequest request<br/><small>Search.java:14</small>"]:::entry
    EP --> N0
    N1["request<br/><small>Search.java:15</small>"]:::step
    N0 --> N1
    N2["getParameter(#quot;q#quot;)<br/><small>Search.java:15</small>"]:::step
    N1 --> N2
    N3["term<br/><small>Search.java:15</small>"]:::step
    N2 --> N3
    N4["#quot; WHERE name LIKE '#quot; + term + #quot;'#quot;<br/><small>Search.java:16</small>"]:::step
    N3 --> N4
    N5["where<br/><small>Search.java:16</small>"]:::step
    N4 --> N5
    N6["#quot;SELECT * FROM products#quot; + where<br/><small>Search.java:18</small>"]:::step
    N5 --> N6
    SINK["💥 stmt.execute(#quot;SELECT * FROM products#quot; + where)<br/><small>Search.java:18 · java:sql:jdbc</small>"]:::sink
    N6 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

<details>
<summary><b>Solidity</b> — ether sent before the balance settles</summary>

[`docs/examples/solidity/Vault.sol`](docs/examples/solidity/Vault.sol)

```solidity
// SPDX-License-Identifier: MIT
pragma solidity ^0.8.20;

contract Vault {
    mapping(address => uint256) public balances;

    function deposit() external payable {
        balances[msg.sender] += msg.value;
    }

    function withdraw(address payable to, uint256 amount) external {
        require(balances[msg.sender] >= amount, "insufficient");
        to.call{value: amount}("");
        balances[msg.sender] -= amount;
    }
}
```

```mermaid
flowchart TD
    EP(["🌐 solidity:public:nonpayable"]):::entry
    N0["address payable to<br/><small>Vault.sol:11</small>"]:::entry
    EP --> N0
    N1["to<br/><small>Vault.sol:13</small>"]:::step
    N0 --> N1
    SINK["💥 to.call{value: amount}(#quot;#quot;)<br/><small>Vault.sol:13 · solidity:call:external-call</small>"]:::sink
    N1 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

<details>
<summary><b>Go</b> — a query parameter into a shell command</summary>

[`docs/examples/go/main.go`](docs/examples/go/main.go)

```go
package main

import (
	"net/http"
	"os/exec"
)

func ping(w http.ResponseWriter, r *http.Request) {
	host := r.URL.Query().Get("host")
	out, _ := exec.Command("sh", "-c", "ping -c1 "+host).Output()
	w.Write(out)
}

func main() {
	http.HandleFunc("/ping", ping)
	http.ListenAndServe(":8080", nil)
}
```

```mermaid
flowchart TD
    EP(["🌐 go-web:HandleFunc /ping"]):::entry
    N0["r.URL.Query()<br/><small>main.go:9</small><br/><small>go:request:net/http</small>"]:::source
    EP --> N0
    N1["r.URL.Query().Get(#quot;host#quot;)<br/><small>main.go:9</small>"]:::step
    N0 --> N1
    N2["host<br/><small>main.go:9</small>"]:::step
    N1 --> N2
    N3["#quot;ping -c1 #quot;+host<br/><small>main.go:10</small>"]:::step
    N2 --> N3
    N4["exec.Command(#quot;sh#quot;, #quot;-c#quot;, #quot;ping -c1 #quot;+host)<br/><small>main.go:10</small>"]:::step
    N3 --> N4
    N5["exec.Command(#quot;sh#quot;, #quot;-c#quot;, #quot;ping -c1 #quot;+host).Ou…<br/><small>main.go:10</small>"]:::step
    N4 --> N5
    N6["out<br/><small>main.go:10</small>"]:::step
    N5 --> N6
    N7["out<br/><small>main.go:11</small>"]:::step
    N6 --> N7
    SINK["💥 w.Write(out)<br/><small>main.go:11 · go:xss:template</small>"]:::sink
    N7 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

<details>
<summary><b>Python</b> — a form field into a shell command</summary>

[`docs/examples/python/app.py`](docs/examples/python/app.py)

```python
import subprocess
from flask import Flask, request

app = Flask(__name__)


@app.route("/convert", methods=["POST"])
def convert():
    name = request.form["filename"]
    return subprocess.check_output("convert " + name + " out.png", shell=True)
```

```mermaid
flowchart TD
    EP(["🌐 flask:POST /convert"]):::entry
    N0["request.form<br/><small>app.py:9</small><br/><small>python:request:request</small>"]:::source
    EP --> N0
    N1["request.form[#quot;filename#quot;]<br/><small>app.py:9</small>"]:::step
    N0 --> N1
    N2["name<br/><small>app.py:9</small>"]:::step
    N1 --> N2
    N3["#quot;convert #quot; + name + #quot; out.png#quot;<br/><small>app.py:10</small>"]:::step
    N2 --> N3
    SINK["💥 subprocess.check_output(#quot;convert #quot; + name + #quot;…<br/><small>app.py:10 · python:command:subprocess</small>"]:::sink
    N3 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

<details>
<summary><b>JavaScript</b> — a query parameter into a shell command</summary>

[`docs/examples/javascript/app.js`](docs/examples/javascript/app.js)

```javascript
const express = require('express');
const { exec } = require('child_process');

const app = express();

app.get('/lookup', (req, res) => {
  const domain = req.query.domain;
  exec('whois ' + domain, (err, stdout) => res.send(stdout));
});

app.listen(3000);
```

```mermaid
flowchart TD
    EP(["🌐 express:GET /lookup"]):::entry
    N0["req<br/><small>app.js:6</small>"]:::entry
    EP --> N0
    N1["req.query<br/><small>app.js:7</small>"]:::step
    N0 --> N1
    N2["req.query.domain<br/><small>app.js:7</small>"]:::step
    N1 --> N2
    N3["domain<br/><small>app.js:7</small>"]:::step
    N2 --> N3
    N4["'whois ' + domain<br/><small>app.js:8</small>"]:::step
    N3 --> N4
    N5["this<br/><small>app.js:8</small>"]:::step
    N4 --> N5
    SINK["💥 exec('whois ' + domain, (err, stdout) =&gt; res.…<br/><small>app.js:8 · javascript:command:child_process</small>"]:::sink
    N5 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

<details>
<summary><b>PHP</b> — a superglobal reaching output</summary>

[`docs/examples/php/index.php`](docs/examples/php/index.php)

```php
<?php

function render(string $template): string
{
    return file_get_contents(__DIR__ . '/views/' . $template);
}

$page = $_GET['page'];
echo render($page);
```

```mermaid
flowchart TD
    EP(["🌐 php:script $_GET"]):::entry
    N0["$_GET[#quot;page#quot;]<br/><small>index.php:8</small><br/><small>php:request:superglobal</small>"]:::source
    EP --> N0
    N1["$page<br/><small>index.php:8</small>"]:::step
    N0 --> N1
    N2["$page<br/><small>index.php:9</small>"]:::step
    N1 --> N2
    N3["$template<br/><small>index.php:3</small>"]:::step
    N2 --> N3
    N4["$template<br/><small>index.php:5</small>"]:::step
    N3 --> N4
    N5["__DIR__ . #quot;/views/#quot;<br/><small>index.php:5</small>"]:::step
    N4 --> N5
    N6["__DIR__ . #quot;/views/#quot; . $template<br/><small>index.php:5</small>"]:::step
    N5 --> N6
    N7["file_get_contents(__DIR__ . #quot;/views/#quot; . $temp…<br/><small>index.php:5</small>"]:::step
    N6 --> N7
    N8["return file_get_contents(__DIR__ . #quot;/views/#quot; …<br/><small>index.php:5</small>"]:::step
    N7 --> N8
    N9["RET<br/><small>index.php:3</small>"]:::step
    N8 --> N9
    N10["render($page)<br/><small>index.php:9</small>"]:::step
    N9 --> N10
    SINK["💥 echo render($page)<br/><small>index.php:9 · php:xss:output</small>"]:::sink
    N10 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

<details>
<summary><b>C</b> — argv through two frames into system()</summary>

[`docs/examples/c/server.c`](docs/examples/c/server.c)

```c
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void handle(const char *name) {
    char cmd[256];
    strcpy(cmd, "ls -l ");
    strcat(cmd, name);
    system(cmd);
}

int main(int argc, char **argv) {
    if (argc > 1) handle(argv[1]);
    return 0;
}
```

```mermaid
flowchart TD
    EP(["🌐 c:entry:main"]):::entry
    N0["char **argv<br/><small>server.c:12</small>"]:::entry
    EP --> N0
    N1["argv[1]<br/><small>server.c:13</small>"]:::step
    N0 --> N1
    N2["const char *name<br/><small>server.c:5</small>"]:::step
    N1 --> N2
    N3["name<br/><small>server.c:8</small>"]:::step
    N2 --> N3
    N4["cmd<br/><small>server.c:8</small>"]:::step
    N3 --> N4
    N5["cmd<br/><small>server.c:9</small>"]:::step
    N4 --> N5
    SINK["💥 system(cmd)<br/><small>server.c:9 · c:command:exec</small>"]:::sink
    N5 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

<details>
<summary><b>Rust</b> — a route parameter into a shell command</summary>

[`docs/examples/rust/src/main.rs`](docs/examples/rust/src/main.rs)

```rust
use std::process::Command;

#[get("/archive/{name}")]
fn archive(name: String) -> String {
    let out = Command::new("sh")
        .arg("-c")
        .arg(format!("tar czf /tmp/out.tgz {}", name))
        .output()
        .unwrap();
    String::from_utf8_lossy(&out.stdout).to_string()
}

fn main() {}
```

```mermaid
flowchart TD
    EP(["🌐 rust-web:GET /archive/{name}"]):::entry
    N0["name: String<br/><small>src/main.rs:4</small>"]:::entry
    EP --> N0
    N1["name<br/><small>src/main.rs:7</small>"]:::step
    N0 --> N1
    N2["name<br/><small>src/main.rs:7</small>"]:::step
    N1 --> N2
    N3["builtin #format_args(#quot;tar czf /tmp/out.tgz {}…<br/><small>src/main.rs:7</small>"]:::step
    N2 --> N3
    N4["alloc::fmt::format(alloc::__export::format_ar…<br/><small>src/main.rs:7</small>"]:::step
    N3 --> N4
    N5["&lt;empty&gt;<br/><small>src/main.rs:7</small>"]:::step
    N4 --> N5
    N6["alloc::__export::must_use({ alloc::fmt::forma…<br/><small>src/main.rs:7</small>"]:::step
    N5 --> N6
    SINK["💥 Command::new(#quot;sh#quot;) .arg(#quot;-c#quot;) .arg(format!(#quot;t…<br/><small>src/main.rs:5 · rust:command:process</small>"]:::sink
    N6 --> SINK
    classDef entry fill:#1f6feb,stroke:#1f6feb,color:#fff
    classDef source fill:#9e6a03,stroke:#9e6a03,color:#fff
    classDef step fill:#30363d,stroke:#484f58,color:#e6edf3
    classDef sink fill:#da3633,stroke:#da3633,color:#fff
```

</details>

## Languages

| Language | Frontend | How it runs | Entry points | Sources & sinks |
| -------- | -------- | ----------- | ------------ | --------------- |
| **Solidity** | `solidity2cpg` (ours) | in-process | `public`/`external`, `receive`, `fallback`, getters | `msg.*`, `tx.origin`, external calls, Yul |
| **Java** | `javasrc2cpg` | in-process | Spring `@*Mapping`, JAX-RS, servlets | `getParameter`, Spring binding → JDBC, Runtime, XXE, LDAP |
| **Python** | `pysrc2cpg` | in-process | Flask, FastAPI, Django, DRF routers | `request.*` → `subprocess`, `eval`, pickle, SQL |
| **Ruby** | `rubysrc2cpg` | in-process | Rails controllers matched to `config/routes.rb` | `params` → `eval`, `system`, `constantize`, SQL |
| **JavaScript / TS** | `jssrc2cpg` | in-process | Express, Fastify, Koa | `req.body/query` → `child_process`, `eval`, SQL |
| **PHP** | `php2cpg` | in-process, needs `php` | Laravel, Symfony, plain scripts | `$_GET`/`$_POST` → `mysqli_query`, `system`, `include` |
| **Go** | `gosrc2cpg` | in-process | `net/http`, gin, echo, chi | `FormValue`, `r.Body` → `exec.Command`, SQL |
| **C#** | `csharpsrc2cpg` | in-process | ASP.NET MVC, minimal APIs, WebForms | `Request.*`, `[FromBody]` → ADO.NET, `Process` |
| **Rust** | `rust2cpg` | in-process | axum, actix-web, rocket | extractors → `Command`, sqlx, unsafe |
| **Kotlin** | `kotlin2cpg` | in-process | Ktor routing, Spring, JAX-RS | `call.receive*` → JDBC, Exposed, `Runtime.exec` |
| **C / C++** | `c2cpg` | in-process | `main`, libFuzzer harnesses | `argv`, `getenv`, `recv` → `strcpy`, `system`, format strings |
| **JVM bytecode** | `jimple2cpg` | in-process | not modelled yet | not modelled yet |
| **Swift** | `swiftsrc2cpg` | in-process | Vapor routes, app deep links and lifecycle | `req.query`, an opened `URL` → `Process`, format strings, file writes |
| Ghidra, ABAP | upstream | needs Joern dist | not modelled yet | not modelled yet |

"In-process" means the frontend runs inside `joern-ext` with no extra setup at all — no Joern
distribution, no `JOERN_HOME`, no network, no second JVM. **Every language modelled here is.**

Seven are pure JVM and arrive from Maven. Five need a native AST generator, which the build
downloads from [`joernio/astgen-monorepo`](https://github.com/joernio/astgen-monorepo) at the
version the frontend itself pins, checks against the release's `SHA256SUMS`, and bundles into one
shared `bin/astgen` directory. That version is read out of each frontend's own `application.conf` on
the classpath, so bumping Joern keeps the binaries in step by itself.

**PHP is the one with a requirement this cannot carry.** `php2cpg` runs PHP-Parser as a `.phar`,
which is bundled, through a system `php` interpreter, which is not something a jar can contain. Give
it `php` 7.1 or later on `PATH` and it runs in-process like the rest; without one, `joern-ext` says
so and names the package rather than letting the frontend report that it "could not be executed".
The phar is pinned by a checksum recorded by hand in `runner/php-parser-checksums.txt`, because that
release publishes none.

Nothing else is left: Swift is in too, at the cost of `SwiftAstGen`'s 183 MB, which is why the
distribution is 754 MB. Only Ghidra and ABAP still need a Joern distribution, and neither is
modelled here — **the Docker image contains the distribution**, so they work there.

## Install

<details open>
<summary><b>Docker</b> (recommended)</summary>

```bash
docker pull ghcr.io/nyxfoundation/joern-ext:latest
```

Tags: `latest`, `vX.Y.Z`, and `vX.Y.Z-joern<joernVersion>` when you need to pin both versions.
The image carries the full Joern distribution and the astgen binaries, so it works offline.

For a persistent workspace there is a compose file:

```bash
SRC=./contracts OUT=./out docker compose run --rm joern-ext run --in /src --out /out
SRC=./contracts OUT=./out docker compose run --rm --entrypoint joern joern-ext /out/cpg.bin
```

</details>

<details>
<summary><b>Release zip</b> (no Docker, needs JDK 21)</summary>

```bash
curl -LO https://github.com/NyxFoundation/joern-ext/releases/latest/download/joern-ext-v0.8.0.zip
unzip joern-ext-v0.8.0.zip -d joern-ext && ./joern-ext/bin/joern-ext --help
```

Solidity, Java, Python and Ruby work out of the box. For the other languages point `JOERN_HOME` at a
[Joern distribution](https://github.com/joernio/joern/releases).

</details>

<details>
<summary><b>Plugin for an existing Joern</b></summary>

Adds the tagging layers to a stock Joern console, without the Solidity frontend:

```bash
joern --add-plugin frameworkmodels-0.8.0.zip
```
```scala
joern> importCpg("cpg.bin")
joern> run.frameworkmodels   // ENTRY_POINT, SOURCE and SINK tags
joern> run.calllinking       // CALL_LINKED_BY_NAME, CALL_LINKED_BY_RECEIVER_TYPE
joern> cpg.method.where(_.tag.nameExact("ENTRY_POINT")).name.l
```

</details>

<details>
<summary><b>From source</b> (JDK 21, sbt)</summary>

```bash
sbt test                 # all modules
sbt runner/stage         # runner/target/universal/stage/bin/joern-ext
sbt overlays/pluginZip   # the Joern plugin zip
```

The `solidityastgen` binary is downloaded at build time from the release pinned in
`frontends/solidity2cpg/src/main/resources/application.conf`. Set `SOLIDITY_ASTGEN_BIN` to skip the
download while developing the generator in
[NyxFoundation/joern-astgen](https://github.com/NyxFoundation/joern-astgen).

</details>

## Usage

```bash
joern-ext run    --in <src> --out <dir> [--language <LANG>] [--export pdg] [--with-dependencies]
joern-ext enrich --cpg <cpg.bin> --out <dir> [--semantics my.semantics] [--export ddg]
joern-ext flows  --cpg <cpg.bin> --out <dir> [--max-flows 500]
joern-ext tags   --cpg <cpg.bin> [--tag SINK] [--samples 3]
joern-ext export --cpg <cpg.bin> --out <dir> --export pdg --format dot
joern-ext stats  --cpg <cpg.bin>
```

`flows` is the one that answers the question: it walks every path from a `SOURCE` or an
`ENTRY_POINT` parameter to a `SINK` argument and writes them as JSON findings. `tags` shows what the
rules matched, with sample call sites, which is how you check them against code you know. Every
command prints its JSON on stdout and writes it to `--out`; log lines go to stderr, so piping into
`jq` works.

| Option | What it does |
| ------ | ------------ |
| `--language` | `SOLIDITY`, `JAVASRC`, `PYTHONSRC`, `RUBYSRC`, `JSSRC`, `PHP`, `GOLANG`, `CSHARPSRC`, `RUST`, ... Default: the extension that occurs most often below `--in` |
| `--export` | `ast`, `cfg`, `cdg`, `ddg`, `pdg`, `cpg14`, `cpg`, `all`. Repeatable |
| `--format` | `dot` (default), `graphml`, `graphson`, `neo4jcsv` |
| `--semantics` | Extra data-flow semantics in Joern's DSL. Repeatable, see [`semantics/`](semantics/README.md) |
| `--with-dependencies` | Let the frontend see the project's libraries, see below |
| `--classpath` | Jars to resolve library types against, for JVM languages. Reads jars; never runs a build tool. Repeatable |
| `--types` | Extra type stubs for libraries the frontend cannot see, see [`types/`](types/README.md). Repeatable |
| `--no-dataflow` | Skip the data-flow overlay when you only need structure |
| `--no-name-linking` / `--name-linking` | Name-based call linking, on by default except for JVM languages |
| `--no-type-recovery` / `--type-recovery` | The frontend's type-recovery post-processing, same default |
| `--joern-home` | Joern distribution for the languages that need one (or `$JOERN_HOME`) |
| `--frontend-arg` | Pass anything else straight to the language frontend. Repeatable |
| `--max-flows` | `flows`: stop after this many paths and set `truncated` (default 500) |

The result is a normal Joern CPG. `importCpg("out/cpg.bin")` in any Joern console works.

## What it adds to Joern

### Entry points — `ENTRY_POINT`

An entry point is a method an outside party can reach. The frontend only knows syntax; the
*framework* decides reachability. Nine models answer that per language:

| Model | Marks | Example tag value |
| ----- | ----- | ----------------- |
| `solidity` | `public`/`external` functions, `receive`, `fallback`, generated getters | `solidity:public:payable` |
| `rails` | controller actions matched against `config/routes.rb` (`get "/x", to:`, `resources`) | `rails:GET /health` |
| `python-web` | Flask/FastAPI decorators, DRF `api_view` and routers, Django `path()` and `as_view()` | `flask:POST /x` |
| `java-web` | Spring `@*Mapping`, JAX-RS verbs, servlet `doGet` | `spring:GET /users/{id}` |
| `express` | `app.get(path, handler)` across Express, Fastify, Koa, routers | `express:GET /users` |
| `go-web` | `http.HandleFunc`, `mux.Handle`, gin/echo/chi verbs | `go-web:HandleFunc /hello` |
| `aspnet` | `[HttpGet]` actions, minimal APIs, WebForms `Page_Load`/`*_Click` | `aspnet:GET {id}` |
| `php-web` | Laravel routes, Symfony `#[Route]`, any script reading `$_GET`/`$_POST` | `laravel:GET /users/{id}` |
| `rust-web` | `#[get("/x")]` attributes, axum `.route()`, actix `.service()` | `rust-web:GET /hello` |
| `ktor` | `routing { get("/x") { ... } }`, with the paths of enclosing `route("/api")` groups prepended | `ktor:POST /api/items` |

Spring, JAX-RS and the servlet API are JVM-wide, so `java-web` covers Kotlin as well. Models match on
names and literals, not resolved types, so they work on CPGs built without dependencies.

### Taint ends — `SOURCE` and `SINK`

Where attacker-controlled data enters, and where it must not arrive unchecked. Categories are the
same across languages: `sql`, `command`, `code`, `file`, `deserialize`, `ssrf`, `xss`, `redirect`,
`xxe`, `ldap`, plus `call`/`selfdestruct` for Solidity. Tag values read
`<language>:<category>:<what>`, e.g. `php:request:superglobal`, `java:sql:jdbc`.

The same layer is where a language's **data-flow semantics** come in: sanitizers stop taint, string
and collection operations carry it. Four files ship today, see [`semantics/`](semantics/README.md).
Dangerous calls are deliberately absent from those files and carry the `SINK` tag instead: the
reaching-def pass treats an argument no mapping names as unused, so declaring a sink hides the very
flows a query is looking for. That is measured, not assumed, and the numbers are in
[`semantics/README.md`](semantics/README.md).

Rules live in one readable table in
[`SourcesAndSinks.scala`](overlays/src/main/scala/io/nyxfoundation/joernext/overlays/SourcesAndSinks.scala) —
adding a framework is adding a row.

### Call linking — `CALL_LINKED_BY_NAME`

Dynamic languages leave most calls on values unresolved. After Joern's own layers the runner links
them to the one project method with the same name and a compatible arity, when exactly one exists
and the name is not a framework verb (`get`, `render`, `save`, ...). Links made from the receiver's
declared type are tagged `CALL_LINKED_BY_RECEIVER_TYPE`. Both are tagged so a query can exclude or
weight them. Measured gain: +54 calls on WebGoat, +28 on WebGoat.NET, +18 on NodeGoat.

### Dependencies — `--with-dependencies`

Without a project's libraries a frontend only sees stubs. Each frontend has its own mode:

| Language | What happens | Needs |
| -------- | ------------ | ----- |
| Solidity | nothing to fetch: Foundry `lib/` and Hardhat `node_modules/` are sources, just keep them. Call resolution 0.74 → **0.99**, findings 5 → **464** on damn-vulnerable-defi | |
| Kotlin | Gradle artifacts resolved. The biggest jump of any language: named-callee ratio 0.21 → **0.97**, findings 98 → **248** | network, Gradle |
| Rust | cargo resolves the crates. Call resolution 0.02 → 0.24 on axum; actix goes 0 → 11 findings, because handler extractor types only resolve with the crates present | network, cargo |
| Java / Kotlin (JVM) | Maven/Gradle artifacts resolved, named-callee ratio 0.78 → 0.83 on WebGoat | network, build tool |
| PHP | composer packages fetched from Packagist as typed stubs (113 → 6988 known methods on a Laravel skeleton). No bodies, so the ratios do not move | network |
| Ruby / JavaScript / C# | small or no movement | network |
| Python | **not usable today**: a 13k-file virtualenv did not finish in 45 minutes, dominated by upstream's type recovery | a populated venv |

When dependencies are in the CPG, `stats.json` adds a `projectOnly` section with the numbers for
your own files. Full measurements: [`bench/README.md`](bench/README.md).

### Type information beats inference — `--classpath`

`--with-dependencies` asks the frontend to *fetch* a project's libraries, which means running its
build tool. `--classpath` is the other half: point at jars that already exist and the frontend
resolves library types against them, reading nothing else.

It is the single largest lever on graph correctness that this project has measured. Checked against
a call graph built from compiled bytecode on the OWASP Benchmark, source analysis resolves 48.6% of
calls to exactly the definition the compiler chose; with the jars available, 96.5%, and no call is
left without a type at all.

The same measurement is why **name-based call linking and the frontend's type recovery are now off
by default for JVM languages**. Both guess at calls a frontend could not resolve, and on Java
neither produced a single exactly-correct edge while between them they misresolved 2571 calls. They
remain on for the dynamic languages they were designed for, where most calls are unresolvable in
principle, and `--name-linking` / `--type-recovery` force them back on.

How this is measured, and what it changed: [`bench/callgraph/`](bench/callgraph/README.md).

### The same hole, for languages with no classpath — `types/`

A frontend resolves a call from the receiver's type, and knows the type only if it has seen the
declaration. Java has the JDK through its symbol solver and the rest through `--classpath`. Go has
neither, so every chain that runs through the standard library loses everything after the first
link: `r.URL.Query().Get("q")` becomes `net/http.Request.URL.<FieldAccess>.<unknown>.Query`, a
receiver expression written where a type belongs.

On oauth2-proxy that was 18.4% of all calls, and **not one of them was a chain the project's own
declarations could have typed**. Inference cannot close that gap; the information is not in the
graph.

[`types/`](types/README.md) carries generated declarations for the Go standard library — 17431 of
them, read out of the toolchain, not written by hand — and three passes resolve against them without
guessing: a receiver is typed only when exactly one candidate has a member of that name (which is
also what tells apart the halves of `file, err := os.CreateTemp(...)`), a bare name is attributed to
a package only from the imports of the file it is in, and a call is moved from the type that *has* a
method to the type that *declares* it, which is where the body is. `--types` adds stubs you generate
for your own dependencies, the way `--classpath` adds jars.

Measured against the compiler's own call graph on oauth2-proxy: exactly-correct edges 66.7% → 78.1%,
calls resolved to a definition the compiler disagrees with 5.0% → 0.5%, and calls reaching a real
body 2956 → 3105.

### Solidity frontend

Joern has no Solidity frontend. `solidity2cpg` builds one on `@solidity-parser/parser` — no compiler,
no `solc` version matching, tolerant of syntax errors. Contracts, inheritance, modifiers lowered to
calls, events and errors as stubs, `using for`, Yul, tuple destructuring, generated getters.
Call resolution measures 0.94–1.00 on self-contained projects, and 0.99 once a project's
libraries are checked out. Checked against `solc`'s own resolution on OpenZeppelin, the call graph
agrees on 0.956 of its edges and contains 0.961 of the compiler's — see
[`bench/callgraph/`](bench/callgraph/README.md).

Details and the CPG mapping: [`docs/solidity2cpg.md`](docs/solidity2cpg.md).

### Notes on individual languages

- [Why PHP stays on Joern rather than Psalm](docs/php.md), and what the low "call resolution"
  number on a PHP project really measures.
- [Calling joern-ext from another tool](docs/integration.md): the container contract, the
  `flows.json` shape, and what a caller has to know about dependency intake.
- [Upstream reports](docs/upstream/README.md): the Joern defects found while building this, with
  reproductions, and the proposal to upstream the Solidity frontend.

## How accurate is it?

`bench/` runs the whole thing over pinned open-source projects and records call resolution, type
recovery, entry points and taint ends per project:

```bash
sbt runner/stage
bench/run.sh                      # everything
bench/run.sh --language SOLIDITY  # one language
bench/run.sh --with-deps          # with each project's dependencies
```

Current numbers and what they mean: [`bench/README.md`](bench/README.md).

Findings are the easy half. The call graph under them is measured separately, against one a compiler
produced — [`bench/callgraph/`](bench/callgraph/README.md) — because a call resolved to the wrong
definition yields a confident wrong answer and a call not resolved yields silence, and neither shows
up in a findings count.

Every method that came out of that, **including the two that were measured and thrown away**, is
written up with its references in
[`docs/analysis-methods.md`](docs/analysis-methods.md).

## Project layout

```
frontends/solidity2cpg   the Solidity frontend
overlays                 framework models, taint rules, call linking (also a Joern plugin)
semantics                data-flow semantics per language (Solidity, PHP, Java, Python)
runner                   the joern-ext CLI
bench                    corpus and measurement harness
docker                   the image
```

## Design

**Joern is not forked.** Everything builds against the artifacts Joern publishes to Maven Central and
is pinned to one upstream release (`joernVersion` in `build.sbt`). Native AST generators live in
[NyxFoundation/joern-astgen](https://github.com/NyxFoundation/joern-astgen), mirroring the upstream
split between `joernio/joern` and `joernio/astgen-monorepo`.

| Change | Where it goes |
| ------ | ------------- |
| Bug or improvement in an upstream frontend | Reported to `joernio/joern` first, with a reproduction. A workaround lands here only while a fix is pending. [Five filed so far](docs/upstream/README.md): two fixed upstream within a day, two open, one declined |
| New language | Built here and offered upstream. Solidity was offered and [declined on maintainer capacity](docs/upstream/solidity2cpg-proposal.md), with the out-of-tree arrangement endorsed instead, so it stays here |
| Framework models, taint rules, semantics | Here. Semantics for widely used libraries are candidates for Joern's `DefaultSemantics` |
| CPG schema or query engine | The only reason to fork, and it would mean forking `codepropertygraph` too. Decided case by case |

A weekly workflow bumps `joernVersion` to the latest release and opens a pull request when the tests
still pass.

## License

[Apache-2.0](LICENSE), the same license as Joern.
