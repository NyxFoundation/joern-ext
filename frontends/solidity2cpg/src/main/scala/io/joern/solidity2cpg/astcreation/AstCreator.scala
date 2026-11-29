package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.Config
import io.joern.solidity2cpg.datastructures.{FileScope, SolidityScope}
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityJsonParser, SolidityNodeInfo}
import io.joern.x2cpg.astgen.{AstGenNodeBuilder, BaseNodeInfo}
import io.joern.x2cpg.utils.OffsetUtils
import io.joern.x2cpg.{Ast, AstCreatorBase, ValidationMode}
import io.shiftleft.codepropertygraph.generated.DiffGraphBuilder
import io.shiftleft.codepropertygraph.generated.nodes.NewFile
import org.slf4j.{Logger, LoggerFactory}

class AstCreator(val config: Config, val parserResult: SolidityJsonParser.ParseResult)(implicit
  withSchemaValidation: ValidationMode
) extends AstCreatorBase[BaseNodeInfo[?], AstCreator](parserResult.filename)
    with AstCreatorHelper
    with AstForTypesCreator
    with AstForDeclarationsCreator
    with AstForStatementsCreator
    with AstForExpressionsCreator
    with AstForAssemblyCreator
    with AstGenNodeBuilder[AstCreator] {

  protected val logger: Logger = LoggerFactory.getLogger(getClass)

  protected val relativeFileName: String = parserResult.filename

  protected val scope: SolidityScope = new SolidityScope

  /** ASTs that are stored next to the file AST instead of inside it (Yul functions). */
  private var detachedAsts = List.empty[Ast]

  override protected def offsetSource: Option[OffsetUtils.OffsetSourceType] = None

  override protected def unadjustedOffset(node: BaseNodeInfo[?]): Option[(Int, Int)] = None

  override def createAst(): DiffGraphBuilder = {
    val fileNode = NewFile().name(relativeFileName).order(1)
    if (!config.disableFileContent) fileNode.content(parserResult.fileContent)

    val sourceUnit     = createNodeInfo(parserResult.json)
    val namespaceBlock = globalNamespaceBlock()
    val fileScope      = FileScope(namespaceBlock.fullName)
    collectFileDeclarations(sourceUnit, fileScope)

    scope.pushNewScope(fileScope)
    val childAsts = sourceUnit.arr(ParserKeys.Children).map(createNodeInfo).flatMap(astForSourceUnitChild)
    scope.popScope()

    val ast = Ast(fileNode).withChild(Ast(namespaceBlock).withChildren(childAsts))
    Ast.storeInDiffGraph(ast, diffGraph)
    detachedAsts.foreach(Ast.storeInDiffGraph(_, diffGraph))
    diffGraph
  }

  protected def addDetachedAst(ast: Ast): Unit = {
    detachedAsts = ast :: detachedAsts
  }
}
