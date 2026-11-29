package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.SolidityDefines
import io.joern.solidity2cpg.datastructures.{BlockScope, CallableDecl}
import io.joern.solidity2cpg.parser.SolidityJsonAst.*
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityNodeInfo}
import io.joern.x2cpg.{Ast, Defines, ValidationMode}
import io.shiftleft.codepropertygraph.generated.{DispatchTypes, Operators}

trait AstForStatementsCreator(implicit withSchemaValidation: ValidationMode) { this: AstCreator =>

  protected def astsForStatement(node: SolidityNodeInfo): Seq[Ast] = node.node match {
    case Block               => astForBlock(node) :: Nil
    case ExpressionStatement => node.field(ParserKeys.Expression).map(createNodeInfo).map(astForExpression).toList
    case IfStatement         => astForIf(node) :: Nil
    case WhileStatement      => astForWhile(node) :: Nil
    case DoWhileStatement    => astForDoWhile(node) :: Nil
    case ForStatement        => astForFor(node) :: Nil
    case ContinueStatement | Continue => continueAst(node, node.code) :: Nil
    case BreakStatement | Break       => breakAst(node, node.code) :: Nil
    case ReturnStatement              => astForReturn(node) :: Nil
    case EmitStatement                => astForEmit(node) :: Nil
    case RevertStatement              => astForRevertStatement(node) :: Nil
    case ThrowStatement               => astForThrow(node) :: Nil
    case VariableDeclarationStatement => astsForVariableDeclarationStatement(node)
    case UncheckedStatement           => node.field(ParserKeys.Block).map(createNodeInfo).map(astForBlock).toList
    case TryStatement                 => astForTry(node) :: Nil
    case InlineAssemblyStatement      => astForInlineAssembly(node) :: Nil
    case _                            => notHandledYet(node) :: Nil
  }

  protected def astForBlock(node: SolidityNodeInfo): Ast = {
    scope.pushNewScope(BlockScope)
    val statements = node.arr(ParserKeys.Statements).map(createNodeInfo).flatMap(astsForStatement)
    scope.popScope()
    blockAst(blockNode(node), statements.toList)
  }

  /** A statement in a position that requires exactly one AST, e.g. the body of an `if` without braces. */
  protected def astForStatementAsBlock(node: SolidityNodeInfo): Ast = node.node match {
    case Block => astForBlock(node)
    case _     =>
      scope.pushNewScope(BlockScope)
      val asts = astsForStatement(node)
      scope.popScope()
      asts match {
        case single :: Nil => single
        case many          => blockAst(blockNode(node), many.toList)
      }
  }

  private def astForIf(node: SolidityNodeInfo): Ast = {
    val condition = node.field(ParserKeys.Condition).map(createNodeInfo).map(astForExpression)
    val thenAst   = node.field(ParserKeys.TrueBody).map(createNodeInfo).map(astForStatementAsBlock).getOrElse(Ast())
    val elseAst   = node.field(ParserKeys.FalseBody).map(createNodeInfo).map(astForStatementAsBlock)
    ifThenElseAst(node, condition, thenAst, elseAst)
  }

  private def astForWhile(node: SolidityNodeInfo): Ast = {
    val condition = node.field(ParserKeys.Condition).map(createNodeInfo).map(astForExpression)
    val body      = node.field(ParserKeys.Body).map(createNodeInfo).map(astForStatementAsBlock).toSeq
    whileAst(node, condition, body)
  }

  private def astForDoWhile(node: SolidityNodeInfo): Ast = {
    val condition = node.field(ParserKeys.Condition).map(createNodeInfo).map(astForExpression)
    val body      = node.field(ParserKeys.Body).map(createNodeInfo).map(astForStatementAsBlock).toSeq
    doWhileAst(node, condition, body)
  }

  private def astForFor(node: SolidityNodeInfo): Ast = {
    scope.pushNewScope(BlockScope)
    val initAsts        = node.field(ParserKeys.InitExpression).map(createNodeInfo).toSeq.flatMap(astsForStatement)
    val (locals, inits) =
      initAsts.partition(_.root.exists(_.isInstanceOf[io.shiftleft.codepropertygraph.generated.nodes.NewLocal]))
    val condition = node.field(ParserKeys.ConditionExpression).map(createNodeInfo).map(astForExpression).toSeq
    val update    = node.field(ParserKeys.LoopExpression).map(createNodeInfo).toSeq.flatMap(astsForStatement)
    val body      = node.field(ParserKeys.Body).map(createNodeInfo).map(astForStatementAsBlock).toSeq
    scope.popScope()
    forAst(node, locals, inits, condition, update, body)
  }

  private def astForReturn(node: SolidityNodeInfo): Ast = {
    val expr = node.field(ParserKeys.Expression).map(createNodeInfo).map(astForExpression).toList
    returnAst(returnNode(node, node.code), expr)
  }

  /** `emit E(a, b)` is a call to the event stub `C.E:void(...)`. */
  private def astForEmit(node: SolidityNodeInfo): Ast = {
    node.field(ParserKeys.EventCall).map(createNodeInfo) match {
      case Some(eventCall) => astForCallTo(eventCall, Set(CallableDecl.Event), node.code)
      case None            => notHandledYet(node)
    }
  }

  /** `revert Err(a)` is `<builtin>.revert(Err(a))` with `Err(a)` a call to the error stub. */
  private def astForRevertStatement(node: SolidityNodeInfo): Ast = {
    val errorCallAst = node.field(ParserKeys.RevertCall).map(createNodeInfo).map { revertCall =>
      astForCallTo(revertCall, Set(CallableDecl.Error), revertCall.code)
    }
    val call = callNode(
      node,
      node.code,
      "revert",
      SolidityDefines.builtin("revert"),
      DispatchTypes.STATIC_DISPATCH,
      Some(""),
      Some(SolidityDefines.Void)
    )
    callAst(call, errorCallAst.toSeq)
  }

  private def astForThrow(node: SolidityNodeInfo): Ast = {
    val call = callNode(
      node,
      node.code,
      "throw",
      SolidityDefines.builtin("throw"),
      DispatchTypes.STATIC_DISPATCH,
      Some(""),
      Some(SolidityDefines.Void)
    )
    callAst(call)
  }

  /** `uint x = e;` -> LOCAL x, `x = e`. `(a, b) = e;` -> LOCAL a, LOCAL b, LOCAL tmp, `tmp = e`, `a = tmp[0]`,
    * `b = tmp[1]`.
    */
  private def astsForVariableDeclarationStatement(node: SolidityNodeInfo): Seq[Ast] = {
    val variables = node.arr(ParserKeys.Variables).map(v => Option(v).filterNot(_.isNull).map(createNodeInfo))
    val localAsts = variables.flatten.map { variable =>
      val name         = variable.str(ParserKeys.Name).getOrElse(Defines.Unknown)
      val typeFullName = typeFullNameOfDeclaration(variable)
      val local        = localNode(variable, name, variable.code, typeFullName)
      scope.addToScope(name, local)
      Ast(local)
    }
    val initialValue = node.field(ParserKeys.InitialValue).map(createNodeInfo)
    (variables, initialValue) match {
      case (_, None)                                                => localAsts
      case (Seq(Some(variable)), Some(init)) if variables.size == 1 =>
        val name         = variable.str(ParserKeys.Name).getOrElse(Defines.Unknown)
        val typeFullName = typeFullNameOfDeclaration(variable)
        val lhs          = identifierAstFor(variable, name, name, typeFullName)
        val rhs          = astForExpression(init)
        val assignment   =
          operatorCallNode(node, s"${variable.code} = ${init.code}", Operators.assignment, Some(typeFullName))
        localAsts :+ callAst(assignment, Seq(lhs, rhs))
      case (_, Some(init)) =>
        val targets = variables.map(_.map { variable =>
          val name = variable.str(ParserKeys.Name).getOrElse(Defines.Unknown)
          (variable, name, typeFullNameOfDeclaration(variable))
        })
        localAsts ++ astsForTupleAssignment(node, targets, astForExpression(init), init.code)
    }
  }

  /** try f() returns (uint q) { body } catch Error(string memory s) { ... } */
  private def astForTry(node: SolidityNodeInfo): Ast = {
    scope.pushNewScope(BlockScope)
    val expression      = node.field(ParserKeys.Expression).map(createNodeInfo).map(astForExpression)
    val returnParams    = node.arr(ParserKeys.ReturnParameters).map(createNodeInfo)
    val returnLocalAsts = returnParams.map { param =>
      val name  = param.str(ParserKeys.Name).filter(_.nonEmpty).getOrElse(Defines.Unknown)
      val local = localNode(param, name, param.code, typeFullNameOfDeclaration(param))
      scope.addToScope(name, local)
      Ast(local)
    }
    val callAsts = (expression, returnParams) match {
      case (Some(exprAst), Seq())       => Seq(exprAst)
      case (Some(exprAst), Seq(single)) =>
        val name         = single.str(ParserKeys.Name).filter(_.nonEmpty).getOrElse(Defines.Unknown)
        val typeFullName = typeFullNameOfDeclaration(single)
        val assignment   =
          operatorCallNode(node, s"$name = ${expressionCode(node)}", Operators.assignment, Some(typeFullName))
        Seq(callAst(assignment, Seq(identifierAstFor(single, name, name, typeFullName), exprAst)))
      case (Some(exprAst), many) =>
        val targets = many.map { param =>
          val name = param.str(ParserKeys.Name).filter(_.nonEmpty).getOrElse(Defines.Unknown)
          Some((param, name, typeFullNameOfDeclaration(param)))
        }
        astsForTupleAssignment(node, targets, exprAst, expressionCode(node))
      case (None, _) => Nil
    }
    val body    = node.field(ParserKeys.Body).map(createNodeInfo)
    val tryBody = body match {
      case Some(block) =>
        val statements = block.arr(ParserKeys.Statements).map(createNodeInfo).flatMap(astsForStatement)
        blockAst(blockNode(block), (returnLocalAsts ++ callAsts ++ statements).toList)
      case None => blockAst(blockNode(node), (returnLocalAsts ++ callAsts).toList)
    }
    scope.popScope()

    val catchAsts = node.arr(ParserKeys.CatchClauses).map(createNodeInfo).map { clause =>
      scope.pushNewScope(BlockScope)
      val paramLocals = clause.arr(ParserKeys.Parameters).map(createNodeInfo).flatMap { param =>
        param.str(ParserKeys.Name).filter(_.nonEmpty).map { name =>
          val local = localNode(param, name, param.code, typeFullNameOfDeclaration(param))
          scope.addToScope(name, local)
          Ast(local)
        }
      }
      val statements = clause
        .field(ParserKeys.Body)
        .map(createNodeInfo)
        .toSeq
        .flatMap(_.arr(ParserKeys.Statements).map(createNodeInfo).flatMap(astsForStatement))
      scope.popScope()
      blockAst(blockNode(clause, clause.code, Defines.Any), (paramLocals ++ statements).toList)
    }
    tryCatchAst(node, tryBody, catchAsts, None)
  }

  private def expressionCode(node: SolidityNodeInfo): String =
    node.field(ParserKeys.Expression).map(createNodeInfo).map(_.code).getOrElse("")

  /** Lowers `(t1, t2) = rhs` to `tmp = rhs; t1 = tmp[0]; t2 = tmp[1]` so that each target gets a definition. Targets
    * are `(node, name, type)` for identifiers; `None` entries (`(, b) = f()`) are skipped.
    */
  protected def astsForTupleAssignment(
    node: SolidityNodeInfo,
    targets: Seq[Option[(SolidityNodeInfo, String, String)]],
    rhs: Ast,
    rhsCode: String
  ): Seq[Ast] = {
    val tmpName  = nextTmpName()
    val tmpLocal = localNode(node, tmpName, tmpName, Defines.Any)
    scope.addToScope(tmpName, tmpLocal)
    val tmpAssign = callAst(
      operatorCallNode(node, s"$tmpName = $rhsCode", Operators.assignment, Some(Defines.Any)),
      Seq(identifierAstFor(node, tmpName, tmpName, Defines.Any), rhs)
    )
    val elementAssigns = targets.zipWithIndex.flatMap {
      case (Some((targetNode, name, typeFullName)), index) =>
        val indexAccess = callAst(
          operatorCallNode(targetNode, s"$tmpName[$index]", Operators.indexAccess, Some(typeFullName)),
          Seq(
            identifierAstFor(targetNode, tmpName, tmpName, Defines.Any),
            Ast(literalNode(targetNode, index.toString, "uint256"))
          )
        )
        val assignment =
          operatorCallNode(targetNode, s"$name = $tmpName[$index]", Operators.assignment, Some(typeFullName))
        Some(callAst(assignment, Seq(identifierAstFor(targetNode, name, name, typeFullName), indexAccess)))
      case (None, _) => None
    }
    Ast(tmpLocal) +: tmpAssign +: elementAssigns
  }

  private var tmpCounter = 0

  protected def nextTmpName(): String = {
    val name = s"<tmp>$tmpCounter"
    tmpCounter += 1
    name
  }
}
