package io.joern.solidity2cpg.testfixtures

import io.joern.dataflowengineoss.testfixtures.SemanticTestCpg
import io.joern.x2cpg.testfixtures.DefaultTestCpg

class SolidityDefaultTestCpg extends DefaultTestCpg with Solidity2CpgFrontend with SemanticTestCpg {

  override val fileSuffix: String = ".sol"

  override protected def applyPasses(): Unit = {
    super.applyPasses()
    applyOssDataFlow()
  }
}
