package io.joern.solidity2cpg.testfixtures

import io.joern.solidity2cpg.{Config, Solidity2Cpg}
import io.joern.x2cpg.testfixtures.LanguageFrontend
import io.shiftleft.codepropertygraph.generated.Cpg

import java.io.File

trait Solidity2CpgFrontend extends LanguageFrontend {
  override type ConfigType = Config

  override def execute(sourceCodePath: File): Cpg = {
    val config = getConfig().getOrElse(Config()).withInputPath(sourceCodePath.getAbsolutePath)
    Solidity2Cpg().createCpg(config).get
  }
}
