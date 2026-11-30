package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, ModifierTypes, NodeTypes}
import io.shiftleft.codepropertygraph.generated.nodes.{Method, NewTag}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*

/** A framework model answers "which methods can an attacker reach from outside?" for a language or framework. Entry
  * points are where a reachability question starts. They are independent of the language frontend, which only knows
  * syntax: a Rails controller action or a Solidity `external` function is reachable because of the framework, not the
  * language.
  */
trait FrameworkModel {
  def name: String

  /** True if this model applies to the CPG (usually decided by META_DATA.LANGUAGE or the files present). */
  def appliesTo(cpg: Cpg): Boolean

  /** The externally reachable methods, each with the reason it is reachable (e.g. `solidity:public:payable`). */
  def entryPoints(cpg: Cpg): Iterator[(Method, String)]
}

object FrameworkModels {
  val TagEntryPoint = "ENTRY_POINT"

  val all: List[FrameworkModel] =
    List(
      SolidityModel,
      RailsModel,
      PythonWebModel,
      JavaWebModel,
      ExpressModel,
      GoWebModel,
      AspNetModel,
      PhpWebModel,
      RustWebModel,
      KtorModel
    )

  def applicable(cpg: Cpg): List[FrameworkModel] = all.filter(_.appliesTo(cpg))
}

/** Solidity: `public` and `external` functions, `receive` and `fallback` are callable by any account. The reason
  * records the mutability, since `payable` entry points can also receive value.
  */
object SolidityModel extends FrameworkModel {
  override val name = "solidity"

  override def appliesTo(cpg: Cpg): Boolean = cpg.metaData.language.headOption.contains("SOLIDITY")

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    cpg.method
      .filter(m => m.astParentType == NodeTypes.TYPE_DECL && !m.name.startsWith("<"))
      .filter(m => m.modifier.modifierType.toSet.contains(ModifierTypes.PUBLIC))
      .filterNot(m => m.modifier.modifierType.toSet.contains(ModifierTypes.ABSTRACT))
      .filterNot(m => m.annotation.name.toSet.intersect(Set("event", "error", "modifier")).nonEmpty)
      .map { m =>
        val mutability = m.annotation.name.find(Set("payable", "view", "pure", "constant")).getOrElse("nonpayable")
        val kind       = if (m.name == "fallback" || m.name == "receive") m.name else "public"
        (m, s"$name:$kind:$mutability")
      }
  }
}

/** Tags every entry point with `ENTRY_POINT` (value = reason) so that queries and exports can start from
  * `cpg.tag.nameExact("ENTRY_POINT").method`.
  */
class EntryPointTagPass(cpg: Cpg, models: List[FrameworkModel]) extends CpgPass(cpg) {
  private val logger = org.slf4j.LoggerFactory.getLogger(getClass)

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    models.foreach { model =>
      // one model failing on an unexpected shape must not take the others down
      scala.util.Try(model.entryPoints(cpg).toList) match {
        case scala.util.Success(entryPoints) =>
          entryPoints.foreach { case (method, reason) =>
            val tag = NewTag().name(FrameworkModels.TagEntryPoint).value(reason)
            diffGraph.addNode(tag)
            diffGraph.addEdge(method, tag, EdgeTypes.TAGGED_BY)
          }
        case scala.util.Failure(e) =>
          logger.warn(s"framework model '${model.name}' failed: ${e.getMessage}", e)
      }
    }
  }
}
