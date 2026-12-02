package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.SolidityDefines
import io.joern.solidity2cpg.datastructures.{BlockScope, CallableDecl, ContractScope, FileScope, MethodScope}
import io.joern.solidity2cpg.parser.SolidityJsonAst.*
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityNodeInfo}
import io.joern.x2cpg.{Ast, Defines, ValidationMode}
import io.shiftleft.codepropertygraph.generated.{
  DispatchTypes,
  EvaluationStrategies,
  ModifierTypes,
  NodeTypes,
  Operators
}
import io.shiftleft.codepropertygraph.generated.nodes.{NewMethod, NewModifier, NewTypeDecl}

trait AstForDeclarationsCreator(implicit withSchemaValidation: ValidationMode) { this: AstCreator =>

  /** Registers everything declared at file level so that forward references resolve. */
  protected def collectFileDeclarations(sourceUnit: SolidityNodeInfo, fileScope: FileScope): Unit = {
    sourceUnit.arr(ParserKeys.Children).map(createNodeInfo).foreach { child =>
      child.node match {
        case ContractDefinition =>
          child.str(ParserKeys.Name).foreach { contractName =>
            fileScope.types.add(contractName)
            val bases = child
              .arr(ParserKeys.BaseContracts)
              .map(createNodeInfo)
              .flatMap(_.field(ParserKeys.BaseName).map(createNodeInfo).flatMap(_.str(ParserKeys.NamePath)))
              .toList
            val members = child
              .arr(ParserKeys.SubNodes)
              .map(createNodeInfo)
              .filter(is(_, StateVariableDeclaration))
              .flatMap(_.arr(ParserKeys.Variables).map(createNodeInfo))
              .flatMap(v => v.str(ParserKeys.Name).map(n => n -> typeFullNameOfDeclaration(v)))
              .toMap
            fileScope.contracts(contractName) = (bases, members)
            fileScope.contractMethods(contractName) = child
              .arr(ParserKeys.SubNodes)
              .map(createNodeInfo)
              .filter(is(_, FunctionDefinition))
              .flatMap(_.str(ParserKeys.Name))
              .toSet
          }
        case StructDefinition | EnumDefinition =>
          child.str(ParserKeys.Name).foreach { typeName =>
            fileScope.types.add(typeName)
            if (is(child, StructDefinition)) fileScope.structMembers(typeName) = structMemberTypes(child)
          }
        case FunctionDefinition | EventDefinition | CustomErrorDefinition =>
          callableDeclFor(child, prefix = "").foreach { decl =>
            fileScope.functions.updateWith(decl.name)(existing => Some(decl :: existing.getOrElse(Nil)))
          }
        case UsingForDeclaration => recordUsingFor(child, fileScope.usingFor)
        case FileLevelConstant   => child.str(ParserKeys.Name).foreach(fileScope.constants.add)
        case TypeDefinition      =>
          for {
            name       <- child.str(ParserKeys.Name)
            definition <- child.field(ParserKeys.Definition).map(createNodeInfo)
          } fileScope.typeAliases(name) = typeFullNameFor(definition)
          child.str(ParserKeys.Name).foreach(fileScope.types.add)
        case ImportDirective =>
          child.arr(ParserKeys.SymbolAliases).foreach { alias =>
            val names = alias.arr.flatMap(_.strOpt)
            names.lastOption.orElse(names.headOption).foreach(fileScope.types.add)
          }
        case _ =>
      }
    }
  }

  /** `using L for T;` / `using L for *;` (the `using {f, g} for T` form names functions, not a library: skipped) */
  private def recordUsingFor(
    node: SolidityNodeInfo,
    table: scala.collection.mutable.Map[String, List[String]]
  ): Unit = {
    node.str(ParserKeys.LibraryName).filter(_.nonEmpty).foreach { library =>
      val target = node.field(ParserKeys.TypeName).map(createNodeInfo).map(typeFullNameFor).getOrElse("*")
      table.updateWith(target)(existing => Some((existing.getOrElse(Nil) :+ library).distinct))
    }
  }

  private def callableDeclFor(node: SolidityNodeInfo, prefix: String): Option[CallableDecl] = {
    val parameters = node.arr(ParserKeys.Parameters).map(createNodeInfo)
    val returns    = node.arr(ParserKeys.ReturnParameters).map(createNodeInfo)
    node.node match {
      case FunctionDefinition =>
        val name      = functionName(node)
        val signature = signatureFor(parameters, returns)
        Some(CallableDecl(name, s"$prefix$name:$signature", signature, parameters.size, CallableDecl.Function))
      case ModifierDefinition =>
        val name      = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
        val signature = signatureFor(parameters, Nil)
        Some(CallableDecl(name, s"$prefix$name:$signature", signature, parameters.size, CallableDecl.Modifier))
      case EventDefinition =>
        val name      = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
        val signature = signatureFor(parameters, Nil)
        Some(CallableDecl(name, s"$prefix$name:$signature", signature, parameters.size, CallableDecl.Event))
      case CustomErrorDefinition =>
        val name      = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
        val signature = signatureFor(parameters, Nil)
        Some(CallableDecl(name, s"$prefix$name:$signature", signature, parameters.size, CallableDecl.Error))
      case _ => None
    }
  }

  protected def functionName(node: SolidityNodeInfo): String = {
    if (node.bool(ParserKeys.IsConstructor)) SolidityDefines.ConstructorName
    else if (node.bool(ParserKeys.IsFallback)) SolidityDefines.FallbackName
    else if (node.bool(ParserKeys.IsReceiveEther)) SolidityDefines.ReceiveName
    else node.str(ParserKeys.Name).filter(_.nonEmpty).getOrElse(SolidityDefines.FallbackName)
  }

  protected def astForSourceUnitChild(node: SolidityNodeInfo): Seq[Ast] = node.node match {
    case PragmaDirective       => Nil
    case ImportDirective       => astsForImport(node)
    case ContractDefinition    => astForContract(node) :: Nil
    case StructDefinition      => astForStruct(node) :: Nil
    case EnumDefinition        => astForEnum(node) :: Nil
    case TypeDefinition        => astForTypeDefinition(node) :: Nil
    case FunctionDefinition    => astForFunction(node) :: Nil
    case EventDefinition       => astForEventOrError(node, CallableDecl.Event) :: Nil
    case CustomErrorDefinition => astForEventOrError(node, CallableDecl.Error) :: Nil
    case FileLevelConstant     => astForFileLevelConstant(node)
    case UsingForDeclaration   => Nil
    case _                     => notHandledYet(node) :: Nil
  }

  private def astsForImport(node: SolidityNodeInfo): Seq[Ast] = {
    val path    = node.str(ParserKeys.Path).getOrElse("")
    val aliases = node.arr(ParserKeys.SymbolAliases).map(_.arr.flatMap(_.strOpt).toList)
    if (aliases.isEmpty) {
      val importedAs = node.str(ParserKeys.UnitAlias).getOrElse(path)
      Seq(Ast(newImportNode(node.code, path, importedAs, node, isModuleImport = true, isExplicit = true)))
    } else {
      aliases.map {
        case symbol :: alias :: Nil => Ast(newImportNode(node.code, s"$path:$symbol", alias, node, isExplicit = true))
        case symbol :: Nil          => Ast(newImportNode(node.code, s"$path:$symbol", symbol, node, isExplicit = true))
        case _                      => Ast(newImportNode(node.code, path, path, node, isExplicit = true))
      }
    }
  }

  /** File-level constants become members of a synthetic `<global>` type declaration. */
  private def astForFileLevelConstant(node: SolidityNodeInfo): Seq[Ast] = {
    val name         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val typeFullName = typeFullNameOfDeclaration(node)
    val member       = memberNode(node, name, node.code, typeFullName)
    scope.enclosingFile.foreach(_.types)
    Seq(Ast(member))
  }

  protected def astForContract(node: SolidityNodeInfo): Ast = {
    val name          = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val kind          = node.str(ParserKeys.Kind).getOrElse("contract")
    val baseContracts = node
      .arr(ParserKeys.BaseContracts)
      .map(createNodeInfo)
      .flatMap(_.field(ParserKeys.BaseName).map(createNodeInfo).flatMap(_.str(ParserKeys.NamePath)))
      .toList
    val (parentType, parentFullName) = astParentInfo
    val typeDecl                     = typeDeclNode(
      node = node,
      name = name,
      fullName = name,
      filename = relativeFileName,
      code = s"$kind $name",
      astParentType = parentType,
      astParentFullName = parentFullName,
      inherits = baseContracts
    )

    val subNodes      = node.arr(ParserKeys.SubNodes).map(createNodeInfo)
    val contractScope = ContractScope(name, name, kind, baseContracts)
    // state variables inherited from base contracts declared in this file
    inheritedMembers(baseContracts).foreach { case (memberName, typeFullName) =>
      contractScope.members(memberName) = typeFullName
    }
    // A contract's declarations are visible throughout it whatever order they are written in, so the types it
    // declares have to be registered before anything that could name one. Building a signature first gives
    // `Bytes32ToAddressMap` where the method node later says `EnumerableMap.Bytes32ToAddressMap`, and a call
    // resolved through that signature then names a method no node has.
    subNodes.foreach { sub =>
      sub.node match {
        case StructDefinition | EnumDefinition | TypeDefinition =>
          sub.str(ParserKeys.Name).foreach(contractScope.nestedTypes.add)
        case _ =>
      }
    }
    scope.pushNewScope(contractScope)

    subNodes.foreach { sub =>
      sub.node match {
        case StateVariableDeclaration =>
          sub.arr(ParserKeys.Variables).map(createNodeInfo).foreach { variable =>
            variable.str(ParserKeys.Name).foreach { n =>
              val typeFullName = typeFullNameOfDeclaration(variable)
              contractScope.members(n) = typeFullName
              // a public state variable has a compiler-generated getter: `token()`, `balanceOf(addr)`
              if (variable.str(ParserKeys.Visibility).contains("public")) {
                val (paramTypes, returnType) = getterSignature(typeFullName)
                val signature                = s"$returnType(${paramTypes.mkString(",")})"
                val decl = CallableDecl(n, s"$name.$n:$signature", signature, paramTypes.size, CallableDecl.Function)
                contractScope.callables.updateWith(n)(existing => Some(decl :: existing.getOrElse(Nil)))
              }
            }
          }
        case FunctionDefinition | ModifierDefinition | EventDefinition | CustomErrorDefinition =>
          callableDeclFor(sub, prefix = s"$name.").foreach { decl =>
            contractScope.callables.updateWith(decl.name)(existing => Some(decl :: existing.getOrElse(Nil)))
          }
        case StructDefinition | EnumDefinition | TypeDefinition =>
          if (is(sub, StructDefinition)) {
            for {
              typeName <- sub.str(ParserKeys.Name)
              file     <- scope.enclosingFile
            } file.structMembers(s"$name.$typeName") = structMemberTypes(sub)
          }
          if (is(sub, TypeDefinition)) {
            for {
              typeName   <- sub.str(ParserKeys.Name)
              definition <- sub.field(ParserKeys.Definition).map(createNodeInfo)
              file       <- scope.enclosingFile
            } file.typeAliases(s"$name.$typeName") = typeFullNameFor(definition)
          }
        case UsingForDeclaration => recordUsingFor(sub, contractScope.usingFor)
        case _                   =>
      }
    }

    val memberAsts = subNodes.filter(is(_, StateVariableDeclaration)).flatMap(astsForStateVariable)
    val getterAsts = subNodes.filter(is(_, StateVariableDeclaration)).flatMap(astsForPublicGetters)
    val initAsts   = subNodes.filter(is(_, StateVariableDeclaration)).flatMap(astsForStateVariableInitializer)
    val clinitAst  = Option.when(initAsts.nonEmpty) {
      staticInitMethodAst(
        node,
        initAsts.toList,
        s"$name.${Defines.StaticInitMethodName}:${SolidityDefines.Void}()",
        Some(s"${SolidityDefines.Void}()"),
        SolidityDefines.Void,
        Some(relativeFileName)
      )
    }
    val otherAsts = subNodes.flatMap { sub =>
      sub.node match {
        case StateVariableDeclaration => Nil
        case FunctionDefinition       => astForFunction(sub) :: Nil
        case ModifierDefinition       => astForModifier(sub) :: Nil
        case EventDefinition          => astForEventOrError(sub, CallableDecl.Event) :: Nil
        case CustomErrorDefinition    => astForEventOrError(sub, CallableDecl.Error) :: Nil
        case StructDefinition         => astForStruct(sub) :: Nil
        case EnumDefinition           => astForEnum(sub) :: Nil
        case TypeDefinition           => astForTypeDefinition(sub) :: Nil
        case UsingForDeclaration      => Nil
        case _                        => notHandledYet(sub) :: Nil
      }
    }
    scope.popScope()

    val modifiers = kind match {
      case "abstract"  => Seq(modifierNode(node, ModifierTypes.ABSTRACT))
      case "interface" => Seq(modifierNode(node, ModifierTypes.ABSTRACT))
      case _           => Nil
    }
    Ast(typeDecl)
      .withChildren(memberAsts)
      .withChildren(getterAsts)
      .withChildren(clinitAst.toSeq)
      .withChildren(otherAsts)
      .withChildren(modifiers.map(Ast(_)))
  }

  private def inheritedMembers(baseContracts: List[String]): Map[String, String] = {
    val contracts = scope.enclosingFile.map(_.contracts).getOrElse(scala.collection.mutable.Map.empty)
    val seen      = scala.collection.mutable.LinkedHashSet.empty[String]
    val queue     = scala.collection.mutable.Queue.from(baseContracts)
    var result    = Map.empty[String, String]
    while (queue.nonEmpty) {
      val current = queue.dequeue()
      if (seen.add(current)) {
        contracts.get(current).foreach { case (bases, members) =>
          result = members ++ result
          queue.enqueueAll(bases)
        }
      }
    }
    result
  }

  /** Parameter and return types of the getter of a public state variable: every mapping key and array index becomes a
    * parameter, the innermost value type is returned.
    */
  protected def getterSignature(typeFullName: String): (List[String], String) = {
    var current = typeFullName
    val params  = scala.collection.mutable.ListBuffer.empty[String]
    var done    = false
    while (!done) {
      if (current.startsWith("mapping(") && current.endsWith(")")) {
        val inner = current.stripPrefix("mapping(").stripSuffix(")")
        inner.indexOf("=>") match {
          case -1 => done = true
          case i  =>
            params += inner.substring(0, i)
            current = inner.substring(i + 2)
        }
      } else if (current.endsWith("]")) {
        params += "uint256"
        current = current.substring(0, current.lastIndexOf('['))
      } else done = true
    }
    (params.toList, current)
  }

  /** `uint public total;` also declares `function total() public view returns (uint) { return total; }` */
  private def astsForPublicGetters(node: SolidityNodeInfo): Seq[Ast] = {
    node.arr(ParserKeys.Variables).map(createNodeInfo).filter(_.str(ParserKeys.Visibility).contains("public")).map {
      variable =>
        val name                         = variable.str(ParserKeys.Name).getOrElse(Defines.Unknown)
        val typeFullName                 = typeFullNameOfDeclaration(variable)
        val (paramTypes, returnType)     = getterSignature(typeFullName)
        val signature                    = s"$returnType(${paramTypes.mkString(",")})"
        val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
        val fullName                     = s"$prefix$name:$signature"
        val (parentType, parentFullName) = astParentInfo
        val method                       = methodNode(
          node = variable,
          name = name,
          code = s"function $name() public view returns ($returnType)",
          fullName = fullName,
          signature = Some(signature),
          fileName = relativeFileName,
          astParentType = Some(parentType),
          astParentFullName = Some(parentFullName)
        )
        scope.pushNewScope(MethodScope(fullName))
        val paramAsts = paramTypes.zipWithIndex.map { case (paramType, index) =>
          val paramName = s"key$index"
          val param     = parameterInNode(
            variable,
            paramName,
            s"$paramType $paramName",
            index + 1,
            false,
            EvaluationStrategies.BY_VALUE,
            paramType
          )
          scope.addToScope(paramName, param)
          Ast(param)
        }
        // return this.name[key0][key1]...
        val (valueAst, _) = paramTypes.indices.foldLeft((fieldAccessOnThis(variable, name, typeFullName, name), name)) {
          case ((acc, accCode), index) =>
            val code = s"$accCode[key$index]"
            val ast  = callAst(
              operatorCallNode(variable, code, Operators.indexAccess, Some(Defines.Any)),
              Seq(acc, identifierAstFor(variable, s"key$index", s"key$index", paramTypes(index)))
            )
            (ast, code)
        }
        val returnAst_ = returnAst(returnNode(variable, s"return $name"), Seq(valueAst))
        val bodyAst    = blockAst(blockNode(variable), List(returnAst_))
        scope.popScope()
        val annotations = Seq("view", "getter").map(a => annotationAst(annotationNode(variable, a, a, a), Nil))
        methodAstWithAnnotations(
          method,
          paramAsts,
          bodyAst,
          methodReturnNode(variable, returnType),
          Seq(modifierNode(variable, ModifierTypes.PUBLIC)),
          annotations
        )
    }
  }

  private def astsForStateVariable(node: SolidityNodeInfo): Seq[Ast] = {
    node.arr(ParserKeys.Variables).map(createNodeInfo).map { variable =>
      val name         = variable.str(ParserKeys.Name).getOrElse(Defines.Unknown)
      val typeFullName = typeFullNameOfDeclaration(variable)
      val member       = memberNode(variable, name, variable.code, typeFullName)
      val visibility   = visibilityModifier(variable, variable.str(ParserKeys.Visibility))
      Ast(member).withChildren(visibility.toSeq.map(Ast(_)))
    }
  }

  /** `uint x = 3;` contributes `x = 3` to the static initializer of the contract. */
  private def astsForStateVariableInitializer(node: SolidityNodeInfo): Seq[Ast] = {
    node.arr(ParserKeys.Variables).map(createNodeInfo).flatMap { variable =>
      variable.field(ParserKeys.Expression).map(createNodeInfo).map { init =>
        val name         = variable.str(ParserKeys.Name).getOrElse(Defines.Unknown)
        val typeFullName = typeFullNameOfDeclaration(variable)
        val lhs          = fieldAccessOnThis(variable, name, typeFullName, name)
        val rhs          = astForExpression(init)
        val assignment   = operatorCallNode(
          variable,
          s"$name = ${init.code}",
          io.shiftleft.codepropertygraph.generated.Operators.assignment,
          Some(typeFullName)
        )
        callAst(assignment, Seq(lhs, rhs))
      }
    }
  }

  private def visibilityModifier(node: SolidityNodeInfo, visibility: Option[String]): Option[NewModifier] =
    visibility.flatMap {
      case "public" | "external" | "default" => Some(modifierNode(node, ModifierTypes.PUBLIC))
      case "private"                         => Some(modifierNode(node, ModifierTypes.PRIVATE))
      case "internal"                        => Some(modifierNode(node, ModifierTypes.INTERNAL))
      case _                                 => None
    }

  protected def astForFunction(node: SolidityNodeInfo): Ast = {
    val name                         = functionName(node)
    val parameters                   = node.arr(ParserKeys.Parameters).map(createNodeInfo)
    val returns                      = node.arr(ParserKeys.ReturnParameters).map(createNodeInfo)
    val signature                    = signatureFor(parameters, returns)
    val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
    val fullName                     = s"$prefix$name:$signature"
    val (parentType, parentFullName) = astParentInfo
    val method                       = methodNode(
      node = node,
      name = name,
      code = node.code,
      fullName = fullName,
      signature = Some(signature),
      fileName = relativeFileName,
      astParentType = Some(parentType),
      astParentFullName = Some(parentFullName)
    )
    val body = node.field(ParserKeys.Body).map(createNodeInfo)

    val modifiers = Seq(
      visibilityModifier(node, node.str(ParserKeys.Visibility).orElse(Some("public"))),
      Option.when(node.bool(ParserKeys.IsVirtual))(modifierNode(node, ModifierTypes.VIRTUAL)),
      Option.when(node.bool(ParserKeys.IsConstructor))(modifierNode(node, ModifierTypes.CONSTRUCTOR)),
      Option.when(body.isEmpty)(modifierNode(node, ModifierTypes.ABSTRACT))
    ).flatten
    val annotations = Seq(
      node.str(ParserKeys.StateMutability),
      Option.when(node.field(ParserKeys.Override).isDefined)("override")
    ).flatten.map(name => annotationAst(annotationNode(node, name, name, name), Nil))

    scope.pushNewScope(MethodScope(fullName))
    val paramAsts       = parameters.zipWithIndex.map { case (param, index) => astForParameter(param, index + 1) }
    val returnLocalAsts = returns.flatMap { ret =>
      ret.str(ParserKeys.Name).filter(_.nonEmpty).map { retName =>
        val typeFullName = typeFullNameOfDeclaration(ret)
        val local        = localNode(ret, retName, ret.code, typeFullName)
        scope.addToScope(retName, local)
        Ast(local)
      }
    }
    val modifierCallAsts = node.arr(ParserKeys.Modifiers).map(createNodeInfo).flatMap(astForModifierInvocation)
    val bodyAst          = body match {
      case Some(block) =>
        scope.pushNewScope(BlockScope)
        val statements = block.arr(ParserKeys.Statements).map(createNodeInfo).flatMap(astsForStatement)
        scope.popScope()
        blockAst(blockNode(block), (returnLocalAsts ++ modifierCallAsts ++ statements).toList)
      case None => blockAst(blockNode(node), (returnLocalAsts ++ modifierCallAsts).toList)
    }
    scope.popScope()

    val methodReturn = methodReturnNode(node, returnTypeFullName(returns))
    methodAstWithAnnotations(method, paramAsts, bodyAst, methodReturn, modifiers, annotations)
  }

  protected def astForParameter(param: SolidityNodeInfo, index: Int): Ast = {
    val name         = param.str(ParserKeys.Name).filter(_.nonEmpty).getOrElse(s"<param>$index")
    val typeFullName = typeFullNameOfDeclaration(param)
    val isReference  = param.str(ParserKeys.StorageLocation).contains("storage")
    val paramNode    = parameterInNode(
      node = param,
      name = name,
      code = param.code,
      index = index,
      isVariadic = false,
      evaluationStrategy = if (isReference) EvaluationStrategies.BY_SHARING else EvaluationStrategies.BY_VALUE,
      typeFullName = typeFullName
    )
    scope.addToScope(name, paramNode)
    Ast(paramNode)
  }

  /** `function f() onlyOwner { ... }` is lowered to a call `onlyOwner()` at the start of the body. Invocations that
    * name a base contract are constructor arguments and produce nothing.
    */
  private def astForModifierInvocation(invocation: SolidityNodeInfo): Option[Ast] = {
    val name                  = invocation.str(ParserKeys.Name).getOrElse("")
    val isBaseConstructorCall = scope.enclosingContract.exists(_.baseContracts.contains(name))
    if (name.isEmpty || isBaseConstructorCall) None
    else {
      val args                  = invocation.arr(ParserKeys.Arguments).map(createNodeInfo).map(astForExpression)
      val (fullName, signature) = scope.lookupModifier(name) match {
        case Some(decl) => (decl.fullName, decl.signature)
        case None       => (s"${Defines.UnresolvedNamespace}.$name:${Defines.UnresolvedSignature}(${args.size})", "")
      }
      val call = callNode(
        invocation,
        invocation.code,
        name,
        fullName,
        DispatchTypes.STATIC_DISPATCH,
        Some(signature),
        Some(SolidityDefines.Void)
      )
      Some(callAst(call, args))
    }
  }

  protected def astForModifier(node: SolidityNodeInfo): Ast = {
    val name                         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val parameters                   = node.arr(ParserKeys.Parameters).map(createNodeInfo)
    val signature                    = signatureFor(parameters, Nil)
    val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
    val fullName                     = s"$prefix$name:$signature"
    val (parentType, parentFullName) = astParentInfo
    val method                       = methodNode(
      node = node,
      name = name,
      code = node.code,
      fullName = fullName,
      signature = Some(signature),
      fileName = relativeFileName,
      astParentType = Some(parentType),
      astParentFullName = Some(parentFullName)
    )
    val modifiers = Seq(modifierNode(node, ModifierTypes.INTERNAL), modifierNode(node, ModifierTypes.VIRTUAL)) ++ Option
      .when(node.bool(ParserKeys.IsVirtual))(modifierNode(node, ModifierTypes.VIRTUAL))
      .toSeq
      .take(0)
    val annotations = Seq(annotationAst(annotationNode(node, "modifier", "modifier", "modifier"), Nil))

    scope.pushNewScope(MethodScope(fullName))
    val paramAsts = parameters.zipWithIndex.map { case (param, index) => astForParameter(param, index + 1) }
    val bodyAst   = node.field(ParserKeys.Body).map(createNodeInfo) match {
      case Some(block) =>
        scope.pushNewScope(BlockScope)
        val statements = block.arr(ParserKeys.Statements).map(createNodeInfo).flatMap(astsForStatement)
        scope.popScope()
        blockAst(blockNode(block), statements.toList)
      case None => blockAst(blockNode(node))
    }
    scope.popScope()

    val methodReturn = methodReturnNode(node, SolidityDefines.Void)
    methodAstWithAnnotations(method, paramAsts, bodyAst, methodReturn, modifiers, annotations)
  }

  /** Events and custom errors become method stubs so that `emit E(x)` and `revert Err(x)` resolve. */
  protected def astForEventOrError(node: SolidityNodeInfo, kind: String): Ast = {
    val name                         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val parameters                   = node.arr(ParserKeys.Parameters).map(createNodeInfo)
    val signature                    = signatureFor(parameters, Nil)
    val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
    val fullName                     = s"$prefix$name:$signature"
    val (parentType, parentFullName) = astParentInfo
    val method                       = methodNode(
      node = node,
      name = name,
      code = node.code,
      fullName = fullName,
      signature = Some(signature),
      fileName = relativeFileName,
      astParentType = Some(parentType),
      astParentFullName = Some(parentFullName)
    )
    scope.pushNewScope(MethodScope(fullName))
    val paramAsts = parameters.zipWithIndex.map { case (param, index) => astForParameter(param, index + 1) }
    scope.popScope()
    val annotations  = Seq(annotationAst(annotationNode(node, kind, kind, kind), Nil))
    val methodReturn = methodReturnNode(node, SolidityDefines.Void)
    methodAstWithAnnotations(
      method,
      paramAsts,
      blockAst(blockNode(node)),
      methodReturn,
      Seq(modifierNode(node, ModifierTypes.ABSTRACT)),
      annotations
    )
  }

  /** The declared type of each member of a struct, by name. */
  private def structMemberTypes(node: SolidityNodeInfo): Map[String, String] =
    node
      .arr(ParserKeys.Members)
      .map(createNodeInfo)
      .flatMap(m => m.str(ParserKeys.Name).map(_ -> typeFullNameOfDeclaration(m)))
      .toMap

  protected def astForStruct(node: SolidityNodeInfo): Ast = {
    val name                         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
    val fullName                     = s"$prefix$name"
    val (parentType, parentFullName) = astParentInfo
    val typeDecl                     = typeDeclNode(
      node = node,
      name = name,
      fullName = fullName,
      filename = relativeFileName,
      code = s"struct $name",
      astParentType = parentType,
      astParentFullName = parentFullName
    )
    val members = node.arr(ParserKeys.Members).map(createNodeInfo).map { member =>
      val memberName = member.str(ParserKeys.Name).getOrElse(Defines.Unknown)
      Ast(memberNode(member, memberName, member.code, typeFullNameOfDeclaration(member)))
    }
    Ast(typeDecl).withChildren(members)
  }

  protected def astForEnum(node: SolidityNodeInfo): Ast = {
    val name                         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
    val fullName                     = s"$prefix$name"
    val (parentType, parentFullName) = astParentInfo
    val typeDecl                     = typeDeclNode(
      node = node,
      name = name,
      fullName = fullName,
      filename = relativeFileName,
      code = s"enum $name",
      astParentType = parentType,
      astParentFullName = parentFullName
    )
    val members = node.arr(ParserKeys.Members).map(createNodeInfo).map { member =>
      val memberName = member.str(ParserKeys.Name).getOrElse(Defines.Unknown)
      Ast(memberNode(member, memberName, memberName, fullName))
    }
    Ast(typeDecl).withChildren(members)
  }

  /** `type Price is uint128;` */
  protected def astForTypeDefinition(node: SolidityNodeInfo): Ast = {
    val name                         = node.str(ParserKeys.Name).getOrElse(Defines.Unknown)
    val prefix                       = scope.enclosingContract.map(c => s"${c.fullName}.").getOrElse("")
    val fullName                     = s"$prefix$name"
    val alias                        = node.field(ParserKeys.Definition).map(createNodeInfo).map(typeFullNameFor)
    val (parentType, parentFullName) = astParentInfo
    Ast(
      typeDeclNode(
        node = node,
        name = name,
        fullName = fullName,
        filename = relativeFileName,
        code = node.code,
        astParentType = parentType,
        astParentFullName = parentFullName,
        alias = alias
      )
    )
  }
}
