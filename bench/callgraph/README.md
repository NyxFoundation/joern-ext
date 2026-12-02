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

## Other languages

Only the JVM languages have a deterministic side today, so only their defaults were changed. The
same shape works wherever a compiler will emit a resolved graph —
`golang.org/x/tools/cmd/callgraph` for Go, clang for C, MIR for Rust — and the comparison script is
language-neutral apart from the normalisation rules, which are named inputs rather than built in.
