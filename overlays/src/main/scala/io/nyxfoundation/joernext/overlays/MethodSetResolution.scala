package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, PropertyNames}
import io.shiftleft.codepropertygraph.generated.nodes.NewTag
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*

/** Points a call at the type that declares the method, when the frontend named the type that merely has it.
  *
  * A type's method set can be larger than what it declares. Go promotes the methods of an embedded field, so `p.Data()`
  * on a `*BitbucketProvider` that embeds `*ProviderData` is a call to `ProviderData.Data`; `gosrc2cpg` names it
  * `BitbucketProvider.Data`, which is a method no type has and which it therefore leaves as a body-less stub. The call
  * is reported as resolved, the body sits unreached in the same CPG, and anything flowing through a promoted method is
  * invisible. Go code embeds constantly, and the standard library does it too -- every `testing.T.Fatal` is really
  * `testing.common.Fatal`.
  *
  * This is method lookup through the type hierarchy, the oldest move in call-graph construction, with Go's embedding
  * standing where inheritance usually does. The hierarchy is read from the declaration table rather than inferred: a
  * call is moved only when the table says this exact name is declared elsewhere, and only when the frontend left it on
  * a stub, so nothing it resolved itself is disturbed. Calls it changes are tagged [[MethodSetResolution.Tag]].
  */
object MethodSetResolution {
  val Tag = "CALL_RESOLVED_BY_METHOD_SET"
}

class MethodSetResolutionPass(cpg: Cpg, table: TypeStubs.Table) extends CpgPass(cpg) {

  private lazy val declaredInSources: Set[String] =
    cpg.method.filterNot(_.isExternal).map(_.fullName.takeWhile(_ != ':')).toSet

  override def run(diffGraph: DiffGraphBuilder): Unit =
    cpg.call.filterNot(_.name.startsWith("<operator")).foreach { call =>
      val named = call.methodFullName.takeWhile(_ != ':')
      for {
        entry <- table.get(named)
        owner <- entry.declaredBy
        // the frontend's own resolution stands: only a name with no body behind it is moved
        if !declaredInSources.contains(named)
        target = s"$owner.${call.name}"
        if target != named
      } {
        diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, target)
        val tag = NewTag().name(MethodSetResolution.Tag).value(target)
        diffGraph.addNode(tag)
        diffGraph.addEdge(call, tag, EdgeTypes.TAGGED_BY)
        cpg.method.fullNameExact(target).filterNot(_.isExternal).headOption.foreach { method =>
          call.outE(EdgeTypes.CALL).foreach(edge => diffGraph.removeEdge(edge))
          diffGraph.addEdge(call, method, EdgeTypes.CALL)
        }
      }
    }
}
