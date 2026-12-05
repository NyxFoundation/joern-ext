# How calls get resolved, and what was tried

A taint result is only as good as the call graph under it. A call resolved to the wrong definition
produces a confident wrong answer; a call not resolved at all produces silence. Neither shows up in
a findings count, so this project measures the graph directly against one a compiler produced —
[`bench/callgraph/`](../bench/callgraph/README.md) — and every method below was accepted or rejected
on that measurement rather than on how reasonable it sounded.

The rejected ones are here too. Two of them are the standard answer to the problem they address, and
measuring them first is the only reason they are not in the tool.

## The ground the work stands on

- Yamaguchi, Golde, Arp, Rieck. **Modeling and Discovering Vulnerabilities with Code Property
  Graphs.** IEEE S&P 2014. [doi:10.1109/SP.2014.44](https://doi.org/10.1109/SP.2014.44) — the CPG
  itself: AST, CFG and PDG in one graph, which is what [Joern](https://joern.io) builds and what
  this project extends.
- Aho, Lam, Sethi, Ullman. **Compilers: Principles, Techniques, and Tools**, 2nd ed., 2006 — chapters
  2 and 7 for scope and symbol-table construction, which is where several of the fixes below live.
- Livshits et al. **In defense of soundiness: a manifesto.** CACM 58(2), 2015.
  [doi:10.1145/2644805](https://doi.org/10.1145/2644805) — the honest frame for a tool like this one.
  Every analysis here is deliberately unsound somewhere; the discipline is to know where, and to
  prefer an admitted unknown over a confident guess.

## The discipline every adopted method follows

Four rules, and the measurements that produced them:

1. **Only fill what the frontend left open.** Never replace a type or a resolution it produced.
   Joern's own `XTypeRecovery` does not follow this, and on the OWASP Benchmark it produced **no**
   exactly-correct edges and 1237 wrong ones.
2. **Derive from a declaration, never from a name coincidence.** `NameBasedCallLinker` broke this
   once and moved 619 calls off `HttpServletRequest.getSession` onto a project `HibernateUtil.getSession`.
3. **Require a unique answer.** Where two candidates fit, change nothing. This is what lets a
   multi-value return be disambiguated without guessing: `file, err := os.CreateTemp(...)` gives both
   names the same unknown type, and `file.Name()` resolves because `error` has no `Name`.
4. **Tag what you changed.** `CALL_RESOLVED_BY_TYPE_STUB`, `CALL_RESOLVED_BY_IMPORT_SCOPE`,
   `CALL_RESOLVED_BY_METHOD_SET`, `CALL_LINKED_BY_NAME`, so a query can exclude them and the
   benchmark can score them.

## Adopted

### Type stubs for a standard library — `types/`

**What.** A table of declarations the frontend never sees, generated out of the toolchain, used to
type a receiver and so resolve the next link of a chain. See [`types/README.md`](../types/README.md).

**Why.** A frontend resolves a call from the receiver's type and knows that type only from a
declaration. Nothing in the analysed sources declares `net/http.Request`, so `r.URL.Query().Get("q")`
loses everything after the first link.

**Prior art.** The same answer every analyser reaches:
[typeshed](https://github.com/python/typeshed) for Python,
[DefinitelyTyped](https://github.com/DefinitelyTyped/DefinitelyTyped) for TypeScript, and for Java
the JDK on the classpath — which is exactly why `javasrc2cpg` needed no equivalent.

**Measured.** Go: untyped calls 18.4% → 14.0% from the standard library alone, → 9.7% with the
dependency closure. No new disagreement with the compiler.

### Scope-based name resolution — `ImportScopeResolution`

**What.** Decide which package a bare name belongs to from the imports of the file it is in: a
dot-import puts another package's exported names into this file's scope, and a package's name comes
from its `package` clause rather than from its path.

**Prior art.** Dragon Book ch. 2.7 (symbol tables and scope);
[Go spec, Declarations and scope](https://go.dev/ref/spec#Declarations_and_scope) and
[Import declarations](https://go.dev/ref/spec#Import_declarations).

**Measured.** 4511 calls on oauth2-proxy were attributed to the importing package — a function it
does not have, reported as resolved. Fixing it moved conflicts with the compiler 5.0% → 2.8%.

**And a warning.** The first version fired on *any* call the project did not declare, which is every
correctly resolved library call: testify's `assert.Equal` was moved onto `gomega.Equal` in any file
that dot-imported gomega. The benchmark's conflict count caught it. Rule 1 exists because of this.

### Method-set lookup through the type hierarchy — `MethodSetResolution`

**What.** Point a call at the type that *declares* a method, not the type that merely *has* it.

**Prior art.** Class Hierarchy Analysis — Dean, Grove, Chambers, **Optimization of Object-Oriented
Programs Using Static Class Hierarchy Analysis**, ECOOP 1995 — with Go's embedding standing where
inheritance usually does ([Go spec, Struct types](https://go.dev/ref/spec#Struct_types), promoted
methods).

**Measured.** `p.Data()` on a `*BitbucketProvider` that embeds `*ProviderData` was named
`BitbucketProvider.Data`, a method no type has, left as a body-less stub while the real body sat
unreached in the same graph. Conflicts 2.8% → 0.5%, calls reaching a real body 2956 → 3105.

The hierarchy in the CPG answers the same question without any table, and that is where it pays
best. `csharpsrc2cpg` names a call after the type it was made *on* rather than the type that
*declares* the method, so `this.WriteTokenInternal(t)` inside `BsonBinaryWriter` points at
`BsonBinaryWriter.WriteTokenInternal` — a method no type has — while `JsonWriter` holds the body.
On Newtonsoft.Json that was **2896 of 7780 calls**; pointing them at the closest declaration in the
chain took calls reaching a real body from 2175 to 5031, and the resolution ratio from 0.28 to 0.65.
Nothing moved in Go, Solidity, TypeScript, Java or C, which is the expected shape: a rule that only
fires where a name has no body behind it cannot disturb a graph that has one.

The same lookup, asked the other way round, catches a frontend that resolved by name against its own
record of the receiver: `jssrc2cpg` sent `this._addCheck(..)` inside `ZodString` to
`ZodDate._addCheck` while typing `this` as `ZodString` on the same call. A callee that contradicts
the receiver's type is not a resolution to respect, and re-pointing it took TypeScript's conflicts
from 7.1% to 1.0%. Finding it also turned up that the lookup had never worked for JavaScript at all
— the method table was keyed on `AST_PARENT_FULL_NAME`, which that frontend leaves empty.

### Name resolution against the type namespace

**What.** `ZodOptional.create(..)` — the receiver is not a value *of* a type, it *is* the type, and a
frontend gives such an identifier no type because there is none to give. Every project type of that
name becomes a candidate receiver, narrowed by which of them declares the method being called.

**Prior art.** Dragon Book ch. 2.7 again: a name is looked up in the namespace its use implies, and
a call's receiver position admits both values and types in every language that has static methods.

**Measured.** TypeScript on zod: 29 calls that read `<unknownFullName>`. The narrowing matters —
zod declares both a class `ZodOptional` and an enum member of the same name, and only one of them
has a `create`.

### Recovering what a lowering dropped — Ruby constructors

**What.** `rubysrc2cpg` lowers `X.new(..)` to a temporary plus an `initialize` call, and the
`<operator>.alloc` it writes in between has no type, no children, and no dynamic type hint: the
class survives only in the call's `code`. Every such call then resolves to `__core.Array.initialize`
— right for an array literal, wrong for a constructor, and 305 of them in one subtree of discourse.

**Why this one reads the source text.** Every other rule here derives from a declaration, because a
name match is how a graph gains a confident wrong answer. This one reads a constant out of the
call's own `code`, which is the source as written rather than a name that merely looks similar —
and what it finds is then *checked* against the declarations: the constant must pick out exactly one
type the project declares, and that type must have a constructor. The ambiguity rule is the usual
one, with the usual exception for inheritance: two classes of that name is an ambiguity to leave
alone, while a constructor inherited along the chain resolves to the closest declaration, as
everywhere else.

**Measured.** It fires only for classes declared inside the analysed tree, which is the honest
limit: `Discourse::InvalidParameters.new(..)` stays unresolved because that class is not there to
resolve to.

### Overload resolution by argument type — `SolidityScope.lookupCallable`

**What.** Keep the candidates of the right arity, discard those an argument type rules out, prefer
the one the known argument types match best, and fall back to the first when nothing is known.

**Prior art.** The applicable-candidates-then-best-match shape is common to
[JLS 15.12](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.12), C++
`[over.match]`, and
[Solidity's own rule](https://docs.soliditylang.org/en/latest/contracts.html#function-overloading).

A third place makes the same choice, and it is the one the frontend already made: a call whose
*chosen* overload an argument type rules out, where another overload of the same name fits and
exactly one does. The frontend wrote down both the argument's type and the method it picked, and
they disagree — `CalculateSize(token)` bound to the `int` overload with a `BsonToken` in hand.

**Measured.** OpenZeppelin's `EnumerableMap` overloads `set` on nothing but its first parameter, and
the overload for one container calls the overload for another. Choosing by arity took the function
doing the calling — a recursion the program does not have, and the real edge lost. Conflicts with
`solc` fell 335 → 20 once the same choice was made everywhere it is made: in the frontend's scope
lookup, in `InheritedCallResolutionPass` for a `using L for T` call into another file, and in
`NameBasedCallLinker` for whatever is left. Each falls back to its previous order when the argument
types do not decide, so nothing that resolved before stopped resolving.

### Two-pass symbol-table construction — `solidity2cpg`

**What.** Register a contract's types before building any signature that could name one.

**Why.** Solidity makes a contract's declarations visible throughout it whatever order they are
written in, so a one-pass walk gives a nested type two names: `Bytes32ToAddressMap` in a signature
built early, `EnumerableMap.Bytes32ToAddressMap` on the method node built later. A call resolved
through the signature then names a method no node has.

**Measured.** Calls reaching a real body 0.941 → 0.992; invented callees 223 → 5.

### Classpath intake — `--classpath`

**What.** Point a JVM frontend at jars that already exist. Distinct from `--with-dependencies`,
which runs the project's build tool.

**Measured.** OWASP Benchmark: exactly-correct edges 48.6% → 96.5%, untyped 23.1% → 0%. On Kotlin
the same option was doing nothing while reporting that it was — `kotlin2cpg` walks a classpath entry
as a directory and ignores one that names a file — and passing directories instead took unresolved
calls from 4845 of 7288 to 4, and type recovery from 0.63 to 0.99. A frontend has no way to say the
classpath it was handed was useless, so only the measurement could find that.

## Tried, measured, rejected

### Monotone type propagation over the graph

**What it would be.** A fixpoint over the CPG assigning each expression the type its declaration
implies: the type of `e.f(args)` is the declared return type of the resolved `f`, iterated to a
fixpoint over a flat lattice of finite height, so termination is free.

**Prior art.** Kildall, **A unified approach to global program optimization**, POPL 1973
([doi:10.1145/512927.512945](https://doi.org/10.1145/512927.512945)); Cousot & Cousot, **Abstract
interpretation**, POPL 1977 ([doi:10.1145/512950.512973](https://doi.org/10.1145/512950.512973));
Pierce & Turner, **Local type inference**, TOPLAS 2000.

**Why not.** Measured before it was written. Of the 1801 untyped calls on oauth2-proxy, **zero** had
a receiver that was a call to a project method with a known return type — every one of them runs
through a library. The pass would have been sound, principled, and worth nothing, because the
declarations it propagates are not in the graph. Supplying them (type stubs, above) is what the
measurement pointed at instead.

It is worth keeping on the list: on a codebase whose chains stay inside the project, the ceiling
would be different, and the first thing to do is measure that ceiling again.

### Name-based call linking on a statically typed language

**What.** Link an unresolved call to the one project method of that name.

**Why not.** Right for a language where most calls are unresolvable in principle; wrong where an
unresolved call means a missing jar. On Java it produced **zero** exactly-correct edges and 1334
wrong ones. Now off by default for JVM languages, on elsewhere, and `--name-linking` forces it.

### The frontend's own type recovery on a statically typed language

**Why not.** Same measurement, same shape: +1836 class-correct edges, +1237 wrong, +0 exact. Off by
default for the same languages; `--type-recovery` forces it.

## Considered, not attempted

- **Points-to analysis.** Andersen (inclusion-based, PhD thesis, 1994) and Steensgaard
  (unification-based, **Points-to analysis in almost linear time**, POPL 1996) are the standard way
  to resolve a call through a value rather than a declaration. Not attempted because the measured
  gap is not there yet: after the methods above, the languages measured disagree with the compiler
  on 0–4.4% of edges, and almost none of the remainder is a pointer question. Worth revisiting when
  it is.
- **Rapid Type Analysis and Variable Type Analysis.** Bacon & Sweeney, **Fast static analysis of C++
  virtual function calls**, OOPSLA 1996; Sundaresan et al., **Practical virtual method call
  resolution for Java**, OOPSLA 2000. Both narrow CHA using what the program instantiates. The
  comparison here is against a compiler's *static* resolution, where CHA-level lookup is already
  exact; these would matter for a whole-program reachability claim, which this tool does not make.
- **Declarative whole-program analysis in Datalog.** Bravenboer & Smaragdakis, **Strictly declarative
  specification of sophisticated points-to analyses** (Doop), OOPSLA 2009. A different architecture
  rather than a method to add; noted because it is where the precision ceiling of this kind of work
  actually is.
- **IFDS/IDE for the taint engine.** Reps, Horwitz, Sagiv, **Precise interprocedural dataflow
  analysis via graph reachability**, POPL 1995
  ([doi:10.1145/199448.199462](https://doi.org/10.1145/199448.199462)). Joern's data-flow engine is
  its own; this project supplies it with semantics and a better graph rather than replacing it.

## Two measurements, neither replacing the other

`bench/callgraph` asks whether a name is right. `stats.json`'s `callsInventedCallee` asks whether
the name leads anywhere — is there a body behind what the frontend wrote? A frontend can pass the
first and fail the second, and C# is the case that showed it: 2896 of Newtonsoft.Json's 7780 calls
pointed at a method no type has, while the graph comparison barely moved, because the hierarchy
normalisation written for Java's `Object.getClass` excuses exactly that shape — both sides name the
same method, at different levels of the chain.

The normalisation is still right for Java, where both names are correct views of the same call. It
is wrong to read it as "nothing is broken", which is why the second measurement exists and why it
needs no oracle: it is a question the graph can answer about itself.

## Does any of it reach the findings?

The graph is measured because findings are computed from it, which is only an argument until the
findings move. They did. After the call-graph work, re-running the recall corpus
([`bench/recall/`](../bench/recall/README.md)) on the six repositories it can finish took **12 of 20
advisories to 16 of 20**, with no change to the models, the semantics or the queries:

- **zulip** 5 → 7. The fix was the method table being keyed on `AST_PARENT_FULL_NAME`, which
  `pysrc2cpg` leaves empty — so a receiver's type had never decided a call in Python either. It was
  found while chasing a *TypeScript* misresolution.
- **Ghost** 0 → 2, one of them a case that had been timing out.

Solidity's SmartBugs recall is unchanged at 0.73 across the same period, and the OWASP Benchmark
numbers for Java were measured before and after the defaults changed. "Nothing moved" is the
expected result for a graph fix in a language whose graph was already right, and it is worth
recording as much as the movement.

## How the measuring is done

Comparing against a compiler is differential testing — McKeeman, **Differential Testing for
Software**, Digital Technical Journal, 1998 — with the compiler as the reference implementation.
The deterministic side per language:

| Language | Oracle |
| --- | --- |
| Java, Kotlin | `javac` bytecode, read back as a CPG |
| C | `clang -O0 -S -emit-llvm` |
| Rust | `rustc --emit=llvm-ir`, legacy symbol mangling demangled |
| Go | [`golang.org/x/tools/cmd/callgraph`](https://pkg.go.dev/golang.org/x/tools/cmd/callgraph) `-algo=static` |
| Solidity | `solc --combined-json ast`, resolved through `referencedDeclaration` |

**The compiler is not a clean oracle**, and the comparison says so: it emits the program after
constant folding and dead-code elimination, so a branch behind a `static final boolean` is simply
absent from its graph, and the source graph is the more complete of the two. Those are reported
separately rather than scored as errors.

Findings themselves are scored against labelled corpora:
[OWASP Benchmark](https://owasp.org/www-project-benchmark/) (Java),
[Juliet](https://samate.nist.gov/SARD/test-suites) (C),
[SmartBugs Curated](https://github.com/smartbugs/smartbugs) — Durieux, Ferreira, Abreu, Cruz,
**Empirical Review of Automated Analysis Tools on 47,587 Ethereum Smart Contracts**, ICSE 2020 —
and bug-fix commits for recall. See [`bench/README.md`](../bench/README.md).
