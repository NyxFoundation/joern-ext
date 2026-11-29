package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.SolidityDefines
import io.joern.solidity2cpg.datastructures.{BlockScope, MethodScope}
import io.joern.solidity2cpg.parser.SolidityJsonAst.*
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityNodeInfo}
import io.joern.x2cpg.{Ast, Defines, ValidationMode}
import io.shiftleft.codepropertygraph.generated.{DispatchTypes, EvaluationStrategies, NodeTypes, Operators}

/** Inline assembly (Yul). Instructions become calls into `<yul>`, so that `sstore`, `delegatecall` and friends are
  * visible to queries and to the data-flow engine.
  */
trait AstForAssemblyCreator(implicit withSchemaValidation: ValidationMode) { this: AstCreator =>

  protected def astForInlineAssembly(node: SolidityNodeInfo): Ast = {
    node.field(ParserKeys.Body).map(createNodeInfo) match {
      case Some(body) => astForAssemblyBlock(body, node.code)
      case None       => notHandledYet(node)
    }
  }

  protected def astForAssemblyBlock(node: SolidityNodeInfo, code: String = ""): Ast = {
    scope.pushNewScope(BlockScope)
    val operations = node.arr(ParserKeys.Operations).map(createNodeInfo).flatMap(astsForAssemblyItem)
    scope.popScope()
    blockAst(blockNode(node, if (code.nonEmpty) code else node.code, Defines.Any), operations.toList)
  }

  private def astsForAssemblyItem(node: SolidityNodeInfo): Seq[Ast] = node.node match {
    case AssemblyBlock              => astForAssemblyBlock(node) :: Nil
    case AssemblyLocalDefinition    => astsForAssemblyLocalDefinition(node)
    case AssemblyAssignment         => astsForAssemblyAssignment(node)
    case AssemblyStackAssignment    => astsForAssemblyStackAssignment(node)
    case AssemblyIf                 => astForAssemblyIf(node) :: Nil
    case AssemblyFor                => astForAssemblyFor(node) :: Nil
    case AssemblySwitch             => astForAssemblySwitch(node) :: Nil
    case AssemblyFunctionDefinition => astForAssemblyFunction(node) :: Nil
    case LabelDefinition => Ast(jumpTargetNode(node, node.str(ParserKeys.Name).getOrElse(""), node.code)) :: Nil
    case Break           => breakAst(node, node.code) :: Nil
    case Continue        => continueAst(node, node.code) :: Nil
    case _               => astForAssemblyExpression(node) :: Nil
  }

  protected def astForAssemblyExpression(node: SolidityNodeInfo): Ast = node.node match {
    case AssemblyCall =>
      val name = node.str(ParserKeys.FunctionName).getOrElse("")
      val args = node.arr(ParserKeys.Arguments).map(createNodeInfo)
      if (args.isEmpty && (scope.lookupVariable(name).isDefined || scope.isStateVariable(name))) {
        // a bare variable reference is parsed as a call without arguments
        if (scope.isStateVariable(name))
          fieldAccessOnThis(node, name, scope.stateVariableType(name).getOrElse(Defines.Any), node.code)
        else identifierAstFor(node, name, node.code, Defines.Any)
      } else if (name == "leave") {
        returnAst(returnNode(node, node.code))
      } else {
        val call = callNode(
          node,
          node.code,
          name,
          SolidityDefines.yul(name),
          DispatchTypes.STATIC_DISPATCH,
          Some(""),
          Some("uint256")
        )
        callAst(call, args.map(astForAssemblyExpression))
      }
    case Identifier =>
      astForIdentifier(node)
    case AssemblyMemberAccess =>
      val base   = nullSafeNodeInfo(node.field(ParserKeys.Expression))
      val member = nullSafeNodeInfo(node.field(ParserKeys.MemberName))
      fieldAccessAst(
        node,
        member,
        astForAssemblyExpression(base),
        node.code,
        member.str(ParserKeys.Name).getOrElse(member.code),
        "uint256"
      )
    case DecimalNumber | HexNumber | NumberLiteral => Ast(literalNode(node, node.code, "uint256"))
    case StringLiteral | HexLiteral                => Ast(literalNode(node, node.code, "bytes"))
    case BooleanLiteral                            => Ast(literalNode(node, node.code, "bool"))
    case _                                         => notHandledYet(node)
  }

  private def assemblyTargets(node: SolidityNodeInfo): Seq[SolidityNodeInfo] =
    node.arr(ParserKeys.Names).map(createNodeInfo)

  private def targetName(target: SolidityNodeInfo): String =
    target.str(ParserKeys.Name).getOrElse(target.code)

  /** `let x := e` and `let x, y := f()` */
  private def astsForAssemblyLocalDefinition(node: SolidityNodeInfo): Seq[Ast] = {
    val targets   = assemblyTargets(node)
    val localAsts = targets.map { target =>
      val name  = targetName(target)
      val local = localNode(target, name, target.code, "uint256")
      scope.addToScope(name, local)
      Ast(local)
    }
    localAsts ++ astsForAssemblyAssignmentTo(node, targets)
  }

  private def astsForAssemblyAssignment(node: SolidityNodeInfo): Seq[Ast] =
    astsForAssemblyAssignmentTo(node, assemblyTargets(node))

  private def astsForAssemblyStackAssignment(node: SolidityNodeInfo): Seq[Ast] = {
    val name = node.str(ParserKeys.Name).getOrElse("")
    node
      .field(ParserKeys.Expression)
      .map(createNodeInfo)
      .map { expr =>
        val assignment = operatorCallNode(node, node.code, Operators.assignment, Some("uint256"))
        callAst(assignment, Seq(identifierAstFor(node, name, name, "uint256"), astForAssemblyExpression(expr)))
      }
      .toSeq
  }

  private def astsForAssemblyAssignmentTo(node: SolidityNodeInfo, targets: Seq[SolidityNodeInfo]): Seq[Ast] = {
    node.field(ParserKeys.Expression).map(createNodeInfo) match {
      case None       => Nil
      case Some(expr) =>
        val rhs = astForAssemblyExpression(expr)
        targets match {
          case Seq(single) =>
            val lhs        = astForAssemblyTarget(single)
            val assignment = operatorCallNode(node, node.code, Operators.assignment, Some("uint256"))
            Seq(callAst(assignment, Seq(lhs, rhs)))
          case many =>
            val namedTargets = many.map(t => Some((t, targetName(t), "uint256")))
            astsForTupleAssignment(node, namedTargets, rhs, expr.code)
        }
    }
  }

  private def astForAssemblyTarget(target: SolidityNodeInfo): Ast = target.node match {
    case AssemblyMemberAccess => astForAssemblyExpression(target)
    case _                    =>
      val name = targetName(target)
      if (scope.lookupVariable(name).isEmpty && scope.isStateVariable(name)) {
        fieldAccessOnThis(target, name, scope.stateVariableType(name).getOrElse(Defines.Any), target.code)
      } else identifierAstFor(target, name, target.code, "uint256")
  }

  private def astForAssemblyIf(node: SolidityNodeInfo): Ast = {
    val condition = node.field(ParserKeys.Condition).map(createNodeInfo).map(astForAssemblyExpression)
    val body      = node.field(ParserKeys.Body).map(createNodeInfo).map(astForAssemblyBlock(_)).getOrElse(Ast())
    ifThenElseAst(node, condition, body, None)
  }

  private def astForAssemblyFor(node: SolidityNodeInfo): Ast = {
    scope.pushNewScope(BlockScope)
    val init            = node.field(ParserKeys.Pre).map(createNodeInfo).toSeq.flatMap(astsForAssemblyItem)
    val (locals, inits) =
      init.partition(_.root.exists(_.isInstanceOf[io.shiftleft.codepropertygraph.generated.nodes.NewLocal]))
    val condition = node.field(ParserKeys.Condition).map(createNodeInfo).map(astForAssemblyExpression).toSeq
    val update    = node.field(ParserKeys.Post).map(createNodeInfo).toSeq.flatMap(astsForAssemblyItem)
    val body      = node.field(ParserKeys.Body).map(createNodeInfo).map(astForAssemblyBlock(_)).toSeq
    scope.popScope()
    forAst(node, locals, inits, condition, update, body)
  }

  private def astForAssemblySwitch(node: SolidityNodeInfo): Ast = {
    val condition = node.field(ParserKeys.Expression).map(createNodeInfo).map(astForAssemblyExpression)
    val cases     = node.arr(ParserKeys.Cases).map(createNodeInfo).flatMap { c =>
      val isDefault = c.bool(ParserKeys.Default)
      val label     =
        if (isDefault) "default" else s"case ${c.field(ParserKeys.Value).map(createNodeInfo).map(_.code).getOrElse("")}"
      val target = Ast(jumpTargetNode(c, if (isDefault) "default" else "case", label))
      val body   = c.field(ParserKeys.Block).map(createNodeInfo).map(astForAssemblyBlock(_)).toSeq
      target +: body
    }
    switchAst(node, condition, cases)
  }

  /** A Yul function becomes a METHOD nested in the enclosing method, with a METHOD_REF in place. */
  private def astForAssemblyFunction(node: SolidityNodeInfo): Ast = {
    val name         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val enclosing    = scope.enclosingMethodFullName.getOrElse(relativeFileName)
    val params       = node.arr(ParserKeys.Arguments).map(createNodeInfo)
    val returnParams = node.arr(ParserKeys.ReturnArguments).map(createNodeInfo)
    val signature    =
      s"${if (returnParams.isEmpty) SolidityDefines.Void else "uint256"}(${params.map(_ => "uint256").mkString(",")})"
    val fullName = s"$enclosing.$name:$signature"
    val method   = methodNode(
      node = node,
      name = name,
      code = node.code,
      fullName = fullName,
      signature = Some(signature),
      fileName = relativeFileName,
      astParentType = Some(NodeTypes.METHOD),
      astParentFullName = Some(enclosing)
    )
    scope.pushNewScope(MethodScope(fullName))
    val paramAsts = params.zipWithIndex.map { case (param, index) =>
      val paramName = targetName(param)
      val paramNode =
        parameterInNode(param, paramName, param.code, index + 1, false, EvaluationStrategies.BY_VALUE, "uint256")
      scope.addToScope(paramName, paramNode)
      Ast(paramNode)
    }
    val returnLocals = returnParams.map { ret =>
      val retName = targetName(ret)
      val local   = localNode(ret, retName, ret.code, "uint256")
      scope.addToScope(retName, local)
      Ast(local)
    }
    val bodyAst = node.field(ParserKeys.Body).map(createNodeInfo) match {
      case Some(body) =>
        scope.pushNewScope(BlockScope)
        val ops = body.arr(ParserKeys.Operations).map(createNodeInfo).flatMap(astsForAssemblyItem)
        scope.popScope()
        blockAst(blockNode(body), (returnLocals ++ ops).toList)
      case None => blockAst(blockNode(node), returnLocals.toList)
    }
    scope.popScope()
    val methodReturn = methodReturnNode(node, if (returnParams.isEmpty) SolidityDefines.Void else "uint256")
    addDetachedAst(methodAst(method, paramAsts, bodyAst, methodReturn))
    Ast(methodRefNode(node, node.code, fullName, fullName))
  }
}
