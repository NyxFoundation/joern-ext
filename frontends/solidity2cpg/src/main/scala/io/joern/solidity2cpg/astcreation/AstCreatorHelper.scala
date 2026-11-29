package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.parser.SolidityJsonAst.{SolidityNode, Unknown}
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityJsonAst, SolidityNodeInfo}
import io.joern.x2cpg.{Ast, ValidationMode}
import io.shiftleft.codepropertygraph.generated.NodeTypes
import io.shiftleft.codepropertygraph.generated.nodes.ExpressionNew
import ujson.Value

trait AstCreatorHelper(implicit withSchemaValidation: ValidationMode) { this: AstCreator =>

  private val content: String = parserResult.fileContent

  protected def createNodeInfo(json: Value): SolidityNodeInfo = {
    val node = json.obj.get(ParserKeys.Type).flatMap(_.strOpt).map(SolidityJsonAst.fromString).getOrElse(Unknown("?"))
    val loc  = json.obj.get(ParserKeys.Loc).filterNot(_.isNull)
    def pos(which: String, key: String): Option[Int] =
      loc.flatMap(_.obj.get(which)).flatMap(_.obj.get(key)).flatMap(_.numOpt).map(_.toInt)
    val line      = pos("start", "line")
    val column    = pos("start", "column").map(_ + 1)
    val lineEnd   = pos("end", "line")
    val columnEnd = pos("end", "column").map(_ + 1)
    SolidityNodeInfo(node, json, codeFromRange(json), line, column, lineEnd, columnEnd)
  }

  protected def nullSafeNodeInfo(json: Option[Value]): SolidityNodeInfo = json match {
    case Some(value) if !value.isNull => createNodeInfo(value)
    case _                            => SolidityNodeInfo(Unknown("null"), ujson.Null, "", None, None, None, None)
  }

  /** The source text covered by the node's inclusive `range`, shortened to Joern's code length limit. */
  private def codeFromRange(json: Value): String = {
    json.obj.get(ParserKeys.Range).filterNot(_.isNull).map(_.arr) match {
      case Some(range) if range.size == 2 =>
        val start = range(0).num.toInt.max(0).min(content.length)
        val end   = (range(1).num.toInt + 1).max(start).min(content.length)
        shortenCode(content.substring(start, end))
      case _ => ""
    }
  }

  protected def notHandledYet(node: SolidityNodeInfo): Ast = {
    val text =
      s"""Node type '${node.node.name}' not handled yet!
         |  Code: '${node.code}'
         |  File: '${parserResult.fullPath}'
         |  Line: ${node.lineNumber.getOrElse(-1)}
         |  Column: ${node.columnNumber.getOrElse(-1)}
         |  """.stripMargin
    logger.warn(text)
    Ast(unknownNode(node, node.code))
  }

  /** AST_PARENT_TYPE and AST_PARENT_FULL_NAME for a declaration at the current scope. */
  protected def astParentInfo: (String, String) = scope.enclosingContract match {
    case Some(contract) => (NodeTypes.TYPE_DECL, contract.fullName)
    case None           =>
      scope.enclosingMethodFullName match {
        case Some(methodFullName) => (NodeTypes.METHOD, methodFullName)
        case None => (NodeTypes.NAMESPACE_BLOCK, scope.enclosingFile.map(_.namespaceFullName).getOrElse(""))
      }
  }

  protected def withArgName(ast: Ast, name: Option[String]): Ast = {
    ast.root.collect { case expr: ExpressionNew => withArgumentName(expr, name) }
    ast
  }

  protected def rootTypeOf(ast: Ast): Option[String] =
    ast.root.flatMap(_.properties.get("TYPE_FULL_NAME")).map(_.toString)

  protected def is(node: SolidityNodeInfo, kind: SolidityNode): Boolean = node.node == kind
}
