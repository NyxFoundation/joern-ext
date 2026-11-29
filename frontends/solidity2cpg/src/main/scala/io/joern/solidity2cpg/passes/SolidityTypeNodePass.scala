package io.joern.solidity2cpg.passes

import io.joern.x2cpg.passes.frontend.TypeNodePass
import io.shiftleft.codepropertygraph.generated.Cpg

class SolidityTypeNodePass(cpg: Cpg) extends TypeNodePass(Set.empty, cpg, getTypesFromCpg = true) {

  override def fullToShortName(typeName: String): String = {
    // `C.S` -> `S`, `mapping(address=>uint256)` stays as is
    if (typeName.startsWith("mapping(") || typeName.contains("(")) typeName
    else typeName.split('.').last
  }
}
