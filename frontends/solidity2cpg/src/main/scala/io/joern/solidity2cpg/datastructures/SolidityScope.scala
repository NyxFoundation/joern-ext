package io.joern.solidity2cpg.datastructures

import io.joern.x2cpg.datastructures.{Scope, ScopeElement}
import io.shiftleft.codepropertygraph.generated.nodes.{DeclarationNew, NewLocal, NewMethodParameterIn}

import scala.collection.mutable

sealed trait ScopeType

/** A function-like declaration of a contract: function, modifier, event or error. */
final case class CallableDecl(name: String, fullName: String, signature: String, paramCount: Int, kind: String)

object CallableDecl {
  val Function = "function"
  val Modifier = "modifier"
  val Event    = "event"
  val Error    = "error"
}

/** The declarations of one source file that are visible everywhere in it. */
final case class FileScope(
  namespaceFullName: String,
  functions: mutable.Map[String, List[CallableDecl]] = mutable.Map.empty,
  types: mutable.Set[String] = mutable.Set.empty,
  /** contract name -> (base contract names, state variable name -> type) */
  contracts: mutable.Map[String, (List[String], Map[String, String])] = mutable.Map.empty,
  /** contract or library name -> the method names it declares */
  contractMethods: mutable.Map[String, Set[String]] = mutable.Map.empty,
  /** `using L for T` at file level: type full name (or `*`) -> libraries */
  usingFor: mutable.Map[String, List[String]] = mutable.Map.empty,
  constants: mutable.Set[String] = mutable.Set.empty,
  /** `type Price is uint128;` -> Price -> uint128 (file level, and qualified for contract-level ones) */
  typeAliases: mutable.Map[String, String] = mutable.Map.empty
) extends ScopeType

final case class ContractScope(
  name: String,
  fullName: String,
  kind: String,
  baseContracts: List[String],
  members: mutable.Map[String, String] = mutable.Map.empty,
  callables: mutable.Map[String, List[CallableDecl]] = mutable.Map.empty,
  nestedTypes: mutable.Set[String] = mutable.Set.empty,
  /** `using L for T` inside the contract: type full name (or `*`) -> libraries */
  usingFor: mutable.Map[String, List[String]] = mutable.Map.empty
) extends ScopeType

final case class MethodScope(fullName: String) extends ScopeType

case object BlockScope extends ScopeType

class SolidityScope extends Scope[String, DeclarationNew, ScopeType] {

  def enclosingFile: Option[FileScope] = stack.collectFirst { case ScopeElement(f: FileScope, _) => f }

  def enclosingContract: Option[ContractScope] = stack.collectFirst { case ScopeElement(c: ContractScope, _) => c }

  def enclosingMethodFullName: Option[String] = stack.collectFirst { case ScopeElement(m: MethodScope, _) =>
    m.fullName
  }

  def isStateVariable(name: String): Boolean = enclosingContract.exists(_.members.contains(name))

  def stateVariableType(name: String): Option[String] = enclosingContract.flatMap(_.members.get(name))

  /** A callable of the enclosing contract with the given name and parameter count, or any with that name when the count
    * does not match (overload resolution by arity only).
    */
  def lookupCallable(name: String, argCount: Int, kinds: Set[String]): Option[CallableDecl] = {
    val inContract = enclosingContract.flatMap(_.callables.get(name)).getOrElse(Nil)
    val inFile     = enclosingFile.flatMap(_.functions.get(name)).getOrElse(Nil)
    val all        = (inContract ++ inFile).filter(c => kinds.contains(c.kind))
    all.find(_.paramCount == argCount).orElse(Option.when(all.size == 1)(all.head))
  }

  def lookupModifier(name: String): Option[CallableDecl] =
    enclosingContract.flatMap(_.callables.get(name)).getOrElse(Nil).find(_.kind == CallableDecl.Modifier)

  /** True if `name` is a type declared in this file or nested in the enclosing contract. */
  def isKnownType(name: String): Boolean =
    enclosingFile.exists(_.types.contains(name)) || enclosingContract.exists(_.nestedTypes.contains(name))

  def nestedTypeFullName(name: String): Option[String] =
    enclosingContract.filter(_.nestedTypes.contains(name)).map(c => s"${c.fullName}.$name")

  /** True if `typeName` is a contract or library in this file that declares a method called `methodName`. */
  def declaresMethod(typeName: String, methodName: String): Boolean =
    enclosingFile.exists(_.contractMethods.get(typeName).exists(_.contains(methodName)))

  /** Libraries attached to `typeFullName` with `using L for T` (contract first, then file), `*` included. */
  def librariesFor(typeFullName: String): List[String] = {
    val tables = scope_usingTables
    tables.flatMap(t => t.getOrElse(typeFullName, Nil) ++ t.getOrElse("*", Nil)).distinct
  }

  private def scope_usingTables: List[mutable.Map[String, List[String]]] =
    enclosingContract.map(_.usingFor).toList ++ enclosingFile.map(_.usingFor).toList

  /** True if the enclosing contract inherits from a contract that is not declared in this file. */
  def hasBaseOutsideFile: Boolean = (enclosingContract, enclosingFile) match {
    case (Some(c), Some(f)) => c.baseContracts.exists(b => !f.contracts.contains(b))
    case _                  => false
  }

  /** The underlying type of a user-defined value type, by its (possibly qualified) name. */
  def typeAliasOf(typeFullName: String): Option[String] = enclosingFile.flatMap(_.typeAliases.get(typeFullName))

  def isFileLevelName(name: String): Boolean =
    enclosingFile.exists(f => f.functions.contains(name) || f.constants.contains(name))

  def typeOfVariable(decl: DeclarationNew): String = decl match {
    case local: NewLocal             => local.typeFullName
    case param: NewMethodParameterIn => param.typeFullName
    case _                           => io.joern.x2cpg.Defines.Any
  }
}
