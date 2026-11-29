package io.joern.solidity2cpg.astgen

import io.joern.solidity2cpg.Config
import io.joern.x2cpg.astgen.AstGenRunner
import io.joern.x2cpg.astgen.AstGenRunner.AstGenProgramMetaData
import io.joern.x2cpg.report.ProblemSink
import io.shiftleft.semanticcpg.utils.ExternalCommand
import org.slf4j.LoggerFactory

import java.nio.file.Path
import scala.util.Try

object SolidityAstGenRunner {
  private val logger = LoggerFactory.getLogger(getClass)

  /** The binary is looked up in this order: `$SOLIDITY_ASTGEN_BIN`, `solidityastgen` on the PATH, and the bundled
    * `bin/astgen/solidityastgen-<platform>` next to the frontend.
    */
  private object astGenMetaData
      extends AstGenProgramMetaData(
        name = "solidityastgen",
        configPrefix = "solidity2cpg",
        binEnvVar = Some("SOLIDITY_ASTGEN_BIN"),
        versionFlag = "--version"
      )
}

class SolidityAstGenRunner(config: Config, problemSink: ProblemSink = ProblemSink.LogOnly)
    extends AstGenRunner(SolidityAstGenRunner.astGenMetaData, config, problemSink) {

  override def skippedFiles(in: Path, astGenOut: List[String]): List[String] = {
    // solidityastgen prints "Skipped: <full-file-path>" on stdout for files it could not parse at all.
    astGenOut.collect { case s"Skipped: $filePath" =>
      reportParseProblem(SolidityAstGenRunner.logger, filePath, "Failed to parse")
      filePath
    }
  }

  override protected def runAstGenNative(in: String, out: Path, exclude: String, include: String): Try[Seq[String]] = {
    val baseArgs     = Seq(astGenCommand, "-i", in, "-o", out.toString)
    val excludeRegex = if (exclude.nonEmpty) Seq("--exclude-regex", exclude) else Seq.empty
    val excludeFiles = config.ignoredFiles.flatMap(file => Seq("--exclude-file", file))
    val result       = ExternalCommand.run(baseArgs ++ excludeRegex ++ excludeFiles).logIfFailed()
    result.toTry
  }
}
