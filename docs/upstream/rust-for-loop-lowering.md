# rust2cpg: the calls a `for` loop is lowered to are left unresolved

- **Component**: `rust2cpg`
- **Affects**: Joern 4.0.695
- **Severity**: call-resolution loss proportional to how many loops a crate has, and a break in any
- **Filed**: [joernio/joern#6596](https://github.com/joernio/joern/issues/6596)
  data-flow query that follows a value into a loop body.

## What happens

rust2cpg lowers `for x in v { ... }` into a `WHILE` with two synthetic assignments:

```
<tmp>0 = v.into_iter()
x      = <tmp>0.next()
```

Both synthetic calls get `<unresolvedNamespace>::into_iter` and `<unresolvedNamespace>::next` as
their method full name, even though the receiver's type is known at the point the lowering runs, and
even though ordinary calls in the same function do resolve.

## Reproduction

```rust
fn main() {
    let v = vec![1, 2, 3];
    for x in v {
        println!("{}", x);
    }
}
```

```console
$ rust2cpg -o out.bin .
$ joern> cpg.call.map(c => c.name -> c.methodFullName).l.distinct
```

Observed on 4.0.695:

```
<operator>.assignment  ->  <operator>.assignment               [let v = vec![1, 2, 3];]
new_uninit             ->  alloc::boxed::Box<T, alloc::alloc::Global>::new_uninit
<operator>.assignment  ->  <operator>.assignment               [<tmp>0 = v.into_iter()]
into_iter              ->  <unresolvedNamespace>::into_iter    [v.into_iter()]
<operator>.assignment  ->  <operator>.assignment               [x = <tmp>0.next()]
next                   ->  <unresolvedNamespace>::next         [<tmp>0.next()]
_print                 ->  std::io::stdio::_print
```

The contrast is the point: `Box::new_uninit` and `std::io::stdio::_print` resolve in the same
function, so the namespace machinery works. Only the two calls the lowering invented do not.

## Measured impact

On `rustlings` (2af9e89), `into_iter -> <unresolvedNamespace>::into_iter` is the single largest group
of unresolved calls, 22 occurrences, and overall call resolution is 0.19 against a named-callee ratio
of 0.99 — nearly every call has a name, and very few have a resolved callee.

## Suggested fix

Give the lowered calls the receiver's type: `<v's type>::into_iter` and the iterator type's `next`.
Where the iterator type is not known, `IntoIterator::into_iter` and `Iterator::next` would still be
better than `<unresolvedNamespace>`, because a semantics entry or a query can then match them.
