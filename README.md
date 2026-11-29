# joern-ext

Extensions to [Joern](https://joern.io) maintained by NyxFoundation: language frontends Joern does not
ship, framework models that mark entry points, data-flow semantics for built-ins and libraries, a
runner that applies all of it in one command, and a bench harness to measure frontends on real code.

Joern itself is **not forked**. Everything here builds against the Joern artifacts published to Maven
Central and is pinned to one upstream release (`joernVersion` in `build.sbt`). The native AST
generators live in [NyxFoundation/joern-astgen](https://github.com/NyxFoundation/joern-astgen),
mirroring the upstream split between `joernio/joern` and `joernio/astgen-monorepo`.

## Layout

| Path | What | Status |
| ---- | ---- | ------ |
| `frontends/solidity2cpg` | Solidity frontend (`@solidity-parser/parser` via `solidityastgen`, no compiler needed) | first release: contracts, inheritance, modifiers, events/errors, Yul, tuple lowering, inherited-call resolution |
| `overlays` | Framework models (`ENTRY_POINT` tags) as a Joern layer and a Joern plugin zip | Solidity, Rails, Flask/FastAPI/Django/DRF, Spring/JAX-RS/servlets, Express/Fastify, Go net/http/gin, ASP.NET (MVC, minimal APIs, WebForms), PHP (Laravel, Symfony, plain scripts), Rust (axum, actix-web, rocket) |
| `semantics` | Data-flow semantics in Joern's DSL, bundled per language and loadable per run | `solidity.semantics` (built-ins, ABI, low-level calls, Yul) |
| `runner` | `joern-ext` CLI: parse, overlays, data flow, export, stats | in-process for Solidity, Java, Python and Ruby (with Joern's post-processing); `joern-parse` of the pinned distribution for JavaScript, Go, C#, PHP, C/C++, Kotlin, Swift, Rust |
| `bench` | Corpus of open source projects and a script that collects `stats.json` per project | Solidity, Ruby, JavaScript, Python, Java, C#, Rust, PHP projects pinned |
| `docker` | Image with the pinned Joern distribution plus this repository's runner | `ghcr.io/nyxfoundation/joern-ext` |

## Build

Requires JDK 21 and sbt (the build itself fetches sbt 1.11.7).

```bash
sbt test                 # all modules; downloads solidityastgen from joern-astgen releases
sbt runner/stage         # runner/target/universal/stage/bin/joern-ext
sbt solidity2cpg/stage   # the frontend on its own (frontends/solidity2cpg/target/universal/stage)
sbt overlays/pluginZip   # overlays/target/joernext-frameworkmodels-<version>.zip for `joern --add-plugin`
```

The `solidityastgen` binary is downloaded at build time from the release pinned in
`frontends/solidity2cpg/src/main/resources/application.conf`. Set `SOLIDITY_ASTGEN_BIN` to a locally
built binary (or put `solidityastgen` on the PATH) to skip the download, e.g. while developing the
generator.

## Run

```bash
joern-ext run --in contracts/ --out out/ --export pdg --export cpg14
#   out/cpg.bin       the CPG with base layers, data flow and framework models applied
#   out/report.json   files processed and non-fatal problems (Joern scan report)
#   out/stats.json    counts and ratios, see bench/README.md
#   out/export/pdg/   one .dot per method
joern-ext run --in app/ --language RUBYSRC --joern-home /opt/joern/joern-cli --out out/
joern-ext enrich --cpg out/cpg.bin --semantics my.semantics --export ddg --out out/
joern-ext stats --cpg out/cpg.bin
```

`--language` defaults to the extension that occurs most often below `--in`. Solidity, Java
(`JAVASRC`), Python (`PYTHONSRC`) and Ruby (`RUBYSRC`) run in-process, including the type-recovery
post-processing that `joern-parse` would apply. Every other language needs a Joern distribution
(`--joern-home` or `$JOERN_HOME`), which the Docker image provides. PHP additionally needs a `php`
interpreter on the PATH (php2cpg runs Joern's bundled php-parser with it; the image has `php-cli`):

```bash
docker run --rm -v "$PWD/contracts:/src" -v "$PWD/out:/out" ghcr.io/nyxfoundation/joern-ext:latest run --in /src --out /out --export pdg
```

### Sources and sinks

The same layer tags where attacker-controlled data enters (`SOURCE`) and where it must not arrive
unchecked (`SINK`), per language: PHP superglobals and Laravel request accessors, Django/Flask
`request.*`, Rails `params`/`request`, Express `req.body/query/params`, servlet `getParameter` and
Spring binding annotations, ASP.NET `Request.*` and `[FromBody]`, Go `FormValue`/`r.Body`, axum/actix
extractors, Solidity `msg.*`/`tx.origin`/`block.*`; and as sinks SQL execution, command execution,
code evaluation, file access, deserialization, outbound HTTP, HTML output, redirects, XML parsing,
LDAP and, for Solidity, external calls, `selfdestruct` and Yul storage/call instructions. Tag values
are `<language>:<category>:<what>` (`python:command:subprocess`), so a query can start from
`cpg.tag.nameExact("SOURCE")` instead of guessing names per project. Rules match on names and code
patterns (`overlays/.../SourcesAndSinks.scala`); `stats.json` reports `sources` and `sinks` counts.

### Call linking by name

After Joern's own layers the runner links calls the frontend left unresolved (`<unknownFullName>`,
`<unresolvedNamespace>`) to the one project method with the same name and a compatible parameter
count, when exactly one exists and the name is not a framework verb (`get`, `render`, `save`, ...).
Functions assigned to properties (`this.getUserById = ...`) count by their property name. Every such
link is tagged `CALL_LINKED_BY_NAME`, so a query can exclude or weight them; `--no-name-linking` turns
the step off. Python and Ruby already get an equivalent step from Joern's post-processing.

### Dependencies

Without the project's dependencies a frontend only sees stubs for library calls. `--with-dependencies`
turns on whatever dependency mode the frontend has:

| language | what happens | needs |
| -------- | ------------ | ----- |
| PHP | `--download-dependencies`: composer packages are fetched from Packagist and parsed as type stubs (laravel skeleton: 113 to 6988 known library methods) | network |
| Java | `--fetch-dependencies`: Maven/Gradle artifacts are resolved for type information | network, build tool |
| C# | `--download-dependencies`: NuGet packages are resolved for type information | network |
| Go | `--fetch-dependencies`: `go mod` dependencies are resolved | network, go toolchain |
| Kotlin | `--download-dependencies`: Maven/Gradle artifacts are resolved | network, build tool |
| Python | the virtualenv at `--dependencies-path <path>` (default `.venv`) is parsed as input, so library bodies become part of the CPG | a populated venv, several minutes for large frameworks |
| Solidity | nothing to fetch: Foundry `lib/` and Hardhat `node_modules/` are sources, just do not exclude them (`bench/run.sh --with-deps` keeps them) | |
| Rust | `--expand-proc-macros`: `rust_ast_gen` runs build scripts and expands procedural macros | cargo toolchain; the expanded code currently adds many unhandled nodes, so measure before relying on it |

Any other frontend option can be passed with `--frontend-arg <arg>` (repeatable). For Java, Python and
Ruby this switches from the in-process frontend to the one of the Joern distribution at `--joern-home`.
`bench/run.sh --with-deps` runs the corpus in this mode (results land in `<name>+deps.json`); `stats.json` then
carries a `projectOnly` section with the numbers for the project's own files.

The CPG is a normal Joern CPG: `importCpg("out/cpg.bin")` in the Joern console works, and
`cpg.method.where(_.tag.nameExact("ENTRY_POINT"))` lists the entry points.

## Framework models

An entry point is a method an outside party can reach. The frontend only knows the syntax; the
framework decides reachability, so the models live in `overlays` as `FrameworkModel`s and tag
methods with `ENTRY_POINT` whose value says why:

| model | language | what it marks | tag value |
| ----- | -------- | ------------- | --------- |
| `solidity` | SOLIDITY | `public`/`external` functions, `receive`, `fallback` | `solidity:public:payable` |
| `rails` | RUBYSRC | public actions of `*Controller` classes, matched against `config/routes.rb` (`get "/x", to: "c#a"`, `resources :x`) | `rails:GET /health`, `rails:resources users#index`, `rails:public C#a` |
| `python-web` | PYTHONSRC | Flask/FastAPI route decorators, DRF `api_view`, Django `path()` with functions or `as_view()` classes | `flask:POST /x`, `django:b/ BView.get` |
| `java-web` | JAVASRC | Spring `@*Mapping` methods, JAX-RS verbs, servlet `doGet` etc. | `spring:GET /users/{id}`, `jaxrs:POST`, `servlet:doGet` |
| `express` | JSSRC | `app.get(path, handler)` style registrations (Express, Fastify, Koa, routers) | `express:GET /users` |
| `go-web` | GOLANG | `http.HandleFunc`, `mux.Handle`, gin/echo/chi verbs | `go-web:HandleFunc /hello` |
| `aspnet` | CSHARPSRC | actions of `ControllerBase`/`*Controller` classes with `[HttpGet]` etc., minimal APIs `app.MapGet`, WebForms `Page_Load`/`*_Click` | `aspnet:GET {id}`, `aspnet:GET /ping`, `aspnet:webforms Login.Page_Load` |
| `php-web` | PHP | Laravel `Route::get/post/.../resource` (closures, `[Ctrl::class, 'm']`, `'Ctrl@m'`), Symfony `#[Route]`, public actions of `*Controller` classes, and every script that reads `$_GET`/`$_POST`/`$_REQUEST`/`$_COOKIE`/`$_FILES`/`$_SERVER` | `laravel:GET /users/{id}`, `symfony:Route /x`, `php:script $_POST` |
| `rust-web` | RUST | `#[actix_web::get("/x")]` / `#[rocket::get]` attributes, axum `Router::new().route("/x", get(h))`, actix `.route("/x", web::get().to(h))` | `rust-web:GET /hello` |

Models match on names and literals, not on resolved types, so they work on CPGs built without
dependencies. Kotlin (Ktor) is not modelled yet.

## Decision rules

- **Bug or improvement in an upstream frontend** (Ruby, C#, Rust, ...): pull request to
  `joernio/joern` first. A patched copy of a frontend is added here only while such a PR is pending
  or was declined, as a snapshot at the pinned version plus patches.
- **New language**: built here, offered upstream once it reaches the maturity upstream calls
  "Medium". Solidity is the first.
- **Framework models and semantics**: here. Semantics for widely used libraries are candidates for
  Joern's `DefaultSemantics`.
- **Changes to the CPG schema or the query engine**: the only reason to fork, and it would mean
  forking `ShiftLeftSecurity/codepropertygraph` as well. Decided case by case.

## Versions

- `build.sbt` pins `joernVersion` and `cpgVersion`; `./updateDependencies.sh` moves both to the
  latest release and the `bump-joern` workflow opens a weekly pull request when tests pass.
- Releases are tagged `vX.Y.Z`; the Docker image is also tagged `vX.Y.Z-joern<joernVersion>`.
- `frontends/solidity2cpg/src/main/resources/application.conf` pins the `solidityastgen` release.

## solidity2cpg in short

- `contract`, `library`, `interface` and `abstract contract` are `TYPE_DECL`s whose full name is the
  contract name; `inheritsFromTypeFullName` lists the bases, so Joern's `TypeHierarchyPass` links them.
- Functions are `C.f:<returnType>(<paramTypes>)`; constructors `C.<init>`, `receive`, `fallback`.
  Visibility is a `MODIFIER`, mutability (`payable`, `view`, `pure`) and `override` are `ANNOTATION`s.
- A modifier is a method; `function f() onlyOwner` calls `onlyOwner()` at the start of the body.
- Events and custom errors are method stubs; `emit E(x)` and `revert Err(x)` call them.
- State variables are `MEMBER`s, read and written as `this.x`; initializers go to `<clinit>`.
- Built-ins are `<builtin>.require`, `<builtin>.keccak256`, `<builtin>.abi.encode`,
  `<builtin>.address.call` (receiver as argument 0, `value`/`gas` as named arguments), ...
- Casts and type conversions are `<operator>.cast`; `new C(..)` is `C.<init>`; `new T[](n)` is
  `<operator>.alloc`.
- `(a, b) = f()` is lowered to `tmp = f(); a = tmp[0]; b = tmp[1]` so that each target is a
  definition for the data-flow engine.
- Yul: instructions are `<yul>.<name>` calls, `let` bindings are locals, Yul functions are nested
  methods.
- Calls to functions of base contracts and to libraries by name are resolved after AST creation
  (`InheritedCallResolutionPass`); state variables of bases declared in the same file are resolved.

Known gaps: `using L for T` member calls stay dynamic and unresolved; state variables inherited from
contracts in other files are plain identifiers; `super.f()` resolves from the first base; no type
inference beyond declared types and literals.

## License

Apache-2.0.
