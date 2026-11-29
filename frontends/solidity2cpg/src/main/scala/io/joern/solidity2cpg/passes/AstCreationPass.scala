package io.joern.solidity2cpg.passes

import io.joern.solidity2cpg.Config
import io.joern.solidity2cpg.astcreation.AstCreator
import io.joern.solidity2cpg.parser.SolidityJsonParser
import io.joern.x2cpg.ValidationMode
import io.joern.x2cpg.report.{Category, ScanReport}
import io.joern.x2cpg.utils.TimeUtils
import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.passes.ForkJoinParallelCpgPass
import org.slf4j.LoggerFactory

import java.nio.file.Paths
import scala.util.{Failure, Success, Try}

class AstCreationPass(cpg: Cpg, parsedFiles: Seq[String], config: Config, report: ScanReport = new ScanReport())(
  implicit withSchemaValidation: ValidationMode
) extends ForkJoinParallelCpgPass[String](cpg) {

  private val logger = LoggerFactory.getLogger(getClass)

  override def generateParts(): Array[String] = parsedFiles.toArray

  override def runOnPart(diffGraph: DiffGraphBuilder, jsonPath: String): Unit = {
    SolidityJsonParser.readFile(Paths.get(jsonPath)) match {
      case Success(parseResult) =>
        report.addReportInfo(parseResult.filename, parseResult.loc, parsed = true)
        parseResult.errors.foreach { error =>
          report.warn(
            Category.FileParse,
            s"Recovered from syntax error: $error",
            Some(parseResult.filename),
            logger = logger
          )
        }
        val (gotCpg, duration) = TimeUtils.time {
          Try {
            val localDiff = new AstCreator(config, parseResult).createAst()
            diffGraph.absorb(localDiff)
          } match {
            case Success(_) =>
              logger.debug(s"Processed '${parseResult.filename}'")
              true
            case Failure(exception) =>
              report.warn(
                Category.FileProcessing,
                "Failed to process the file",
                Some(parseResult.filename),
                Some(exception),
                logger
              )
              false
          }
        }
        report.updateReport(parseResult.filename, gotCpg, duration)
      case Failure(exception) =>
        report.warn(
          Category.FileParse,
          "Failed to parse the output of solidityastgen",
          Some(jsonPath),
          Some(exception),
          logger
        )
    }
  }
}
