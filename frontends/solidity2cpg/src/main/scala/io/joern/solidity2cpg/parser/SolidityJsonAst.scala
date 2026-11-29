package io.joern.solidity2cpg.parser

/** The node kinds of the `@solidity-parser/parser` JSON AST (its `type` field). */
object SolidityJsonAst {

  sealed trait SolidityNode {
    def name: String
  }

  sealed abstract class KnownNode extends SolidityNode {
    override val name: String = getClass.getSimpleName.stripSuffix("$")
  }

  final case class Unknown(override val name: String) extends SolidityNode

  case object SourceUnit                   extends KnownNode
  case object PragmaDirective              extends KnownNode
  case object ImportDirective              extends KnownNode
  case object ContractDefinition           extends KnownNode
  case object InheritanceSpecifier         extends KnownNode
  case object StateVariableDeclaration     extends KnownNode
  case object UsingForDeclaration          extends KnownNode
  case object StructDefinition             extends KnownNode
  case object ModifierDefinition           extends KnownNode
  case object ModifierInvocation           extends KnownNode
  case object FunctionDefinition           extends KnownNode
  case object EventDefinition              extends KnownNode
  case object CustomErrorDefinition        extends KnownNode
  case object RevertStatement              extends KnownNode
  case object EnumValue                    extends KnownNode
  case object EnumDefinition               extends KnownNode
  case object VariableDeclaration          extends KnownNode
  case object UserDefinedTypeName          extends KnownNode
  case object Mapping                      extends KnownNode
  case object ArrayTypeName                extends KnownNode
  case object FunctionTypeName             extends KnownNode
  case object Block                        extends KnownNode
  case object ExpressionStatement          extends KnownNode
  case object IfStatement                  extends KnownNode
  case object WhileStatement               extends KnownNode
  case object ForStatement                 extends KnownNode
  case object InlineAssemblyStatement      extends KnownNode
  case object DoWhileStatement             extends KnownNode
  case object ContinueStatement            extends KnownNode
  case object Break                        extends KnownNode
  case object Continue                     extends KnownNode
  case object BreakStatement               extends KnownNode
  case object ReturnStatement              extends KnownNode
  case object EmitStatement                extends KnownNode
  case object ThrowStatement               extends KnownNode
  case object VariableDeclarationStatement extends KnownNode
  case object ElementaryTypeName           extends KnownNode
  case object FunctionCall                 extends KnownNode
  case object AssemblyBlock                extends KnownNode
  case object AssemblyCall                 extends KnownNode
  case object AssemblyLocalDefinition      extends KnownNode
  case object AssemblyAssignment           extends KnownNode
  case object AssemblyStackAssignment      extends KnownNode
  case object LabelDefinition              extends KnownNode
  case object AssemblySwitch               extends KnownNode
  case object AssemblyCase                 extends KnownNode
  case object AssemblyFunctionDefinition   extends KnownNode
  case object AssemblyFor                  extends KnownNode
  case object AssemblyIf                   extends KnownNode
  case object TupleExpression              extends KnownNode
  case object NameValueExpression          extends KnownNode
  case object BooleanLiteral               extends KnownNode
  case object NumberLiteral                extends KnownNode
  case object Identifier                   extends KnownNode
  case object BinaryOperation              extends KnownNode
  case object UnaryOperation               extends KnownNode
  case object NewExpression                extends KnownNode
  case object Conditional                  extends KnownNode
  case object StringLiteral                extends KnownNode
  case object HexLiteral                   extends KnownNode
  case object HexNumber                    extends KnownNode
  case object DecimalNumber                extends KnownNode
  case object MemberAccess                 extends KnownNode
  case object IndexAccess                  extends KnownNode
  case object IndexRangeAccess             extends KnownNode
  case object NameValueList                extends KnownNode
  case object UncheckedStatement           extends KnownNode
  case object TryStatement                 extends KnownNode
  case object CatchClause                  extends KnownNode
  case object FileLevelConstant            extends KnownNode
  case object AssemblyMemberAccess         extends KnownNode
  case object TypeDefinition               extends KnownNode

  private val all: Map[String, SolidityNode] = Seq(
    SourceUnit,
    PragmaDirective,
    ImportDirective,
    ContractDefinition,
    InheritanceSpecifier,
    StateVariableDeclaration,
    UsingForDeclaration,
    StructDefinition,
    ModifierDefinition,
    ModifierInvocation,
    FunctionDefinition,
    EventDefinition,
    CustomErrorDefinition,
    RevertStatement,
    EnumValue,
    EnumDefinition,
    VariableDeclaration,
    UserDefinedTypeName,
    Mapping,
    ArrayTypeName,
    FunctionTypeName,
    Block,
    ExpressionStatement,
    IfStatement,
    WhileStatement,
    ForStatement,
    InlineAssemblyStatement,
    DoWhileStatement,
    ContinueStatement,
    Break,
    Continue,
    BreakStatement,
    ReturnStatement,
    EmitStatement,
    ThrowStatement,
    VariableDeclarationStatement,
    ElementaryTypeName,
    FunctionCall,
    AssemblyBlock,
    AssemblyCall,
    AssemblyLocalDefinition,
    AssemblyAssignment,
    AssemblyStackAssignment,
    LabelDefinition,
    AssemblySwitch,
    AssemblyCase,
    AssemblyFunctionDefinition,
    AssemblyFor,
    AssemblyIf,
    TupleExpression,
    NameValueExpression,
    BooleanLiteral,
    NumberLiteral,
    Identifier,
    BinaryOperation,
    UnaryOperation,
    NewExpression,
    Conditional,
    StringLiteral,
    HexLiteral,
    HexNumber,
    DecimalNumber,
    MemberAccess,
    IndexAccess,
    IndexRangeAccess,
    NameValueList,
    UncheckedStatement,
    TryStatement,
    CatchClause,
    FileLevelConstant,
    AssemblyMemberAccess,
    TypeDefinition
  ).map(n => n.name -> n).toMap

  def fromString(typeName: String): SolidityNode = all.getOrElse(typeName, Unknown(typeName))
}
