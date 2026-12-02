# Type stubs

A frontend can only resolve a call if it knows the type of the receiver, and it can only know that
if it has seen the declaration. For a language whose standard library is not part of the analysed
sources, that means it cannot resolve anything that goes through it:

```go
r.URL.Query().Get("q")   // net/http.Request -> *net/url.URL -> net/url.Values -> string
```

`gosrc2cpg` writes `time.Now.<ReturnType>.<unknown>.Add` for the second link of a chain like this —
the receiver expression spliced in where a type belongs. On oauth2-proxy that is 18.4% of all calls,
and **every one of them runs through the standard library**: not one was a chain the project's own
declarations could have typed. Inferring harder cannot close that gap, because the information is
not in the graph. Supplying it can.

This is the same hole Java would have without the JDK, and the same answer every other analyser
reaches: type stubs. Python has typeshed, TypeScript has `.d.ts`, Java has the JDK on the classpath.

## The files

`<language>.types`, one declaration per line:

```
time.Now	time.Time
os.CreateTemp	*os.File,error
net/http.Request.URL	*net/url.URL
net/url.URL.Query	net/url.Values
testing.T.Fatal		testing.common
```

The name is spelled the way the frontend spells it, so a lookup is a string match. The second field
is what the name yields: a function or method yields its results, a field or package-level variable
yields its own type, and an empty field means it yields nothing. A name with no results is still
worth a line — the resolver asks "does this type have a member of this name?", and a void method
answers that as well as any other.

The third field, usually empty, is **where the body actually is**. A type's method set can be larger
than what it declares: Go promotes the methods of an embedded field, so `Fatal` is in `*testing.T`'s
method set but written on the unexported `testing.common`. A frontend that names the call after the
receiver's own type names a method no type has, leaves it as a body-less stub, and reports it as
resolved — and anything flowing through a promoted method becomes invisible. This field is what lets
the call be pointed at the code instead.

## Generating them

Hand-written stubs rot and are never complete. These are generated from the toolchain:

```sh
cd types/gen/go && go run . > ../../golang.types
```

The Go generator loads `std` through `golang.org/x/tools/go/packages` and walks each package's
scope: exported functions, exported package-level variables and constants, exported struct fields,
and the full method set of every exported type and of a pointer to it. `types.NewMethodSet` is what
makes promoted methods appear, so `testing.T.Fatal` is present even though it is declared on the
unexported `testing.common`.

17431 lines for the Go standard library. Regenerate after a toolchain upgrade; the diff is readable.

## How they are used

Three passes in `overlays/` read the table, and none of them guesses:

- **`TypeStubResolution`** types a receiver the frontend could not. A call is resolved only when
  exactly one of the receiver's candidate types has a member of that name, which is also what
  disambiguates a multi-value return — `file, err := os.CreateTemp(...)` gives both names the same
  unknown type, and `file.Name()` resolves because `error` has no `Name`.
- **`ImportScopeResolution`** decides which package a bare name came from, against the imports of the
  file it is in. That covers a dot-import, and an import whose local name the frontend guessed from
  the path rather than from the package clause.
- **`MethodSetResolution`** moves a call from the type that has a method to the type that declares
  it, using the third field.

Each of them only fills in what the frontend left open, and each tags what it changed
(`CALL_RESOLVED_BY_TYPE_STUB`, `CALL_RESOLVED_BY_IMPORT_SCOPE`, `CALL_RESOLVED_BY_METHOD_SET`), so a
query can tell them from a frontend resolution and `bench/callgraph` can score them.

What that discipline is worth is measurable. The dot-import rule, written first without it, fired on
any call the project did not declare — which is every correctly resolved library call — and moved
testify's `assert.Equal` onto `gomega.Equal`. The benchmark's `conflict` count caught it.
