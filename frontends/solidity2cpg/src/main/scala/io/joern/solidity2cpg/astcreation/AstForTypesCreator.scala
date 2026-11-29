package io.joern.solidity2cpg.astcreation

import io.joern.solidity2cpg.SolidityDefines
import io.joern.solidity2cpg.parser.SolidityJsonAst.*
import io.joern.solidity2cpg.parser.{ParserKeys, SolidityNodeInfo}
import io.joern.x2cpg.{Defines, ValidationMode}

trait AstForTypesCreator(implicit withSchemaValidation: ValidationMode) { this: AstCreator =>

  /** The TYPE_FULL_NAME for a `TypeName` node. */
  protected def typeFullNameFor(typeName: SolidityNodeInfo): String = typeName.node match {
    case ElementaryTypeName =>
      val name = typeName.str(ParserKeys.Name).getOrElse(Defines.Any)
      val base = SolidityDefines.normalizeElementaryType(name)
      if (base == "address" && typeName.str(ParserKeys.StateMutability).contains("payable")) "address payable"
      else base
    case UserDefinedTypeName =>
      val namePath = typeName.str(ParserKeys.NamePath).getOrElse(Defines.Any)
      if (namePath.contains(".")) namePath else scope.nestedTypeFullName(namePath).getOrElse(namePath)
    case Mapping =>
      val key   = typeName.field(ParserKeys.KeyType).map(createNodeInfo).map(typeFullNameFor).getOrElse(Defines.Any)
      val value = typeName.field(ParserKeys.ValueType).map(createNodeInfo).map(typeFullNameFor).getOrElse(Defines.Any)
      s"mapping($key=>$value)"
    case ArrayTypeName =>
      val base = typeName.field(ParserKeys.BaseTypeName).map(createNodeInfo).map(typeFullNameFor).getOrElse(Defines.Any)
      val length = typeName.field(ParserKeys.Length).map(createNodeInfo).map(_.code).getOrElse("")
      s"$base[$length]"
    case FunctionTypeName =>
      // `function(bytes32,bytes32) view returns (bytes32)` becomes `function:bytes32(bytes32,bytes32)`, so a call
      // through a variable of this type can recover its signature and its return type
      val params  = typeName.arr(ParserKeys.ParameterTypes).map(createNodeInfo).map(typeFullNameOfDeclaration).toList
      val returns = typeName.arr(ParserKeys.ReturnTypes).map(createNodeInfo).map(typeFullNameOfDeclaration).toList
      s"${SolidityDefines.FunctionTypePrefix}${signatureOf(params, returns)}"
    case _ => Defines.Any
  }

  protected def typeFullNameFor(typeName: Option[SolidityNodeInfo]): String =
    typeName.map(typeFullNameFor).getOrElse(Defines.Any)

  protected def typeFullNameOfDeclaration(variable: SolidityNodeInfo): String =
    typeFullNameFor(variable.field(ParserKeys.TypeName).map(createNodeInfo))

  /** The return type of a function from its return parameters: `void`, the single type, or a tuple. */
  protected def returnTypeFullName(returnParameters: Seq[SolidityNodeInfo]): String = {
    returnParameters.map(typeFullNameOfDeclaration) match {
      case Seq()       => SolidityDefines.Void
      case Seq(single) => single
      case many        => many.mkString("(", ",", ")")
    }
  }

  protected def signatureFor(parameters: Seq[SolidityNodeInfo], returnParameters: Seq[SolidityNodeInfo]): String =
    s"${returnTypeFullName(returnParameters)}(${parameters.map(typeFullNameOfDeclaration).mkString(",")})"

  /** `<returnType>(<paramTypes>)` from types that are already resolved. */
  protected def signatureOf(paramTypes: List[String], returnTypes: List[String]): String = {
    val returnType = returnTypes match {
      case Nil           => SolidityDefines.Void
      case single :: Nil => single
      case many          => many.mkString("(", ",", ")")
    }
    s"$returnType(${paramTypes.mkString(",")})"
  }
}
