package io.joern.solidity2cpg.passes

import io.joern.solidity2cpg.SolidityDefines
import io.joern.x2cpg.Defines
import io.shiftleft.codepropertygraph.generated.{Cpg, NodeTypes, Properties, PropertyNames}
import io.shiftleft.codepropertygraph.generated.nodes.{AstNode, Call, Method, TypeDecl}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*

import scala.annotation.tailrec
import scala.collection.mutable

/** Resolves calls that the AST creator could only name by their callee: `f(x)` inside contract `D` where `f` is
  * declared in a base contract, and `L.f(x)` where `L` is a library or contract declared in another file.
  *
  * The AST creator emits `<unresolvedNamespace>.f:<unresolvedSignature>(1)` for the first form and
  * `L.f:<unresolvedSignature>(1)` for the second. This pass walks the inheritance chain (via
  * `inheritsFromTypeFullName`) and rewrites METHOD_FULL_NAME and SIGNATURE when exactly one declaration with the same
  * name and parameter count is found. It runs before the base layers, so it uses AST_PARENT_FULL_NAME instead of
  * CONTAINS edges.
  */
class InheritedCallResolutionPass(cpg: Cpg) extends CpgPass(cpg) {

  private val UnresolvedLocal = s"${Defines.UnresolvedNamespace}."

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    val typeDecls: Map[String, TypeDecl]          = cpg.typeDecl.map(t => t.fullName -> t).toMap
    val methodsByOwner: Map[String, List[Method]] =
      cpg.method.filter(_.astParentType == NodeTypes.TYPE_DECL).toList.groupBy(_.astParentFullName)
    val fileLevelMethods: Map[String, List[Method]] =
      cpg.method.filter(_.astParentType == NodeTypes.NAMESPACE_BLOCK).toList.groupBy(_.name)

    def linearization(start: String): List[String] = {
      val seen  = mutable.LinkedHashSet.empty[String]
      val queue = mutable.Queue(start)
      while (queue.nonEmpty) {
        val current = queue.dequeue()
        if (seen.add(current)) {
          typeDecls.get(current).foreach(_.inheritsFromTypeFullName.foreach(queue.enqueue))
        }
      }
      seen.toList
    }

    def candidates(owners: List[String], name: String, argCount: Int): List[Method] = {
      owners.iterator
        .flatMap(owner => methodsByOwner.getOrElse(owner, Nil))
        .filter(m => m.name == name && m.parameter.size == argCount)
        .toList
    }

    /** The candidate the argument types pick out, when they pick out exactly one.
      *
      * Solidity overloads on parameter types, and a library written over a generic container overloads on nothing else:
      * `EnumerableSet.add(AddressSet, address)` sits beside `add(Bytes32Set, bytes32)` and the call that reaches them
      * through `using EnumerableSet for AddressSet` has the same arity either way. Taking the first is a coin toss the
      * graph then reports as a resolution.
      */
    def bestByArgumentTypes(call: Call, found: List[Method]): Option[Method] = {
      val argTypes = call.argument
        .filter(_.argumentIndex > 0)
        .l
        .sortBy(_.argumentIndex)
        .map(argument => Option(argument.property(Properties.TypeFullName)).getOrElse(""))
      def known(t: String): Boolean = t.nonEmpty && t != Defines.Any
      // a nested type is `Bytes32Set` where it is declared and `EnumerableSet.Bytes32Set` from outside
      def sameType(declared: String, actual: String): Boolean =
        declared == actual || declared.endsWith(s".$actual") || actual.endsWith(s".$declared")
      def score(method: Method): (Boolean, Int) = {
        val pairs = method.parameter.l.sortBy(_.index).map(_.typeFullName).zip(argTypes).filter { case (_, actual) =>
          known(actual)
        }
        (
          pairs.exists { case (declared, actual) => !sameType(declared, actual) },
          pairs.count { case (declared, actual) => sameType(declared, actual) }
        )
      }
      val applicable = found.map(method => method -> score(method)).filterNot(_._2._1)
      val best       = applicable.map(_._2._2).maxOption.getOrElse(0)
      Option.when(best > 0)(applicable.filter(_._2._2 == best).map(_._1)).collect { case only :: Nil => only }
    }

    def resolveTo(call: Call, method: Method): Unit = {
      diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, method.fullName)
      diffGraph.setNodeProperty(call, PropertyNames.Signature, method.signature)
      if (call.typeFullName == Defines.Any) {
        method.methodReturn.typeFullName match {
          case returnType if returnType.nonEmpty && returnType != Defines.Any =>
            diffGraph.setNodeProperty(call, PropertyNames.TypeFullName, returnType)
          case _ =>
        }
      }
    }

    cpg.call.foreach { call =>
      parseUnresolved(call.methodFullName).foreach { case (ownerOpt, name, argCount) =>
        val found = ownerOpt match {
          case Some(SolidityDefines.SuperOwner) =>
            enclosingContract(call).map(c => candidates(linearization(c).drop(1), name, argCount)).getOrElse(Nil)
          case Some(owner) if typeDecls.contains(owner) =>
            candidates(linearization(owner), name, argCount)
          case Some(_) => Nil
          case None    =>
            val local = enclosingContract(call).map(c => candidates(linearization(c), name, argCount)).getOrElse(Nil)
            if (local.nonEmpty) local
            else fileLevelMethods.getOrElse(name, Nil).filter(_.parameter.size == argCount)
        }
        found match {
          case method :: Nil              => resolveTo(call, method)
          case candidates @ (method :: _) =>
            // Several overloads with the same arity: the argument types decide when they can, otherwise the one
            // declared closest in the inheritance chain.
            resolveTo(call, bestByArgumentTypes(call, candidates).getOrElse(method))
          case Nil => // stays unresolved
        }
      }
    }
  }

  /** `<unresolvedNamespace>.f:<unresolvedSignature>(2)` -> (None, f, 2); `L.f:<unresolvedSignature>(2)` -> (Some(L), f,
    * 2)
    */
  private def parseUnresolved(methodFullName: String): Option[(Option[String], String, Int)] = {
    val sigMarker = s":${Defines.UnresolvedSignature}("
    val sigIndex  = methodFullName.indexOf(sigMarker)
    if (sigIndex < 0 || !methodFullName.endsWith(")")) None
    else {
      val prefix   = methodFullName.substring(0, sigIndex)
      val argCount = methodFullName.substring(sigIndex + sigMarker.length, methodFullName.length - 1).toIntOption
      val dot      = prefix.lastIndexOf('.')
      argCount.map { count =>
        if (prefix.startsWith(UnresolvedLocal)) (None, prefix.stripPrefix(UnresolvedLocal), count)
        else if (dot < 0) (None, prefix, count)
        else (Some(prefix.substring(0, dot)), prefix.substring(dot + 1), count)
      }
    }
  }

  @tailrec
  private def enclosingContract(node: AstNode): Option[String] = node match {
    case method: Method if method.astParentType == NodeTypes.TYPE_DECL => Some(method.astParentFullName)
    case method: Method                                                => None
    case other                                                         =>
      other._astIn.headOption.collect { case parent: AstNode => parent } match {
        case Some(parent) => enclosingContract(parent)
        case None         => None
      }
  }
}
