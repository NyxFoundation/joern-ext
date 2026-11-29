package io.nyxfoundation.joernext.overlays

import io.joern.x2cpg.Defines
import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, PropertyNames}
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

    cpg.call.filter(isUnresolved).filterNot(c => GenericNames.contains(c.name) || c.name.isEmpty).foreach { call =>
      byName.get(call.name) match {
        case Some(single :: Nil) if compatible(call, single) =>
          diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, single.fullName)
          // the call graph layer linked the call to the stub of its unresolved name: replace that edge
          call.outE(EdgeTypes.CALL).foreach(edge => diffGraph.removeEdge(edge))
          diffGraph.addEdge(call, single, EdgeTypes.CALL)
          val tag = NewTag().name(Tag).value(single.fullName)
          diffGraph.addNode(tag)
          diffGraph.addEdge(call, tag, EdgeTypes.TAGGED_BY)
        case _ =>
      }
    }
  }
}

object NameBasedCallLinking {
  val overlayName: String = "nameBasedCallLinking"
  val description: String = "Links unresolved calls to the unique project method of the same name and arity"
}

class NameBasedCallLinking extends LayerCreator {
  override val overlayName: String = NameBasedCallLinking.overlayName
  override val description: String = NameBasedCallLinking.description

  override def create(context: LayerCreatorContext): Unit =
    new NameBasedCallLinkerPass(context.cpg).createAndApply()
}
