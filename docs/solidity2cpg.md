# solidity2cpg

A Joern frontend for Solidity. Joern ships none, and the one that was started upstream in 2022 was
abandoned before Scala 3 and flatgraph.

Parsing uses [`@solidity-parser/parser`](https://github.com/solidity-parser/parser) through the
`solidityastgen` binary from [joern-astgen](https://github.com/NyxFoundation/joern-astgen). That
means **no compiler**: no `solc` version to match against each `pragma`, no build setup, and files
with syntax errors still yield a tree for everything that parsed.

```bash
joern-ext run --in contracts/ --out out/
# or the frontend alone, producing a plain CPG:
solidity2cpg contracts/ -o cpg.bin
```

## How Solidity maps onto the CPG

| Solidity | CPG |
| -------- | --- |
| `contract` / `library` / `interface` / `abstract contract` | `TYPE_DECL`, full name is the contract name; `inheritsFromTypeFullName` lists the bases, so Joern's `TypeHierarchyPass` links them |
| function | `METHOD` named `C.f:<returnType>(<paramTypes>)` |
| constructor, `receive`, `fallback` | `C.<init>`, `C.receive:void()`, `C.fallback:void()` |
| visibility | `MODIFIER` (`PUBLIC`, `PRIVATE`, `INTERNAL`) |
| `payable` / `view` / `pure` / `override` | `ANNOTATION` |
| modifier | a `METHOD`; `function f() onlyOwner` calls `onlyOwner()` at the start of the body |
| event, custom error | method stubs, so `emit E(x)` and `revert Err(x)` resolve to a declaration |
| state variable | `MEMBER`, read and written as `this.x`; initializers go to `<clinit>` |
| `uint public total` | also a generated getter `C.total:uint256()`, which counts as an entry point |
| struct, enum, `type X is Y` | nested `TYPE_DECL`s |
| `using L for T` | member calls become static `L.f(receiver, ...)`; with several libraries bound to one type, the one declaring the member wins |
| `function(A,B) returns (C) f` | type `function:C(A,B)`, so `f(a, b)` carries that signature and returns `C` |
| `IERC20(x).transfer(..)` | resolved against the interface declaration, with a typed signature |
| `super.f()` | resolved along the whole base chain, not just the first base |
| built-ins | `<builtin>.require`, `<builtin>.keccak256`, `<builtin>.abi.encode`, `<builtin>.address.call` (receiver as argument 0, `value`/`gas` as named arguments) |
| casts, `Price.wrap(x)`, `p.unwrap()` | `<operator>.cast` |
| `new C(..)` / `new T[](n)` | `C.<init>` / `<operator>.alloc` |
| `(a, b) = f()` | lowered to `tmp = f(); a = tmp[0]; b = tmp[1]`, so each target is a definition for the data-flow engine |
| inline assembly | `<yul>.<name>` calls, `let` bindings as locals, Yul functions as nested methods |

Calls to base-contract functions and to libraries by name are resolved after AST creation by
`InheritedCallResolutionPass`, which walks the inheritance chain. State variables inherited from a
contract in another file become `this.x` rather than a bare identifier.

## Data-flow semantics

[`semantics/solidity.semantics`](../semantics/solidity.semantics) describes how taint moves through
the built-ins: `keccak256` and `abi.encode*` pass their arguments to the result, `require`/`assert`
propagate nothing, `address.call` carries calldata to the returned tuple, Yul arithmetic passes
through, `sload`/`mload`/`calldataload` return what was stored elsewhere. The runner applies it
automatically for Solidity CPGs.

## Accuracy

Call resolution on pinned corpora, no dependencies checked out:

| Project | Calls | Resolved |
| ------- | ----: | -------: |
| solmate v7 | 484 | 1.00 |
| uniswap-v2-core v1.0.1 | 136 | 0.99 |
| openzeppelin-contracts v5.1.0 | 3708 | 0.94 |
| damn-vulnerable-defi v4.1.0 | 675 | 0.74 |

damn-vulnerable-defi keeps its libraries in Foundry submodules. Check them out and analyse the whole
tree, and its own files reach **0.99**. Unknown nodes are 0 on all four, so no construct went
unlowered. See [`bench/README.md`](../bench/README.md).

## Known gaps

- No type inference beyond declared types and literals. An expression whose type Solidity would
  infer keeps `ANY`.
- `using L for T` only resolves when `L` is declared in the same file. A library imported from
  another file leaves the call unresolved (about 6 calls in OpenZeppelin).
- Overload resolution is by arity, not by argument types.
- Free functions and constants imported from another file resolve by name only.

## Contributing a fix

Tests live next to the frontend and build a CPG from a source string:

```scala
class MyTests extends Solidity2CpgSuite {
  "a contract" should {
    val cpg = code("contract C { function f() public {} }")
    "have a method" in {
      cpg.method.nameExact("f").fullName.l shouldBe List("C.f:void()")
    }
  }
}
```

```bash
sbt solidity2cpg/test
sbt "solidity2cpg/testOnly *MyTests"
```

`stats.json` carries a `topUnresolved` list, which is the fastest way to find what to fix next:

```bash
joern-ext stats --cpg out/cpg.bin | jq '.topUnresolved[:10]'
```
