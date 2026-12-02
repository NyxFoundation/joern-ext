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

| exact | method | conflict | extra | untyped | agreement |
|---|---|---|---|---|---|
| 66.7% | 0% | 5.0% | 9.8% | **18.4%** | 0.818 |

Three defects, all upstream in `gosrc2cpg`, none of which any findings count or resolution ratio
would have shown:

- **Chained calls and field accesses have no type.** The frontend splices the receiver expression
  into the full name instead: `time.Now.<ReturnType>.<unknown>.Add`,
  `encoding/base64.RawURLEncoding.<FieldAccess>.<unknown>.DecodeString`. That is the whole 18.4%,
  and it is the same failure shape javasrc2cpg writes as `<operator>.alloc.<init>.setPath`.
- **Methods promoted from an embedded struct are named after the wrong type.** `p.Data()` on a
  `*BitbucketProvider` that embeds `*ProviderData` becomes `BitbucketProvider.Data`, an external
  stub with no body, while the real method sits in the CPG unreached. Taint through a promoted
  method is invisible, and Go code embeds constantly.
- **A dot-imported package is attributed to the importing one.** `. "github.com/onsi/gomega"` makes
  `Expect(x)` read as a function of the local package.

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

## Other languages

The same shape works wherever a compiler will emit a resolved graph — clang for C, MIR for Rust —
and `compare.py` is language-neutral apart from the normalisation rules, which are named inputs
rather than built in. Defaults were only changed for the JVM languages, because those are the ones
a deterministic graph has been measured against.
