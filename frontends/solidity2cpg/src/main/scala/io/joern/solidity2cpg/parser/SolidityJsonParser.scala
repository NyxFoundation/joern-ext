package io.joern.solidity2cpg.parser

import io.shiftleft.utils.IOUtils

import java.nio.file.{Path, Paths}
import scala.util.Try

object SolidityJsonParser {

  /** @param filename
    *   the path relative to the input directory
    * @param fullPath
    *   the absolute path of the source file
    * @param json
    *   the `SourceUnit` node
    * @param fileContent
    *   the raw source
    * @param loc
    *   number of lines
    * @param errors
    *   syntax errors recovered by the tolerant parser
    */
  final case class ParseResult(
    filename: String,
    fullPath: String,
    json: ujson.Value,
    fileContent: String,
    loc: Int,
    errors: Seq[String]
  )

  def readFile(file: Path): Try[ParseResult] = Try(IOUtils.readEntireFile(file)).flatMap(readJsonString)

  def readJsonString(jsonContent: String): Try[ParseResult] = Try {
    val json     = ujson.read(jsonContent)
    val fullPath = json("fullName").str
    val filename = json("relativeName").str
    val content  = json.obj.get("content").flatMap(_.strOpt).getOrElse(IOUtils.readEntireFile(Paths.get(fullPath)))
    val loc      = json.obj.get("loc").flatMap(_.numOpt).map(_.toInt).getOrElse(content.linesIterator.size)
    val errors   = json.obj.get("errors").map(_.arr.toSeq.map(formatError)).getOrElse(Seq.empty)
    ParseResult(filename, fullPath, json("ast"), content, loc, errors)
  }

  private def formatError(error: ujson.Value): String = {
    val message = error.obj.get("message").flatMap(_.strOpt).getOrElse("unknown error")
    val line    = error.obj.get("line").flatMap(_.numOpt).map(_.toInt)
    val column  = error.obj.get("column").flatMap(_.numOpt).map(_.toInt)
    (line, column) match {
      case (Some(l), Some(c)) => s"$l:$c $message"
      case (Some(l), None)    => s"$l $message"
      case _                  => message
    }
  }
}
