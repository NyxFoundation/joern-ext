# Data-flow semantics

One file per language, in Joern's semantics DSL (`"<method full name>" <src>-><dst> ...`, see
`dataflowengineoss/src/main/antlr4/.../Semantics.g4` upstream). They describe how taint moves through
calls whose body Joern cannot see: built-ins, standard libraries, framework APIs.

- `solidity.semantics` is bundled into the runner and applied automatically for `SOLIDITY` CPGs.
- Additional files are passed with `joern-ext run --semantics my.semantics`; later files override
  earlier ones and Joern's defaults.

Method full names must match what the frontend emits. For `solidity2cpg` see
`frontends/solidity2cpg/src/main/scala/io/joern/solidity2cpg/SolidityDefines.scala`: built-ins are
`<builtin>.<name>`, address members `<builtin>.address.<name>`, ABI functions `<builtin>.abi.<name>`
and Yul instructions `<yul>.<name>`.

Semantics for widely used libraries (OpenZeppelin, Solmate, ...) belong here too and are candidates
for upstreaming into Joern's `DefaultSemantics`.

Joern ships default semantics for C and Java (`DefaultSemantics`); the runner applies them for every
language and adds `<language>.semantics` from this directory when the file exists.
