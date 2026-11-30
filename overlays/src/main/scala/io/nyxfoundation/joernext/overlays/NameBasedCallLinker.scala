package io.nyxfoundation.joernext.overlays

import io.joern.x2cpg.Defines
import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, Properties, PropertyNames}
import io.shiftleft.codepropertygraph.generated.nodes.{Call, Method, NewTag}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.{LayerCreator, LayerCreatorContext, LayerCreatorOptions}

/** Links calls the frontend could not resolve (`<unknownFullName>`, `<unresolvedNamespace>`, ...) to the one method of
  * the project that has the same name and a compatible parameter count, when there is exactly one.
  *
  * Dynamic languages leave most calls on values unresolved; in a single project a name such as `getUserById` is almost
  * always unique and the link is right. Generic names are not safe to link, so a name is skipped when the project
  * declares it more than once, when a built-in or library stub also declares it, or when it is one of the well-known
  * framework verbs. Every link is tagged `CALL_LINKED_BY_NAME`, so consumers can tell it apart from a frontend
  * resolution and queries can exclude it.
  */
object NameBasedCallLinker {
  val Tag = "CALL_LINKED_BY_NAME"

  /** Links made from the declared type of the receiver (`x.f()` with `x: T` and `T.f` in the project). */
  val ReceiverTag = "CALL_LINKED_BY_RECEIVER_TYPE"

  /** Names that occur in every framework and would link to arbitrary project methods. */
  val GenericNames: Set[String] = Set(
    "get",
    "post",
    "put",
    "delete",
    "patch",
    "render",
    "redirect",
    "send",
    "json",
    "write",
    "read",
    "run",
    "call",
    "apply",
    "init",
    "initialize",
    "new",
    "create",
    "update",
    "destroy",
    "index",
    "show",
    "save",
    "find",
    "each",
    "map",
    "filter",
    "then",
    "catch",
    "next",
    "add",
    "remove",
    "set",
    "toString",
    "equals",
    "hashCode",
    "length",
    "size",
    "push",
    "pop",
    "format",
    "parse",
    "load",
    "open",
    "close",
    "start",
    "stop",
    "execute",
    "query",
    "emit",
    "on",
    "off",
    "use",
    "listen",
    "connect",
    "handle",
    "process",
    "main",
    "test",
    "setup",
    "teardown",
    "configure",
    "require",
    "import",
    "print",
    "log",
    "debug",
    "info",
    "warn",
    "error"
  )

  def isUnresolved(call: Call): Boolean =
    !call.name.startsWith("<operator>") && (
      call.methodFullName == Defines.DynamicCallUnknownFullName ||
        call.methodFullName.contains(Defines.UnresolvedNamespace) ||
        call.methodFullName.contains(Defines.UnresolvedSignature)
    )
}

class NameBasedCallLinkerPass(cpg: Cpg) extends CpgPass(cpg) {
  import NameBasedCallLinker.*

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    val internal = cpg.method.filterNot(_.isExternal).filterNot(m => m.name.startsWith("<") || m.name.isEmpty).l
    // functions assigned to properties (`this.getUserById = (req, res) => ...`) are known by the property name
    val assigned = ModelSupport.functionsAssignedToProperties(cpg).view.mapValues(_.distinct).toMap
    val byName   = (internal.groupBy(_.name).toSeq ++ assigned.toSeq).groupMapReduce(_._1)(_._2)(_ ++ _)

    def compatible(call: Call, method: Method): Boolean = {
      val args   = call.argument.count(_.argumentIndex > 0)
      val params = method.parameter.size
      // `self`/`this` may or may not be an explicit parameter; variadic or defaulted parameters allow fewer args
      args == params || args + 1 == params || method.parameter.exists(_.isVariadic) ||
      (params > args && method.parameter.filter(_.index > args).forall(_.code.contains("=")))
    }

    // methods by declaring type (AST parent), with the inheritance chain by short name for the lookup
    val methodsByType = internal.filter(_.astParentType == "TYPE_DECL").groupBy(_.astParentFullName)
    val typeDecls     = cpg.typeDecl.filterNot(_.isExternal).l
    val typeByFull    = typeDecls.map(t => t.fullName -> t).toMap
    val typeByName    = typeDecls.groupBy(_.name)
    // The inheritance closure of a type does not change while the pass runs, and the same receiver types recur on
    // thousands of calls. Without this cache the closure is walked once per call site, which dominates the pass on a
    // CPG that contains a project's dependencies.
    val chainCache = scala.collection.mutable.HashMap.empty[String, List[String]]
    def chainUncached(fullName: String, seen: Set[String]): List[String] =
      if (seen.contains(fullName)) Nil
      else
        fullName :: typeByFull.get(fullName).toList.flatMap(_.inheritsFromTypeFullName.l).flatMap { parent =>
          val resolved =
            if (typeByFull.contains(parent)) List(parent)
            else typeByName.getOrElse(parent.split("[.:]").last.stripSuffix("<class>"), Nil).map(_.fullName)
          resolved.flatMap(chainUncached(_, seen + fullName))
        }
    def chain(fullName: String): List[String] =
      chainCache.getOrElseUpdate(fullName, chainUncached(fullName, Set.empty))
    def receiverTypes(call: Call): List[String] = call.argument.find(_.argumentIndex == 0).toList.flatMap { r =>
      val declared = Option(r.property(Properties.TypeFullName)).filter(t => t.nonEmpty && t != Defines.Any)
      val hints    = Option(r.property(Properties.DynamicTypeHintFullName)).toList.flatten
      (declared.toList ++ hints).map(_.stripSuffix("<class>")).distinct
    }
    // methods of a type, and of everything it inherits from, indexed by name: the same receiver type is asked about
    // once per call site, so the per-type index is built once and reused
    val methodsByTypeAndName = scala.collection.mutable.HashMap.empty[String, Map[String, List[Method]]]
    def methodsOf(typeFullName: String): Map[String, List[Method]] =
      methodsByTypeAndName.getOrElseUpdate(
        typeFullName,
        chain(typeFullName).flatMap(methodsByType.getOrElse(_, Nil)).groupBy(_.name)
      )
    def byReceiverType(call: Call): List[Method] =
      receiverTypes(call).flatMap(methodsOf(_).getOrElse(call.name, Nil)).distinct

    def link(call: Call, method: Method, tagName: String): Unit = {
      diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, method.fullName)
      call.outE(EdgeTypes.CALL).foreach(edge => diffGraph.removeEdge(edge))
      diffGraph.addEdge(call, method, EdgeTypes.CALL)
      val tag = NewTag().name(tagName).value(method.fullName)
      diffGraph.addNode(tag)
      diffGraph.addEdge(call, tag, EdgeTypes.TAGGED_BY)
    }

    cpg.call.filter(isUnresolved).filterNot(_.name.isEmpty).foreach { call =>
      byReceiverType(call).filter(compatible(call, _)) match {
        case method :: _ => link(call, method, ReceiverTag) // closest declaration in the chain first
        case Nil if GenericNames.contains(call.name) => // generic names are only linked through the receiver type
        case Nil                                     =>
          byName.get(call.name) match {
            case Some(single :: Nil) if compatible(call, single) => link(call, single, Tag)
            case _                                               =>
          }
      }
    }
  }
}
