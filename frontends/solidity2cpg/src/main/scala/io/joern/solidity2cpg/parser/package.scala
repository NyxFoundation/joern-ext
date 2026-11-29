package io.joern.solidity2cpg

import io.joern.solidity2cpg.parser.SolidityJsonAst.SolidityNode
import io.joern.x2cpg.astgen.BaseNodeInfo
import ujson.Value

package object parser {

  /** One JSON node with its kind, source text and position. Positions are 1-based lines and 1-based columns. */
  case class SolidityNodeInfo(
    node: SolidityNode,
    json: Value,
    code: String,
    lineNumber: Option[Int],
    columnNumber: Option[Int],
    lineNumberEnd: Option[Int],
    columnNumberEnd: Option[Int]
  ) extends BaseNodeInfo[SolidityNode] {

    /** The JSON object at `key`, if present and not null. */
    def field(key: String): Option[Value] = json.obj.get(key).filterNot(_.isNull)

    def str(key: String): Option[String] = field(key).flatMap(_.strOpt)

    def bool(key: String): Boolean = field(key).flatMap(_.boolOpt).getOrElse(false)

    def arr(key: String): Seq[Value] = field(key).map(_.arr.toSeq).getOrElse(Seq.empty)
  }

  object ParserKeys {
    val Type                = "type"
    val Loc                 = "loc"
    val Range               = "range"
    val Name                = "name"
    val Children            = "children"
    val SubNodes            = "subNodes"
    val Kind                = "kind"
    val BaseContracts       = "baseContracts"
    val BaseName            = "baseName"
    val NamePath            = "namePath"
    val Variables           = "variables"
    val InitialValue        = "initialValue"
    val TypeName            = "typeName"
    val Parameters          = "parameters"
    val ReturnParameters    = "returnParameters"
    val ParameterTypes      = "parameterTypes"
    val ReturnTypes         = "returnTypes"
    val Modifiers           = "modifiers"
    val Body                = "body"
    val Visibility          = "visibility"
    val StateMutability     = "stateMutability"
    val IsConstructor       = "isConstructor"
    val IsFallback          = "isFallback"
    val IsReceiveEther      = "isReceiveEther"
    val IsVirtual           = "isVirtual"
    val Override            = "override"
    val Members             = "members"
    val Statements          = "statements"
    val Expression          = "expression"
    val Condition           = "condition"
    val TrueBody            = "trueBody"
    val FalseBody           = "falseBody"
    val InitExpression      = "initExpression"
    val ConditionExpression = "conditionExpression"
    val LoopExpression      = "loopExpression"
    val Arguments           = "arguments"
    val Names               = "names"
    val Left                = "left"
    val Right               = "right"
    val Operator            = "operator"
    val SubExpression       = "subExpression"
    val IsPrefix            = "isPrefix"
    val TrueExpression      = "trueExpression"
    val FalseExpression     = "falseExpression"
    val Base                = "base"
    val Index               = "index"
    val IndexStart          = "indexStart"
    val IndexEnd            = "indexEnd"
    val MemberName          = "memberName"
    val Components          = "components"
    val IsArray             = "isArray"
    val Number              = "number"
    val Subdenomination     = "subdenomination"
    val Value               = "value"
    val EventCall           = "eventCall"
    val RevertCall          = "revertCall"
    val Block               = "block"
    val CatchClauses        = "catchClauses"
    val KeyType             = "keyType"
    val ValueType           = "valueType"
    val BaseTypeName        = "baseTypeName"
    val Length              = "length"
    val StorageLocation     = "storageLocation"
    val Path                = "path"
    val UnitAlias           = "unitAlias"
    val SymbolAliases       = "symbolAliases"
    val Operations          = "operations"
    val FunctionName        = "functionName"
    val Cases               = "cases"
    val Default             = "default"
    val Pre                 = "pre"
    val Post                = "post"
    val ReturnArguments     = "returnArguments"
    val Definition          = "definition"
    val LibraryName         = "libraryName"
    val Identifier          = "identifier"
  }
}
