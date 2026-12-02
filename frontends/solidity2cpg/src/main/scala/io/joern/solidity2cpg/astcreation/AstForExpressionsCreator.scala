package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.SolidityDefines
import io.joern.solidity2cpg.datastructures.CallableDecl
import io.joern.solidity2cpg.parser.SolidityJsonAst.*
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityNodeInfo}
import io.joern.x2cpg.{Ast, Defines, ValidationMode}
import io.shiftleft.codepropertygraph.generated.{DispatchTypes, Operators}
import io.shiftleft.codepropertygraph.generated.nodes.NewCall

trait AstForExpressionsCreator(implicit withSchemaValidation: ValidationMode) { this: AstCreator =>

  protected def astForExpression(node: SolidityNodeInfo): Ast = node.node match {
    case Identifier                => astForIdentifier(node)
    case BinaryOperation           => astForBinaryOperation(node)
    case UnaryOperation            => astForUnaryOperation(node)
    case Conditional               => astForConditional(node)
    case IndexAccess               => astForIndexAccess(node)
    case IndexRangeAccess          => astForIndexRangeAccess(node)
    case MemberAccess              => astForMemberAccess(node)
    case FunctionCall              => astForFunctionCall(node)
    case TupleExpression           => astForTuple(node)
    case BooleanLiteral            => Ast(literalNode(node, node.code, "bool"))
    case NumberLiteral             => Ast(literalNode(node, node.code, "uint256"))
    case StringLiteral             => Ast(literalNode(node, node.code, "string"))
    case HexLiteral                => Ast(literalNode(node, node.code, "bytes"))
    case HexNumber | DecimalNumber => Ast(literalNode(node, node.code, "uint256"))
    case ElementaryTypeName | UserDefinedTypeName | Mapping | ArrayTypeName | FunctionTypeName =>
      Ast(typeRefNode(node, node.code, typeFullNameFor(node)))
    case NewExpression       => astForNew(node, Nil, node.code)
    case NameValueExpression => astForFunctionCallWithOptions(node, node, Nil, Nil)
    case _                   => notHandledYet(node)
  }

  /** An identifier that refers to a local or parameter gets a REF edge; a state variable becomes `this.x`; anything
    * else (globals like `msg`, contract and library names) is a plain identifier.
    */
  protected def astForIdentifier(node: SolidityNodeInfo): Ast = {
    val name = node.str(ParserKeys.Name).getOrElse(node.code)
    scope.lookupVariable(name) match {
      case Some(_)                             => identifierAstFor(node, name, node.code, Defines.Any)
      case None if scope.isStateVariable(name) =>
        fieldAccessOnThis(node, name, scope.stateVariableType(name).getOrElse(Defines.Any), node.code)
      case None if looksLikeInheritedStateVariable(name) =>
        // declared in a base contract of another file: `this.x` with an unknown type
        fieldAccessOnThis(node, name, Defines.Any, node.code)
      case None =>
        val typeFullName = name match {
          case "this"  => scope.enclosingContract.map(_.fullName).getOrElse(Defines.Any)
          case "super" => scope.enclosingContract.flatMap(_.baseContracts.headOption).getOrElse(Defines.Any)
          case "now"   => "uint256"
          case _       => Defines.Any
        }
        Ast(identifierNode(node, name, node.code, typeFullName))
    }
  }

  private val GlobalNames =
    Set("msg", "block", "tx", "abi", "this", "super", "now", "type", "_", "gasleft", "blockhash")

  /** An unknown lower-case name inside a contract whose bases live in other files is most likely a state variable (or
    * constant) inherited from one of them.
    */
  private def looksLikeInheritedStateVariable(name: String): Boolean =
    scope.hasBaseOutsideFile &&
      name.headOption.exists(c => c.isLower || c == '_') &&
      !GlobalNames.contains(name) &&
      !SolidityDefines.BuiltinFunctions.contains(name) &&
      !scope.isKnownType(name) &&
      !scope.isFileLevelName(name) &&
      !SolidityDefines.isElementaryTypeName(name)

  /** Identifier with a REF edge to the local or parameter in scope, if any. The declared type wins over `typeHint`.
    */
  protected def identifierAstFor(node: SolidityNodeInfo, name: String, code: String, typeHint: String): Ast = {
    scope.lookupVariable(name) match {
      case Some(decl) =>
        val typeFullName = scope.typeOfVariable(decl)
        val identifier   = identifierNode(node, name, code, typeFullName)
        Ast(identifier).withRefEdge(identifier, decl)
      case None => Ast(identifierNode(node, name, code, typeHint))
    }
  }

  /** `x` for a state variable `x` is `this.x`, code kept as written. */
  protected def fieldAccessOnThis(node: SolidityNodeInfo, name: String, typeFullName: String, code: String): Ast = {
    val contractType = scope.enclosingContract.map(_.fullName).getOrElse(Defines.Any)
    val thisAst      = Ast(identifierNode(node, "this", "this", contractType))
    fieldAccessAst(node, node, thisAst, code, name, typeFullName)
  }

  private val binaryOperators: Map[String, String] = Map(
    "+"   -> Operators.addition,
    "-"   -> Operators.subtraction,
    "*"   -> Operators.multiplication,
    "/"   -> Operators.division,
    "%"   -> Operators.modulo,
    "**"  -> SolidityDefines.OperatorExponentiation,
    "<<"  -> Operators.shiftLeft,
    ">>"  -> Operators.arithmeticShiftRight,
    "&&"  -> Operators.logicalAnd,
    "||"  -> Operators.logicalOr,
    "&"   -> Operators.and,
    "|"   -> Operators.or,
    "^"   -> Operators.xor,
    "<"   -> Operators.lessThan,
    ">"   -> Operators.greaterThan,
    "<="  -> Operators.lessEqualsThan,
    ">="  -> Operators.greaterEqualsThan,
    "=="  -> Operators.equals,
    "!="  -> Operators.notEquals,
    "="   -> Operators.assignment,
    "+="  -> Operators.assignmentPlus,
    "-="  -> Operators.assignmentMinus,
    "*="  -> Operators.assignmentMultiplication,
    "/="  -> Operators.assignmentDivision,
    "%="  -> Operators.assignmentModulo,
    "<<=" -> Operators.assignmentShiftLeft,
    ">>=" -> Operators.assignmentArithmeticShiftRight,
    "&="  -> Operators.assignmentAnd,
    "|="  -> Operators.assignmentOr,
    "^="  -> Operators.assignmentXor
  )

  private val booleanOperators = Set("&&", "||", "<", ">", "<=", ">=", "==", "!=")

  private def astForBinaryOperation(node: SolidityNodeInfo): Ast = {
    val operator = node.str(ParserKeys.Operator).getOrElse("")
    val left     = node.field(ParserKeys.Left).map(createNodeInfo)
    val right    = node.field(ParserKeys.Right).map(createNodeInfo)
    (operator, left, right) match {
      case ("=", Some(lhs), Some(rhs)) if is(lhs, TupleExpression) && !lhs.bool(ParserKeys.IsArray) =>
        astForTupleAssignmentExpression(node, lhs, rhs)
      case (op, Some(lhs), Some(rhs)) =>
        val opName       = binaryOperators.getOrElse(op, s"<operator>.unknown($op)")
        val lhsAst       = astForExpression(lhs)
        val rhsAst       = astForExpression(rhs)
        val typeFullName =
          if (booleanOperators.contains(op)) "bool"
          else rootTypeOf(lhsAst).filterNot(_ == Defines.Any).orElse(rootTypeOf(rhsAst)).getOrElse(Defines.Any)
        callAst(operatorCallNode(node, node.code, opName, Some(typeFullName)), Seq(lhsAst, rhsAst))
      case _ => notHandledYet(node)
    }
  }

  /** `(a, b) = rhs` as an expression statement: lowered like a tuple declaration, wrapped in a block. */
  private def astForTupleAssignmentExpression(
    node: SolidityNodeInfo,
    lhs: SolidityNodeInfo,
    rhs: SolidityNodeInfo
  ): Ast = {
    val components = lhs.arr(ParserKeys.Components).map(c => Option(c).filterNot(_.isNull).map(createNodeInfo))
    val targets    = components.map(_.flatMap { component =>
      component.node match {
        case Identifier =>
          val name         = component.str(ParserKeys.Name).getOrElse(component.code)
          val typeFullName =
            scope
              .lookupVariable(name)
              .map(scope.typeOfVariable)
              .orElse(scope.stateVariableType(name))
              .getOrElse(Defines.Any)
          Some((component, name, typeFullName))
        case _ => None
      }
    })
    val rhsAst = astForExpression(rhs)
    val asts   = astsForTupleAssignment(node, targets, rhsAst, rhs.code)
    blockAst(blockNode(node, node.code, Defines.Any), asts.toList)
  }

  private def astForUnaryOperation(node: SolidityNodeInfo): Ast = {
    val operator = node.str(ParserKeys.Operator).getOrElse("")
    val isPrefix = node.bool(ParserKeys.IsPrefix)
    val opName   = (operator, isPrefix) match {
      case ("!", _)      => Operators.logicalNot
      case ("-", _)      => Operators.minus
      case ("+", _)      => Operators.plus
      case ("~", _)      => Operators.not
      case ("++", true)  => Operators.preIncrement
      case ("++", false) => Operators.postIncrement
      case ("--", true)  => Operators.preDecrement
      case ("--", false) => Operators.postDecrement
      case ("delete", _) => SolidityDefines.OperatorDelete
      case (other, _)    => s"<operator>.unknown($other)"
    }
    val operand      = node.field(ParserKeys.SubExpression).map(createNodeInfo).map(astForExpression).toSeq
    val typeFullName =
      if (opName == Operators.logicalNot) "bool" else operand.headOption.flatMap(rootTypeOf).getOrElse(Defines.Any)
    callAst(operatorCallNode(node, node.code, opName, Some(typeFullName)), operand)
  }

  private def astForConditional(node: SolidityNodeInfo): Ast = {
    val condition    = node.field(ParserKeys.Condition).map(createNodeInfo).map(astForExpression)
    val trueExpr     = node.field(ParserKeys.TrueExpression).map(createNodeInfo).map(astForExpression)
    val falseExpr    = node.field(ParserKeys.FalseExpression).map(createNodeInfo).map(astForExpression)
    val typeFullName = trueExpr.flatMap(rootTypeOf).getOrElse(Defines.Any)
    callAst(
      operatorCallNode(node, node.code, Operators.conditional, Some(typeFullName)),
      (condition ++ trueExpr ++ falseExpr).toSeq
    )
  }

  private def astForIndexAccess(node: SolidityNodeInfo): Ast = {
    val base         = node.field(ParserKeys.Base).map(createNodeInfo).map(astForExpression)
    val index        = node.field(ParserKeys.Index).map(createNodeInfo).map(astForExpression)
    val typeFullName = base.flatMap(rootTypeOf).map(elementTypeOf).getOrElse(Defines.Any)
    callAst(operatorCallNode(node, node.code, Operators.indexAccess, Some(typeFullName)), (base ++ index).toSeq)
  }

  /** `mapping(K=>V)` -> `V`; `T[]` -> `T`; anything else -> ANY */
  private def elementTypeOf(typeFullName: String): String = {
    if (typeFullName.startsWith("mapping(") && typeFullName.endsWith(")")) {
      val inner = typeFullName.stripPrefix("mapping(").stripSuffix(")")
      inner.indexOf("=>") match {
        case -1 => Defines.Any
        case i  => inner.substring(i + 2)
      }
    } else if (typeFullName.endsWith("]")) {
      typeFullName.substring(0, typeFullName.lastIndexOf('['))
    } else if (typeFullName == "bytes") "bytes1"
    else Defines.Any
  }

  private def astForIndexRangeAccess(node: SolidityNodeInfo): Ast = {
    val base         = node.field(ParserKeys.Base).map(createNodeInfo).map(astForExpression)
    val start        = node.field(ParserKeys.IndexStart).map(createNodeInfo).map(astForExpression)
    val end          = node.field(ParserKeys.IndexEnd).map(createNodeInfo).map(astForExpression)
    val typeFullName = base.flatMap(rootTypeOf).getOrElse(Defines.Any)
    callAst(
      operatorCallNode(node, node.code, SolidityDefines.OperatorIndexRangeAccess, Some(typeFullName)),
      (base ++ start ++ end).toSeq
    )
  }

  private def astForMemberAccess(node: SolidityNodeInfo): Ast = {
    val expression = node.field(ParserKeys.Expression).map(createNodeInfo)
    val memberName = node.str(ParserKeys.MemberName).getOrElse("")
    expression match {
      case Some(base) =>
        val baseAst      = astForExpression(base)
        val baseName     = base.str(ParserKeys.Name).getOrElse("")
        val typeFullName = SolidityDefines.GlobalMembers
          .get(s"$baseName.$memberName")
          .orElse(SolidityDefines.AddressMembers.get(memberName))
          .orElse(Option.when(memberName == "length")("uint256"))
          .orElse(Option.when(memberName == "selector")("bytes4"))
          .orElse(rootTypeOf(baseAst).flatMap(scope.memberTypeOf(_, memberName)))
          .getOrElse(Defines.Any)
        fieldAccessAst(node, node, baseAst, node.code, memberName, typeFullName)
      case None => notHandledYet(node)
    }
  }

  private def astForTuple(node: SolidityNodeInfo): Ast = {
    val components = node.arr(ParserKeys.Components).map(c => Option(c).filterNot(_.isNull).map(createNodeInfo))
    if (node.bool(ParserKeys.IsArray)) {
      callAst(
        operatorCallNode(node, node.code, Operators.arrayInitializer, Some(Defines.Any)),
        components.flatten.map(astForExpression)
      )
    } else {
      components match {
        case Seq(Some(single)) => astForExpression(single)
        case _                 =>
          callAst(
            operatorCallNode(node, node.code, SolidityDefines.OperatorTupleLiteral, Some(Defines.Any)),
            components.flatten.map(astForExpression)
          )
      }
    }
  }

  // ---- calls -------------------------------------------------------------------------------------------------------

  protected def astForFunctionCall(node: SolidityNodeInfo): Ast = {
    val callee = nullSafeNodeInfo(node.field(ParserKeys.Expression))
    val args   = node.arr(ParserKeys.Arguments).map(createNodeInfo)
    val names  = node.arr(ParserKeys.Names).flatMap(_.strOpt)
    callee.node match {
      case NameValueExpression => astForFunctionCallWithOptions(node, callee, args, names)
      case _                   =>
        legacyValueCall(node, callee, args, names).getOrElse(astForCallee(node, callee, args, names, Nil))
    }
  }

  /** Solidity before 0.7 wrote `to.call.value(n)()` where current code writes `to.call{value: n}("")`.
    *
    * The old form parses as a call on a call: `((to.call).value(n))()`, so `to.call` is a plain member access and never
    * reaches the address-function lowering. Left alone it produces a call with `<unknownFullName>`, which no rule can
    * match. Measured on SmartBugs Curated, whose contracts are all pragma 0.4: 29 of 31 reentrancy contracts produced
    * no finding at all for this one reason.
    *
    * Both spellings mean the same thing, so both lower the same way, with the value or gas carried as a named option
    * argument exactly as the modern syntax does.
    */
  private def legacyValueCall(
    node: SolidityNodeInfo,
    callee: SolidityNodeInfo,
    args: Seq[SolidityNodeInfo],
    names: Seq[String]
  ): Option[Ast] = {
    if (callee.node != FunctionCall) return None
    val inner = nullSafeNodeInfo(callee.field(ParserKeys.Expression))
    if (inner == null || inner.node != MemberAccess) return None
    val option = inner.str(ParserKeys.MemberName).getOrElse("")
    if (option != "value" && option != "gas") return None
    val target = nullSafeNodeInfo(inner.field(ParserKeys.Expression))
    if (target == null || target.node != MemberAccess) return None
    val addressFn = target.str(ParserKeys.MemberName).getOrElse("")
    if (!SolidityDefines.AddressFunctions.contains(addressFn)) return None
    val optionValues = callee.arr(ParserKeys.Arguments).map(createNodeInfo)
    Some(astForCallee(node, target, args, names, optionValues.map(option -> _)))
  }

  /** `f{value: 1, gas: 2}(x)`: the options become named arguments after the regular ones. */
  private def astForFunctionCallWithOptions(
    node: SolidityNodeInfo,
    nameValue: SolidityNodeInfo,
    args: Seq[SolidityNodeInfo],
    names: Seq[String]
  ): Ast = {
    val callee     = nullSafeNodeInfo(nameValue.field(ParserKeys.Expression))
    val options    = nameValue.field(ParserKeys.Arguments).map(createNodeInfo)
    val optionArgs = options.toSeq.flatMap { list =>
      val optionNames  = list.arr(ParserKeys.Names).flatMap(_.strOpt)
      val optionValues = list.arr(ParserKeys.Arguments).map(createNodeInfo)
      optionNames.zip(optionValues)
    }
    astForCallee(node, callee, args, names, optionArgs)
  }

  private def astForCallee(
    node: SolidityNodeInfo,
    callee: SolidityNodeInfo,
    args: Seq[SolidityNodeInfo],
    argNames: Seq[String],
    options: Seq[(String, SolidityNodeInfo)]
  ): Ast = {
    lazy val argAsts: Seq[Ast] = {
      val regular = args.zipWithIndex.map { case (arg, i) =>
        withArgName(astForExpression(arg), argNames.lift(i))
      }
      val optional = options.map { case (name, value) => withArgName(astForExpression(value), Some(name)) }
      regular ++ optional
    }

    callee.node match {
      case NewExpression => astForNew(callee, argAsts, node.code)

      case ElementaryTypeName =>
        astForCast(node, typeFullNameFor(callee), argAsts)

      case Identifier =>
        val name = callee.str(ParserKeys.Name).getOrElse("")
        if (SolidityDefines.isElementaryTypeName(name)) {
          astForCast(node, SolidityDefines.normalizeElementaryType(name), argAsts)
        } else if (SolidityDefines.BuiltinFunctions.contains(name) && scope.lookupVariable(name).isEmpty) {
          val call = callNode(
            node,
            node.code,
            name,
            SolidityDefines.builtin(name),
            DispatchTypes.STATIC_DISPATCH,
            Some(""),
            Some(SolidityDefines.BuiltinFunctions(name))
          )
          callAst(call, argAsts)
        } else {
          scope.lookupCallable(
            name,
            argAsts.map(a => rootTypeOf(a).getOrElse(Defines.Any)),
            Set(CallableDecl.Function, CallableDecl.Event, CallableDecl.Error)
          ) match {
            case Some(decl) =>
              val call = callNode(
                node,
                node.code,
                name,
                decl.fullName,
                DispatchTypes.STATIC_DISPATCH,
                Some(decl.signature),
                Some(returnTypeFromSignature(decl.signature))
              )
              callAst(call, argAsts)
            case None if scope.lookupVariable(name).isDefined =>
              // call through a function-typed variable: the target is unknown, but the variable's type carries
              // the signature and therefore the return type
              val receiver  = astForIdentifier(callee)
              val signature = rootTypeOf(receiver).flatMap(SolidityDefines.functionTypeSignature)
              val call      = callNode(
                node,
                node.code,
                name,
                Defines.DynamicCallUnknownFullName,
                DispatchTypes.DYNAMIC_DISPATCH,
                Some(signature.getOrElse("")),
                Some(signature.map(SolidityDefines.returnTypeOfSignature).getOrElse(Defines.Any))
              )
              callAst(call, argAsts, receiver = Some(receiver))
            case None
                if scope
                  .isKnownType(name) || scope.nestedTypeFullName(name).isDefined || name.headOption.exists(_.isUpper) =>
              // `IERC20(addr)`, `MyStruct(1, 2)`, `Price.wrap(x)`: a conversion to (or construction of) a type
              astForCast(node, scope.nestedTypeFullName(name).getOrElse(name), argAsts)
            case None =>
              val call = callNode(
                node,
                node.code,
                name,
                s"${Defines.UnresolvedNamespace}.$name:${Defines.UnresolvedSignature}(${args.size})",
                DispatchTypes.STATIC_DISPATCH,
                Some(""),
                Some(Defines.Any)
              )
              callAst(call, argAsts)
          }
        }

      case MemberAccess =>
        astForMemberCall(node, callee, args.size, argAsts)

      case _ =>
        // e.g. `(cond ? f : g)(x)` or a call on another call's result
        val receiver = astForExpression(callee)
        val call     = callNode(
          node,
          node.code,
          callee.code,
          Defines.DynamicCallUnknownFullName,
          DispatchTypes.DYNAMIC_DISPATCH,
          Some(""),
          Some(Defines.Any)
        )
        callAst(call, argAsts, receiver = Some(receiver))
    }
  }

  /** `emit E(..)` / `revert Err(..)`: a call resolved against the events or errors of the contract. */
  protected def astForCallTo(call: SolidityNodeInfo, kinds: Set[String], code: String): Ast = {
    val callee = nullSafeNodeInfo(call.field(ParserKeys.Expression))
    val args   = call.arr(ParserKeys.Arguments).map(createNodeInfo)
    val name   = callee.node match {
      case Identifier   => callee.str(ParserKeys.Name).getOrElse(callee.code)
      case MemberAccess => callee.str(ParserKeys.MemberName).getOrElse(callee.code)
      case _            => callee.code
    }
    lazy val argAsts          = args.map(astForExpression)
    val (fullName, signature) =
      scope.lookupCallable(name, argAsts.map(a => rootTypeOf(a).getOrElse(Defines.Any)), kinds) match {
        case Some(decl) => (decl.fullName, decl.signature)
        case None       =>
          val owner = callee.node match {
            case MemberAccess =>
              callee
                .field(ParserKeys.Expression)
                .map(createNodeInfo)
                .flatMap(_.str(ParserKeys.Name))
                .getOrElse(Defines.UnresolvedNamespace)
            case _ => Defines.UnresolvedNamespace
          }
          (s"$owner.$name:${Defines.UnresolvedSignature}(${args.size})", "")
      }
    val callNode_ =
      callNode(call, code, name, fullName, DispatchTypes.STATIC_DISPATCH, Some(signature), Some(SolidityDefines.Void))
    callAst(callNode_, argAsts)
  }

  private def astForMemberCall(
    node: SolidityNodeInfo,
    callee: SolidityNodeInfo,
    argCount: Int,
    argAsts: => Seq[Ast]
  ): Ast = {
    val base       = nullSafeNodeInfo(callee.field(ParserKeys.Expression))
    val memberName = callee.str(ParserKeys.MemberName).getOrElse("")
    // `bytes.concat(..)`: the parser gives the base as a type name rather than an identifier
    val baseName =
      if (is(base, Identifier) || is(base, ElementaryTypeName)) base.str(ParserKeys.Name).getOrElse("") else ""
    val baseIsVariable =
      baseName.nonEmpty && (scope.lookupVariable(baseName).isDefined || scope.isStateVariable(baseName))

    def unresolved(owner: String) = s"$owner.$memberName:${Defines.UnresolvedSignature}($argCount)"

    if (baseName == "abi" && !baseIsVariable) {
      val call = callNode(
        node,
        node.code,
        memberName,
        SolidityDefines.builtin(s"abi.$memberName"),
        DispatchTypes.STATIC_DISPATCH,
        Some(""),
        Some(SolidityDefines.AbiFunctions.getOrElse(memberName, Defines.Any))
      )
      callAst(call, argAsts)
    } else if (baseName == "this" && !baseIsVariable) {
      val owner = scope.enclosingContract.map(_.fullName).getOrElse(Defines.UnresolvedNamespace)
      val call  = callNode(
        node,
        node.code,
        memberName,
        unresolved(owner),
        DispatchTypes.STATIC_DISPATCH,
        Some(""),
        Some(Defines.Any)
      )
      callAst(call, argAsts, base = Some(astForIdentifier(base)))
    } else if (baseName == "super" && !baseIsVariable) {
      // resolved later against the bases of the enclosing contract (all of them, in order), never the contract itself
      val owner = SolidityDefines.SuperOwner
      val call  = callNode(
        node,
        node.code,
        memberName,
        unresolved(owner),
        DispatchTypes.STATIC_DISPATCH,
        Some(""),
        Some(Defines.Any)
      )
      callAst(call, argAsts, base = Some(astForIdentifier(base)))
    } else if ((baseName == "bytes" || baseName == "string") && !baseIsVariable) {
      // `bytes.concat(a, b)`, `string.concat(a, b)`
      val call = callNode(
        node,
        node.code,
        memberName,
        SolidityDefines.builtin(s"$baseName.$memberName"),
        DispatchTypes.STATIC_DISPATCH,
        Some(""),
        Some(baseName)
      )
      callAst(call, argAsts)
    } else if (memberName == "wrap" && !baseIsVariable && scope.isKnownType(baseName)) {
      // user-defined value type: `Price.wrap(x)` is a conversion to Price
      astForCast(node, scope.nestedTypeFullName(baseName).getOrElse(baseName), argAsts)
    } else if (
      memberName == "unwrap" && !baseIsVariable && scope
        .typeAliasOf(scope.nestedTypeFullName(baseName).getOrElse(baseName))
        .isDefined
    ) {
      // `Price.unwrap(p)` is a conversion to the underlying type
      astForCast(node, scope.typeAliasOf(scope.nestedTypeFullName(baseName).getOrElse(baseName)).get, argAsts)
    } else if (
      baseName.nonEmpty && !baseIsVariable && (scope.isKnownType(baseName) || baseName.headOption.exists(_.isUpper))
    ) {
      // `Lib.f(x)` or `OtherContract.f(x)`: a static call into another type
      val call = callNode(
        node,
        node.code,
        memberName,
        unresolved(baseName),
        DispatchTypes.STATIC_DISPATCH,
        Some(""),
        Some(Defines.Any),
        staticReceiver = Some(baseName)
      )
      callAst(call, argAsts)
    } else {
      // `x.f(y)`: a call on a value. The declared type of `x` decides: a library bound with `using L for T`
      // makes it `L.f(x, y)`; a contract or interface type makes it an external call `T.f(y)` on x; an address
      // or array member becomes a built-in; otherwise it stays dynamic and unresolved.
      val baseAst   = astForExpression(base)
      val baseType  = rootTypeOf(baseAst).getOrElse(Defines.Any)
      val libraries = scope.librariesFor(baseType)
      if (memberName == "unwrap" && argCount == 0 && scope.typeAliasOf(baseType).isDefined) {
        // user-defined value type: `p.unwrap()` is a conversion to the underlying type
        astForCast(node, scope.typeAliasOf(baseType).get, Seq(baseAst))
      } else if (libraries.nonEmpty) {
        // several libraries may be bound to the same type: prefer the one that declares this member
        val library = libraries.find(scope.declaresMethod(_, memberName)).getOrElse(libraries.head)
        val call    = callNode(
          node,
          node.code,
          memberName,
          s"$library.$memberName:${Defines.UnresolvedSignature}(${argCount + 1})",
          DispatchTypes.STATIC_DISPATCH,
          Some(""),
          Some(Defines.Any),
          staticReceiver = Some(library)
        )
        callAst(call, baseAst +: argAsts)
      } else if (isUserType(baseType)) {
        val call = callNode(
          node,
          node.code,
          memberName,
          unresolved(baseType),
          DispatchTypes.DYNAMIC_DISPATCH,
          Some(""),
          Some(Defines.Any)
        )
        callAst(call, argAsts, base = Some(baseAst))
      } else if (SolidityDefines.AddressFunctions.contains(memberName)) {
        val call = callNode(
          node,
          node.code,
          memberName,
          SolidityDefines.builtin(s"address.$memberName"),
          DispatchTypes.DYNAMIC_DISPATCH,
          Some(""),
          Some(SolidityDefines.AddressFunctions(memberName))
        )
        callAst(call, argAsts, base = Some(baseAst))
      } else if (SolidityDefines.ArrayFunctions.contains(memberName)) {
        val call = callNode(
          node,
          node.code,
          memberName,
          SolidityDefines.builtin(s"array.$memberName"),
          DispatchTypes.DYNAMIC_DISPATCH,
          Some(""),
          Some(Defines.Any)
        )
        callAst(call, argAsts, base = Some(baseAst))
      } else {
        val call = callNode(
          node,
          node.code,
          memberName,
          unresolved(Defines.UnresolvedNamespace),
          DispatchTypes.DYNAMIC_DISPATCH,
          Some(""),
          Some(Defines.Any)
        )
        callAst(call, argAsts, base = Some(baseAst))
      }
    }
  }

  /** A contract, interface, library or struct type as opposed to an elementary, mapping, array or function type. */
  private def isUserType(typeFullName: String): Boolean =
    typeFullName != Defines.Any &&
      !SolidityDefines.isElementaryTypeName(typeFullName.split(" ").head) &&
      !typeFullName.startsWith("mapping(") &&
      !typeFullName.endsWith("]") &&
      !typeFullName.startsWith(SolidityDefines.FunctionTypePrefix) &&
      typeFullName != "address payable" &&
      typeFullName.headOption.exists(c => c.isLetter)

  private def astForCast(node: SolidityNodeInfo, typeFullName: String, argAsts: Seq[Ast]): Ast = {
    val call    = operatorCallNode(node, node.code, Operators.cast, Some(typeFullName))
    val typeRef = Ast(typeRefNode(node, typeFullName, typeFullName))
    callAst(call, typeRef +: argAsts)
  }

  /** `new C(args)` is `C.<init>`; `new T[](n)` is `<operator>.alloc`. */
  private def astForNew(newExpr: SolidityNodeInfo, argAsts: Seq[Ast], code: String): Ast = {
    val typeName     = nullSafeNodeInfo(newExpr.field(ParserKeys.TypeName))
    val typeFullName = typeFullNameFor(typeName)
    typeName.node match {
      case UserDefinedTypeName =>
        val call = callNode(
          newExpr,
          code,
          SolidityDefines.ConstructorName,
          s"$typeFullName.${SolidityDefines.ConstructorName}:${Defines.UnresolvedSignature}(${argAsts.size})",
          DispatchTypes.STATIC_DISPATCH,
          Some(""),
          Some(typeFullName)
        )
        callAst(call, argAsts)
      case _ =>
        callAst(operatorCallNode(newExpr, code, Operators.alloc, Some(typeFullName)), argAsts)
    }
  }

  private def returnTypeFromSignature(signature: String): String = {
    val index = signature.indexOf('(')
    if (signature.startsWith("(")) {
      // tuple return type `(a,b)(params)`: find the matching close paren
      val close = signature.indexOf(")(")
      if (close > 0) signature.substring(0, close + 1) else Defines.Any
    } else if (index > 0) signature.substring(0, index)
    else Defines.Any
  }
}
