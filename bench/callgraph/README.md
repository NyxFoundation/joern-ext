# Call-graph correctness

Every other benchmark here scores findings. This one scores the **graph**, which is what findings
are computed from. A call resolved to the wrong definition produces a confident wrong answer; a call
not resolved at all produces silence. Neither shows up in a findings count, so neither was visible
until this benchmark existed.

The question it answers: **does analysing source heuristically produce the same call graph as
compiling it?** The deterministic side is a CPG built from bytecode, where the compiler has already
resolved every call. The heuristic side is the same program analysed from source.

## Running it

```sh
# deterministic side: compile, then read the classes
mvn -q compile
joern-ext run -i target/classes --language JAVA --no-dataflow -o bc

# heuristic side: read the sources, with the dependency jars available for type resolution
mvn -q dependency:build-classpath -Dmdep.outputFile=cp.txt
mkdir jars && for j in $(tr ':' '\n' < cp.txt); do ln -sf "$j" jars/; done
joern-ext run -i src/main/java --language JAVASRC --no-dataflow --classpath jars -o src

joern --script bench/callgraph/extract.sc --param path=bc/cpg.bin  --param out=cg-bc.tsv
joern --script bench/callgraph/extract.sc --param path=src/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-bc.tsv \
  --universal-supertype java.lang.Object
```

`extract.sc` writes `caller <TAB> calleeMethodFullName` plus a `.types` sidecar of inheritance
edges. The callee is the **resolved target**, not the call's name: comparing names cannot tell a
correct resolution from a lucky one, and resolution is the whole question.

## What is measured

Resolution is not all-or-nothing, so the score is not either.

| bucket | meaning |
|---|---|
| `exact` | the full name matches the compiler's, overload included |
| `method` | the class and method match, the signature does not — enough for reachability, not for dispatch |
| `conflict` | the compiler resolved this call to a **different** definition. The damaging bucket: nothing downstream can tell it from `exact` |
| `extra` | an edge the compiler's graph has no counterpart for |
| `untyped` | no receiver type at all, so there is nothing to agree or disagree with |

`conflict` and `extra` are separated because **the compiler is not a clean oracle.** It emits the
program after constant folding and dead-code elimination, so a branch guarded by a `static final
boolean` is simply absent from its graph. On the OWASP Benchmark that accounts for 572 of the 616
`extra` edges — calls inside `if (DatabaseHelper.hideSQLErrors)`, where the source graph is the more
complete of the two. Scoring those as errors would penalise the heuristic for being right.

Three differences are shape rather than substance and are normalised away, each by a named rule:

- **desugaring** — string concatenation becomes `StringBuilder.append`/`toString` or an
  invokedynamic; try-with-resources adds `addSuppressed`. Dropped from both sides.
- **implicit `super()`** — javac writes one into every constructor; the source never had it.
  Recognised through the inheritance sidecar, so an explicit `super(x)` still counts.
- **declaration site vs receiver type** — the compiler attributes `x.getClass()` to
  `java.lang.Object` where it is declared, the source to the static type of `x`. Matched through the
  hierarchy. Frontends record inheritance only as far as the sources they were given, so the root of
  the hierarchy has to be named: `--universal-supertype java.lang.Object`.

Each rule is written down rather than folded quietly into the totals. A difference excused without
being named is how a benchmark starts flattering the tool it measures.

## Results

OWASP Benchmark 1.2, 2766 files / 284k LOC, against 4541 javac-compiled classes.

| configuration | exact | method | conflict/wrong | untyped | agreement |
|---|---|---|---|---|---|
| name linking + type recovery, no classpath | 47.5% | 27.3% | 7.0% | 18.2% | 0.925 |
| neither, no classpath | 48.6% | 26.0% | 2.3% | 23.1% | 0.970 |
| **neither, `--classpath`** | **96.5%** | **2.5%** | **0** | **0%** | **0.990** |

Read together: **given the type information, heuristic source analysis reproduces the compiler's
call graph.** Zero misresolutions in 64,360 edges: every remaining difference is a call the compiler
does not have (`extra`, mostly its own dead-code elimination) or one it names one level further up
the hierarchy (`method`). Without that type information it reproduces about three quarters of it —
and the gap is not something inference can close, which is what the first two rows cost.

### What this benchmark changed in the tool

The first run was the measurement that justified the third row existing at all.

- **`--classpath` was added.** Pointing the frontend at jars that already exist is not the same
  thing as `--with-dependencies`, which runs the project's build tool; this reads jars and nothing
  else. It took `exact` from 48.6% to 96.5% and `untyped` from 23.1% to zero.
- **Name-based call linking is now off by default for JVM languages.** On Java it produced **zero**
  exactly-correct edges and 1334 wrong ones: it was converting honest unknowns into confident
  mistakes. It stays on for the dynamic languages it was designed for, where most calls are
  unresolvable in principle. `--name-linking` forces it on.
- **The frontend's type-recovery post-processing is off for the same languages**, for the same
  reason measured the same way: +1836 class-correct, +1237 wrong, +0 exact. `--type-recovery`
  forces it on.
- **A resolved type is no longer overwritten by a name match.** `NameBasedCallLinker` treated
  `HttpServletRequest.getSession:<unresolvedSignature>(0)` as unresolved because the *signature* was
  unknown, and relinked 619 calls onto a project `HibernateUtil.getSession`. A frontend that named
  the declaring type has resolved the call; only the overload is open.

## Go

`golang.org/x/tools/cmd/callgraph` builds the deterministic side from type-checked SSA.

```sh
go run golang.org/x/tools/cmd/callgraph@latest -algo=static -test \
  -format='{{.Caller}}\t{{.Callee}}' ./... \
  | bench/callgraph/from-go-callgraph.py --module github.com/you/yourmod > cg-go.tsv

joern-ext run -i . --language GOLANG --no-dataflow --exclude-regex '(^|/)vendor/' -o src
joern --script bench/callgraph/extract.sc --param path=src/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-go.tsv \
  --only-caller '^(main\.|github\.com/you/yourmod)' \
  --ignore '<lambda>' --ignore '\$[0-9]+' --ignore '(^|\.)init(#[0-9]+)?$' --ignore '\.<init>$' \
  --ignore '^(len|cap|append|make|new|copy|delete|panic|recover|print|println|close|min|max|complex|real|imag)$'
```

`-algo=static` is the conservative choice: it contains only calls a compiler resolved statically, so
everything in it should be in ours, and interface dispatch — which it omits and the source graph
has — lands in `extra` rather than being scored as a disagreement. The `--ignore` patterns cover
what the two sides name so differently that no mapping exists (closures are `<lambda>2` to one and
`$1` to the other), what only the compiler has (package `init`), and what only the source has (Go
builtins and composite literals, which are calls in the CPG and nothing in SSA).

oauth2-proxy, 238 files:

| | exact | conflict | extra | untyped | agreement | coverage |
|---|---|---|---|---|---|---|
| as measured first | 66.7% | 5.0% | 9.8% | **18.4%** | 0.818 | 0.756 |
| standard-library stubs | 70.8% | 5.0% | 10.2% | 14.0% | 0.823 | 0.801 |
| + `--types` for the dependency closure | 72.9% | 5.1% | 12.4% | 9.7% | 0.807 | 0.823 |
| + import scope | 75.9% | 2.8% | 12.4% | 9.0% | 0.833 | 0.857 |
| + method sets | **78.1%** | **0.5%** | 12.4% | 9.0% | **0.858** | **0.883** |

Go ends where the other three languages already were: it no longer resolves calls to the wrong
definition. Calls that reach a real body went from 2956 to 3105 along the way, which is the part
that decides whether taint flows.

`extra` grew with the stubs because `-algo=static` has no dynamic dispatch, and most of what they
newly resolve is a method on an interface — including oauth2-proxy's own fluent `requests.Builder`,
whose signatures `gosrc2cpg` does not record but whose declarations the generator reads straight
from the source. That is a limit of the oracle, not of the graph.

One step was a regression and the benchmark caught it. The dot-import rule first fired on any call
the project did not declare, which is every correctly resolved library call: `assert.Equal` from
testify was moved onto `gomega.Equal` in any file that dot-imported gomega. `conflict` went up, and
the rule now only touches a call the frontend attributed to the importing package itself, or to no
package at all. See `types/README.md`.

Three defects, all upstream in `gosrc2cpg`, none of which any findings count or resolution ratio
would have shown:

- **Chained calls and field accesses have no type.** The frontend splices the receiver expression
  into the full name instead: `time.Now.<ReturnType>.<unknown>.Add`,
  `encoding/base64.RawURLEncoding.<FieldAccess>.<unknown>.DecodeString`. That is the whole 18.4%,
  and it is the same failure shape javasrc2cpg writes as `<operator>.alloc.<init>.setPath`.
  **Not one of those chains could have been typed from the project's own declarations** — every one
  runs through a library — so this is answered by supplying declarations, not by inferring harder.
- **Methods promoted from an embedded struct are named after the wrong type.** `p.Data()` on a
  `*BitbucketProvider` that embeds `*ProviderData` becomes `BitbucketProvider.Data`, an external
  stub with no body, while the real method sits in the CPG unreached. Taint through a promoted
  method is invisible, and Go code embeds constantly — the standard library included, where every
  `testing.T.Fatal` is really `testing.common.Fatal`. Answered by `MethodSetResolution`.
- **A dot-imported package is attributed to the importing one.** `. "github.com/onsi/gomega"` makes
  `Expect(x)` read as a function of the local package. Answered by `ImportScopeResolution`, which
  also fixes an import whose local name the frontend guessed from the path: Go takes a package's
  name from its `package` clause, so `github.com/golang-jwt/jwt/v5` is `jwt` and not `v5`.

### A resolution ratio cannot see any of this

`gosrc2cpg` never writes `<unresolvedNamespace>`; it invents a plausible name instead. So
oauth2-proxy reported `callsUnresolved: 0` and `callNamedRatio: 1.0` while 4984 calls pointed at
methods that do not exist. `stats.json` now also carries **`callsInventedCallee`** — a callee named
on a type the project declares, which that type does not have, left as a body-less stub, where the
project does have a body of that name to reach. It is 415 on oauth2-proxy and 0 on the OWASP
Benchmark with `--classpath`, which is what the comparison says too.

The same rule catches Java: `BenchmarkTest00003.getClass` names a method on the test class rather
than on `java.lang.Object` where it is declared. Nothing is lost there, because the real target has
no body either — which is why the count requires a reachable body to exist.

## C

`clang -O0` is the deterministic side. At `-O0` nothing is inlined, so every call the source wrote is
still a call and the only transformation that has happened is the one that matters here: the
preprocessor has run.

```sh
for f in *.c; do clang -O0 -g0 -S -emit-llvm -I. -o ll/${f%.c}.ll "$f"; done
bench/callgraph/from-llvm-ir.py ll/*.ll > cg-c.tsv

joern-ext run -i . --language NEWC --no-dataflow -o src
joern --script bench/callgraph/extract.sc --param path=src/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-c.tsv \
  --classify 'macro=^[^:]*\.[ch]:'
```

zlib, 15 translation units:

| exact | conflict | extra | macro | agreement | coverage |
|---|---|---|---|---|---|
| 35.6% | 0 | 1.1% | **63.3%** | 0.970 | 0.944 |

Of the calls that are calls, the graph is right: no misresolution anywhere, and it has 94% of what
the compiler has. The 1.1% left over is code behind an `#ifdef` the two sides resolved differently
(ARM intrinsics, mostly), which is the same cause as everything else here.

**Two thirds of what the CPG calls a call is a macro reference.** `c2cpg` does not preprocess, so
`Z_OK` becomes a call to `zlib.h:Z_OK:int(0)` and every macro "method" is a body-less external stub.

That reads like a hole and is not one. The expansion is in the AST underneath the macro call, so the
code a macro hides is analysed like any other: a sink inside `RUN(cmd)` is tagged, and taint reaches
`system(cmd)` through `COPY(cmd, buf)`. Pinned by a test, because the stub makes it easy to assume
otherwise — an earlier version of this file did. What the bucket measures is a difference in
*naming*, not in reach.

## Rust

`rustc` emits LLVM IR with its legacy symbol mangling, which is Itanium-shaped and carries the fully
qualified path, so the same extractor reads it.

```sh
RUSTC_BOOTSTRAP=1 cargo rustc -- --emit=llvm-ir -C debuginfo=0
bench/callgraph/from-llvm-ir.py --demangle=rust target/debug/deps/<crate>-*.ll > cg-rs.tsv

joern-ext run -i . --language RUST --no-dataflow -o src
joern --script bench/callgraph/extract.sc --param path=src/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-rs.tsv \
  --path-separator '::' --signature-separator '' --erase-generics \
  --only-caller '^mycrate::' --only-callee '^mycrate::' \
  --ignore '<lambda>' --ignore '\{\{closure\}\}' --ignore '::<init>$' \
  --classify 'construction=::[A-Z][A-Za-z0-9_]*$'
```

`--signature-separator ''` is not optional: `:` is Rust's path separator, and leaving the JVM default
in place truncates `fd::output::print_entry` to `fd`.

The comparison is confined to the crate's own functions. Across a crate boundary the compiler writes
the canonical path (`core::str::<impl str>::parse::<f64>`) where the source wrote `str::parse`, and
that difference measures neither side's resolution. Within the crate both spell paths the same way,
once `--erase-generics` removes what monomorphisation changed — the compiler writes `Vec<String>`
where the declaration said `Vec<T, A>`, and elides lifetimes the source wrote.

fd, 23 files:

| exact | conflict | extra | construction | coverage |
|---|---|---|---|---|
| 50.0% | **0** | 14.3% | 35.7% | **0.993** |

The intra-crate call graph is correct: 136 of the compiler's 137 edges, nothing resolved to the
wrong definition. The `construction` bucket is `rust2cpg` modelling `ExitCode::GeneralError` as a
call, which the compiler has no call for; the `extra` ones are calls the compiler dropped as dead or
never instantiated.

## Solidity

`solc` resolves every identifier to the node that declares it and writes the id in
`referencedDeclaration`, so this deterministic side is not an approximation of a call graph: it is
the compiler's own answer to "which function is this".

```sh
solc --base-path . --combined-json ast $(find contracts -name '*.sol' | sort) > ast.json
bench/callgraph/from-solc-ast.py ast.json > cg-sol.tsv

joern-ext run -i contracts --language SOLIDITY --no-dataflow -o src
joern --script bench/callgraph/extract.sc --param path=src/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-sol.tsv \
  --classify 'builtin=^<(builtin|yul)>\.' --ignore-type-qualifiers
```

The converter rebuilds names in `solidity2cpg`'s own shape from the AST's `typeName` nodes, not from
`typeDescriptions`: the latter is canonical (`struct Checkpoints.Trace208 storage pointer`) where a
source frontend writes what the source wrote, and comparing those would measure spelling. `builtin`
collects `require`, `keccak256` and the Yul operators, which are calls in the CPG and no call at all
in an AST of declarations.

OpenZeppelin Contracts v5.1.0, 261 files — and this is the frontend this project owns, so every row
is a fix rather than a finding:

| | exact | conflict | coverage | calls reaching a body |
|---|---|---|---|---|
| as measured first | 46.7% | 335 | 0.853 | 0.941 |
| overload resolution by argument type | 46.7% | 335 | 0.853 | 0.941 |
| + types registered before signatures | 49.8% | 223 | 0.891 | 0.992 |
| + struct fields typed | 51.8% | 157 | 0.898 | 0.993 |
| + the same choice in the two later passes | 54.7% | 50 | 0.945 | 0.993 |
| + type qualifiers normalised in the comparison | **55.6%** | **20** | **0.961** | **0.993** |

Four defects, each the same shape: a name that should have been decided by a declaration was
decided by position instead. The last row is the comparison's, not the tool's — see below.

- **Overloads were chosen by argument count.** `EnumerableMap` overloads `set` on nothing but its
  first parameter, and the overload for one container calls the overload for another. Taking the
  first candidate of the right arity takes the function doing the calling, so the graph gained a
  recursion the program does not have and lost the edge it does. Now the candidates of the right
  arity are narrowed by the argument types that are known, and where none are the first is still
  taken — so nothing that worked before stopped working.
- **A nested type had two names.** Signatures were built while the contract's scope was still being
  assembled, so a parameter read `Bytes32ToAddressMap` where the method node said
  `EnumerableMap.Bytes32ToAddressMap`, and a call resolved through the signature named a method no
  node had. Solidity makes a contract's declarations visible throughout it whatever order they are
  written in, so the types have to be registered before anything that can name one. That one change
  took calls reaching a real body from 0.941 to 0.992.
- **Struct fields had no type.** `map._inner` was `ANY`, which left overload resolution nothing to
  choose by in exactly the case it was needed. The declared member types were in the graph already;
  they are now in the scope too.

- **The same choice was made twice more, later.** A `using L for T` call is emitted unresolved and
  resolved afterwards — by `InheritedCallResolutionPass` for the library and by
  `NameBasedCallLinker` for anything left. Both took the first candidate of the right arity, so
  `_roleMembers[role].add(account)` landed on `EnumerableSet.add(Bytes32Set, bytes32)` with the
  argument types sitting right there on the call, correct and unread. Both now choose by argument
  type and fall back to their old order when the types do not decide.

The first of those four shows nothing on its own line. It needed the next two before it could act —
the types it compares were the ones spelled two ways and the ones missing — which is the argument
for landing a benchmark before the fixes rather than after.

### Two of the remaining differences were the benchmark's fault

Worth recording, because a benchmark that is wrong in the tool's favour is the dangerous kind and
this one was wrong in both directions:

- The converter read a function-type parameter's results from the wrong AST key, so every signature
  mentioning one said `function:void(...)` where the source said `function:bool(...)`. That is a
  *caller* name, so it broke the match for every call inside those functions — 61 edges that were
  never wrong.
- A type declared in a base contract is written unqualified where it is used and canonically by
  solc: `ProposalState` against `IGovernor.ProposalState`. Both name the same type, and the
  frontend is consistent with itself, so `--ignore-type-qualifiers` compares the type names in a
  signature by their last segment. The frontend's name is still the less precise of the two; making
  it canonical needs the inheritance chain across files, which the per-file scope does not have.

## Kotlin

Kotlin compiles to the JVM, so the oracle is the same one Java uses: compile, read the classes back
as a CPG, compare.

```sh
./gradlew compileKotlin
joern-ext run -i build/classes/kotlin/main --language JAVA --no-dataflow -o bc
joern-ext run -i . --language KOTLIN --no-dataflow --classpath ~/.gradle/caches -o src

joern --script bench/callgraph/extract.sc --param path=bc/cpg.bin  --param out=cg-bc.tsv
joern --script bench/callgraph/extract.sc --param path=src/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-bc.tsv \
  --universal-supertype java.lang.Object --file-class-suffix Kt \
  --only-caller '^com\.example\.' --ignore '<lambda>' --ignore '\$\d' \
  --classify 'kotlin-inline=^kotlin\.(let|also|run|apply|with|use|takeIf|takeUnless|require|check|repeat|lazy|to|collections\.|text\.|sequences\.|ranges\.|io\.)'
```

**`--classpath` was doing nothing here, and saying it was.** `kotlin2cpg` treats every classpath
entry as a directory to walk and contributes nothing for an entry that names a file, so the expanded
jar list this tool passed found no jars at all — while the log line said it was resolving against
220 of them. ktlint 1.5.0, before and after passing directories instead:

| | unresolved calls | calls reaching a body | type recovery |
|---|---|---|---|
| as it was | 4845 of 7288 | 0.179 | 0.626 |
| **fixed** | **4** | **0.438** | **0.991** |

Against the bytecode, with the lowering rules above:

| exact | method | conflict | extra | inline | agreement |
|---|---|---|---|---|---|
| 26.9% | 10.4% | 3.8% | 18.1% | 40.8% | 0.630 |

Kotlin needs more normalisation than any other language here, because `kotlinc` lowers more than
`javac` does, and the rules above are not yet all of it:

- **An `inline` function leaves no call.** `let`, `also`, `map`, `require` and the rest of the
  stdlib's operators are spliced into the call site, and so are a project's own inline functions —
  which is most of the remaining `extra`.
- **A top-level declaration lives in a per-file class.** `pkg.children` in the source is
  `pkg.ASTNodeExtensionKt.children` in the bytecode; `--file-class-suffix Kt` is that rule, and it
  alone moves 400 edges out of `conflict`.
- **A lambda becomes a class.** `<lambda>7` against `Rule$visit$1`, with no mapping between them.
- **Every public method gets a null check.** `Intrinsics.checkNotNullParameter`, dropped as
  desugaring.

`coverage` is therefore not yet a meaningful number for Kotlin: the compiler's graph is roughly
three times the size of the source's, and most of the difference is lowering rather than anything
the frontend missed. `conflict` is the number to read, and it is 3.8%.

## TypeScript

TypeScript's own checker is the oracle: for every call it is asked which declaration the callee
resolves to, which is the same answer the compiler uses to type the program.

```sh
npm install typescript
node bench/callgraph/from-tsc.cjs tsconfig.json src > cg-ts.tsv

joern-ext run -i src --language JSSRC --no-dataflow -o out
joern --script bench/callgraph/extract.sc --param path=out/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-ts.tsv \
  --path-separator ':' --signature-separator '' --ignore '<lambda>' \
  --classify 'builtin=^(__ecma\.|Promise\.|JSON\.|Object\.|Math\.|console\.|require$|Symbol\.)'
```

`jssrc2cpg`'s names use `:` between every segment and carry no signature, so both separators have to
be stated; leaving the JVM defaults truncates `types.ts::program:ZodArray:max` to `types.ts`.

zod v3, 22 files:

| | exact | conflict | extra | untyped | builtin | agreement |
|---|---|---|---|---|---|---|
| as measured first | 24.6% | 7.1% | 19.2% | 24.9% | 23.8% | 0.488 |
| the receiver's type consulted | 32.2% | 1.0% | 19.1% | 24.2% | 23.6% | 0.616 |
| **an identifier that names a type** | **32.4%** | **1.0%** | 19.1% | **23.3%** | 24.3% | **0.618** |

**A method call went to whichever class declared that name first.** `this._addCheck(..)` inside
`ZodString` resolved to `ZodDate._addCheck`, with `this` typed `types.ts::program:ZodString` on the
very same call — 37 of them. That is not a resolution to respect, so a callee that contradicts the
frontend's own record of the receiver's type is now re-pointed at the receiver's method.

It was not being consulted at all. `NameBasedCallLinker` indexed methods by `AST_PARENT_FULL_NAME`,
which `jssrc2cpg` leaves empty on every method, so the table was empty for JavaScript and
TypeScript and the receiver could never decide anything. The owner is now taken from the method's
own full name when the AST parent is missing, which is a fix for every frontend that leaves it so.

`ZodOptional.create(..)` was `<unknownFullName>`: the receiver is not a value of a type, it *is* the
type, and the frontend gives such an identifier no type because there is none to give. The project
types of that name are now candidates, narrowed by which of them declares the method — which also
tells a class apart from an enum member sharing its name. `static create = (..) => {}` leaves the
declaration a body-less stub, so the call is named after the stub rather than linked to code; that
is still better than nothing, and it is what `tsc` names it too, once the oracle is taught that a
static property holding a function is a method (it was stopping at the class).

The 23% still untyped is where the gap is now, and most of it is not resolution: `new Error(..)`,
`.toString(16)`, `.test(..)` on built-ins, which would want an ECMAScript stub table the way Go
wanted one for its standard library, and `_iterator_0.next()`, which is `for (… of …)` lowered.

## C#

Roslyn's semantic model is the oracle: for every call it is asked which method the call binds to,
which is the answer the compiler uses to emit the program.

```sh
dotnet run --project bench/callgraph/from-roslyn -- src "$(dotnet --list-sdks | …)/packs/Microsoft.NETCore.App.Ref/<ver>/ref/net8.0" > cg-cs.tsv

joern-ext run -i src --language CSHARPSRC --no-dataflow -o out
joern --script bench/callgraph/extract.sc --param path=out/cpg.bin --param out=cg-src.tsv
bench/callgraph/compare.py --heuristic cg-src.tsv --deterministic cg-cs.tsv \
  --universal-supertype System.Object --ignore-type-qualifiers \
  --classify 'framework=^(?!Newtonsoft\.)'
```

The compilation is built straight from the files and the reference assemblies rather than through
MSBuild: resolving symbols does not need a project system, and not needing one keeps the oracle
runnable wherever the SDK is.

Newtonsoft.Json, 242 files:

| | exact | conflict | extra | framework | agreement | coverage |
|---|---|---|---|---|---|---|
| as measured first | 49.4% | 6.2% | 7.7% | 35.8% | 0.785 | 0.702 |
| inherited calls followed | 50.1% | 5.7% | 7.6% | 35.6% | 0.793 | 0.709 |
| + overloads re-read | **50.3%** | **5.5%** | 7.6% | 35.6% | **0.796** | **0.709** |

**The defect the graph comparison could not see.** `csharpsrc2cpg` names a call after the type it
was made *on* rather than the type that *declares* the method, so `this.WriteTokenInternal(t)`
inside `BsonBinaryWriter` points at `BsonBinaryWriter.WriteTokenInternal` — a method no type has —
while `JsonWriter` holds the body. That is 2896 of 7780 calls, and the table above barely moves for
it, because the hierarchy normalisation added for Java's `Object.getClass` excuses exactly this
shape: both sides name the same method, at different levels.

`stats.json`'s `callsInventedCallee` is what saw it, by asking a different question — *does the name
you wrote have a body behind it?* — and the answer there went 2871 → 15, calls reaching a body 2175
→ 5031, resolution ratio 0.28 → 0.65. The two measurements are complementary and neither replaces
the other: a frontend can name every call correctly and still lead nowhere.

### Three of the differences were the oracle's

Recorded because a benchmark wrong in the tool's favour is the dangerous kind, and this one was
wrong in both directions until each was fixed:

- An instance property accessor counts its receiver as a parameter in the CPG
  (`get_TokenType:JsonToken(JsonReader)`) and not in Roslyn.
- An extension method reaches the semantic model *reduced*, with the receiver removed from its
  parameters; the CPG names the static method it really is. `ReducedFrom` is the way back.
- `int?` is `Nullable<int>` and displays with the question mark; the CPG writes the underlying type.
  That one difference alone accounted for 230 apparent conflicts.

## Where each language stands

| language | deterministic side | exact | conflict | untyped | agreement | coverage |
|---|---|---|---|---|---|---|
| Java, `--classpath` | javac bytecode | 96.5% | 0 | 0% | 0.990 | 0.984 |
| Java, no classpath | javac bytecode | 48.6% | 2.3% | 23.1% | 0.970 | 0.713 |
| C | clang `-O0` IR | 35.6% | 0 | 0% | 0.970 | 0.944 |
| Rust, intra-crate | rustc IR | 50.0% | 0 | 0% | — | 0.993 |
| Go, stubs + scope + method sets | `x/tools` static | 78.1% | 0.5% | 9.0% | 0.858 | 0.883 |
| Go, as first measured | `x/tools` static | 66.7% | 5.0% | 18.4% | 0.818 | 0.756 |
| Solidity | `solc` AST | 55.6% | 0.6% | 0.3% | 0.964 | 0.963 |
| Kotlin, `--classpath` | `kotlinc` bytecode | 26.9% | 3.8% | 0% | 0.630 | see above |
| TypeScript | `tsc` checker | 32.4% | 1.0% | 23.3% | 0.618 | 0.404 |
| C# | Roslyn | 50.3% | 5.5% | 0% | 0.796 | 0.709 |
| Solidity, as first measured | `solc` AST | 46.7% | 9.3% | 0.5% | 0.806 | 0.853 |

Read down the `conflict` column: **no language now resolves a call to the wrong definition at any
meaningful rate.** The work left is not accuracy of resolution, it is **reach**.

Every time reach has improved, the cause has been the same, and it has never been a cleverer
inference:

| language | what was missing | what supplied it | untyped before → after |
|---|---|---|---|
| Java | the JDK and the project's jars | `--classpath` | 23.1% → 0% |
| Go | the standard library | bundled stubs, `types/` | 18.4% → 14.0% |
| Go | the dependency closure | `--types` with generated stubs | 14.0% → 9.7% |
| Go | which package a name came from | `ImportScopeResolution` | 9.7% → 9.0% |

Not one of those was a cleverer inference. The one place inference was the obvious answer — a
monotone type propagation over the graph, which would have been sound and is the textbook move — was
measured before it was written, and of the 1801 untyped Go calls **zero** had a receiver the
project's own declarations could type. It would have been correct and worth nothing.

What is left is where no declaration exists to supply: calls through a value whose type is decided
at run time, and the handful of frontend artefacts that remain (`map|chan.Add`, a call with an empty
name).
