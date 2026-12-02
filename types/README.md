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
testing.T.Fatal
```

The name is spelled the way the frontend spells it, so a lookup is a string match. What follows the
tab is what the name yields: a function or method yields its results, a field or package-level
variable yields its own type, and nothing after the tab means it yields nothing. A name with no
results is still worth a line — the resolver asks "does this type have a member of this name?", and
a void method answers that as well as any other.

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

See `TypeStubResolution` in `overlays/`. The short version: the table is never used to guess. A call
is resolved only when exactly one of the receiver's candidate types has a member of that name, which
is also what disambiguates a multi-value return — `file, err := os.CreateTemp(...)` gives both names
the same unknown type, and `file.Name()` resolves because `error` has no `Name`.
