#!/usr/bin/env python3
"""Turn solc's resolved AST into the TSV that compare.py reads.

    solc --base-path . --combined-json ast $(find contracts -name '*.sol') > ast.json
    bench/callgraph/from-solc-ast.py ast.json > cg-sol.tsv

solc resolves every identifier to the node that declares it and records the id in
`referencedDeclaration`, so the deterministic side here is not an approximation of a call graph: it
is the compiler's own answer to "which function is this".

Names are rebuilt in `solidity2cpg`'s own shape, `Contract.name:returnType(paramTypes)`, from the
AST's `typeName` nodes rather than from `typeDescriptions`. That matters: `typeDescriptions` is
canonical (`struct Checkpoints.Trace208 storage pointer`) while a source frontend writes what the
source wrote (`Checkpoints.Trace208`), and comparing the two would measure the spelling rather than
the resolution.
"""
from __future__ import annotations

import json, sys

# solc accepts shorthands the frontend expands, the same way
ELEMENTARY = {"uint": "uint256", "int": "int256", "byte": "bytes1", "payable": "address payable"}

CALLABLE = {"FunctionDefinition", "EventDefinition", "ErrorDefinition", "ModifierDefinition"}
NESTED_TYPE = {"StructDefinition", "EnumDefinition", "UserDefinedValueTypeDefinition"}


# id -> the name a nested type is known by, `StorageSlot.Bytes32Slot`. A frontend qualifies a type
# declared inside a contract or library; the source that uses it usually does not, and `typeName`
# alone would give the short form.
QUALIFIED: dict[int, str] = {}


def type_name(node: dict | None) -> str:
    if node is None:
        return "ANY"
    kind = node.get("nodeType")
    if kind == "ElementaryTypeName":
        name = ELEMENTARY.get(node.get("name", "ANY"), node.get("name", "ANY"))
        if name == "address" and node.get("stateMutability") == "payable":
            return "address payable"
        return name
    if kind == "UserDefinedTypeName":
        referenced = node.get("referencedDeclaration")
        if referenced in QUALIFIED:
            return QUALIFIED[referenced]
        return node.get("pathNode", {}).get("name") or node.get("name") or "ANY"
    if kind == "Mapping":
        return f"mapping({type_name(node.get('keyType'))}=>{type_name(node.get('valueType'))})"
    if kind == "ArrayTypeName":
        length = node.get("length")
        return f"{type_name(node.get('baseType'))}[{length.get('value', '') if length else ''}]"
    if kind == "FunctionTypeName":
        params = [type_name(p.get("typeName")) for p in node.get("parameterTypes", {}).get("parameters", [])]
        returns = [type_name(p.get("typeName")) for p in node.get("returnTypeParameters", {}).get("parameters", [])]
        return f"function:{signature(params, returns)}"
    return "ANY"


def signature(params: list[str], returns: list[str]) -> str:
    if not returns:
        ret = "void"
    elif len(returns) == 1:
        ret = returns[0]
    else:
        ret = "(" + ",".join(returns) + ")"
    return f"{ret}({','.join(params)})"


def full_name(node: dict, owner: str) -> str:
    params = [type_name(p.get("typeName")) for p in node.get("parameters", {}).get("parameters", [])]
    returns = [type_name(p.get("typeName")) for p in node.get("returnParameters", {}).get("parameters", [])]
    name = node.get("name") or node.get("kind") or ""
    if node.get("nodeType") == "FunctionDefinition" and node.get("kind") == "constructor":
        name = "constructor"
    return f"{owner}.{name}:{signature(params, returns)}"


def walk(node, owner: str, declarations: dict[int, str], parent_of: dict[int, str]) -> None:
    """Index every callable by its AST id, under the contract that declares it."""
    if isinstance(node, dict):
        kind = node.get("nodeType")
        if kind == "ContractDefinition":
            owner = node.get("name", owner)
        elif kind in NESTED_TYPE and "id" in node and owner:
            QUALIFIED[node["id"]] = f"{owner}.{node.get('name', '')}"
        elif kind in CALLABLE and "id" in node:
            declarations[node["id"]] = full_name(node, owner)
        for value in node.values():
            walk(value, owner, declarations, parent_of)
    elif isinstance(node, list):
        for item in node:
            walk(item, owner, declarations, parent_of)


def calls(node, enclosing: str | None, declarations: dict[int, str], out: set) -> None:
    if isinstance(node, dict):
        kind = node.get("nodeType")
        if kind in CALLABLE and "id" in node:
            enclosing = declarations.get(node["id"], enclosing)
        elif kind in ("FunctionCall", "ModifierInvocation") and enclosing:
            target = node.get("expression") or node.get("modifierName") or {}
            referenced = target.get("referencedDeclaration")
            if referenced in declarations:
                out.add((enclosing, declarations[referenced]))
        for value in node.values():
            calls(value, enclosing, declarations, out)
    elif isinstance(node, list):
        for item in node:
            calls(item, enclosing, declarations, out)


def main() -> int:
    combined = json.load(open(sys.argv[1], encoding="utf-8"))
    units = [unit.get("AST", unit) for unit in combined.get("sources", {}).values()]

    # two passes: a signature may name a type declared in a file walked later
    declarations: dict[int, str] = {}
    for unit in units:
        walk(unit, "", {}, {})
    for unit in units:
        walk(unit, "", declarations, {})

    edges: set[tuple[str, str]] = set()
    for unit in units:
        calls(unit, None, declarations, edges)

    for caller, callee in sorted(edges):
        print(f"{caller}\t{callee}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
