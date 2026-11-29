package io.joern.solidity2cpg.testfixtures

import io.joern.dataflowengineoss.DefaultSemantics
import io.joern.dataflowengineoss.semanticsloader.Semantics
import io.joern.dataflowengineoss.testfixtures.SemanticCpgTestFixture
import io.joern.solidity2cpg.Config
import io.joern.x2cpg.testfixtures.Code2CpgFixture

class Solidity2CpgSuite(
  withOssDataflow: Boolean = false,
  semantics: Semantics = DefaultSemantics(),
  disableFileContent: Boolean = true
) extends Code2CpgFixture(() =>
      SolidityDefaultTestCpg()
        .withConfig(Config().withDisableFileContent(disableFileContent))
        .withOssDataflow(withOssDataflow)
        .withSemantics(semantics)
    )
    with SemanticCpgTestFixture(semantics)
