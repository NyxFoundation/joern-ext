package io.joern.solidity2cpg

import io.joern.solidity2cpg.astgen.SolidityAstGenRunner
import io.joern.solidity2cpg.passes.{AstCreationPass, InheritedCallResolutionPass, SolidityTypeNodePass}
import io.joern.x2cpg.X2Cpg.withNewEmptyCpg
import io.joern.x2cpg.X2CpgFrontend
import io.joern.x2cpg.passes.frontend.MetaDataPass
import io.joern.x2cpg.report.ScanReport
import io.joern.x2cpg.utils.HashUtil
import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.utils.FileUtil

import java.nio.file.Paths
import scala.util.Try

class Solidity2Cpg extends X2CpgFrontend {
  override type ConfigType = Config
  override val defaultConfig: Config = Config()

  def createCpg(config: Config): Try[Cpg] = createCpg(config, new ScanReport())

  override def createCpg(config: Config, report: ScanReport): Try[Cpg] = {
    withNewEmptyCpg(config.outputPath, config) { (cpg, config) =>
      FileUtil.usingTemporaryDirectory("solidity2cpgOut") { tmpDir =>
        val astGenResult = new SolidityAstGenRunner(config, report).execute(tmpDir)
        val hash         = HashUtil.sha256(astGenResult.parsedFiles.map(Paths.get(_)))
        new MetaDataPass(cpg, SolidityDefines.Language, config.inputPath, Option(hash)).createAndApply()
        new AstCreationPass(cpg, astGenResult.parsedFiles, config, report)(config.schemaValidation).createAndApply()
        new SolidityTypeNodePass(cpg).createAndApply()
        new InheritedCallResolutionPass(cpg).createAndApply()
      }
    }
  }
}
