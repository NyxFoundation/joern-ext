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
      KtorModel,
      CNativeModel,
      SwiftModel
    )

  def applicable(cpg: Cpg): List[FrameworkModel] = all.filter(_.appliesTo(cpg))
}

/** Swift: a Vapor route closure on the server, and on the app side the system callbacks that hand the process data from
  * outside it -- a URL opened by another app, a push notification, a universal link.
  *
  * The app-side entries matter more than they look: a deep-link handler is the one place in an app where a string from
  * an untrusted sender becomes program input, and it is reached by the framework, never by the app's own code.
  */
object SwiftModel extends FrameworkModel {
  val name = "swift"

  private val appEntryPoints = Map(
    "application"                              -> "swift:app:lifecycle",
    "applicationDidFinishLaunchingWithOptions" -> "swift:app:lifecycle",
    "onOpenURL"                                -> "swift:app:deep-link",
    "openURL"                                  -> "swift:app:deep-link",
    "continueUserActivity"                     -> "swift:app:universal-link",
    "didReceiveRemoteNotification"             -> "swift:app:push"
  )

  private val vaporVerbs = Set("get", "post", "put", "patch", "delete", "on")

  private val VaporRouteReceivers = Set("app", "routes", "router", "api", "group", "protected")

  def appliesTo(cpg: Cpg): Boolean = Set("SWIFTSRC", "SWIFT").contains(ModelSupport.language(cpg))

  def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val lifecycle = cpg.method.filterNot(_.isExternal).flatMap(m => appEntryPoints.get(m.name).map(m -> _))
    // Vapor: `app.get("users", ":id") { req in ... }` -- the handler is the closure argument
    val routes = cpg.call
      .filter(c => vaporVerbs.contains(c.name))
      .filter { c =>
        // `app.get(...)` in current Vapor, `router.get(...)` in older versions, and the result of `grouped(...)`
        // in both. Found by running this against vapor/api-template, which uses the `router` spelling and reported
        // no entry points at all until it was added.
        val receiver = ModelSupport.receiverCode(c)
        VaporRouteReceivers.contains(receiver) || receiver.endsWith(".routes") || receiver.contains("grouped(")
      }
      .flatMap { call =>
        val path = call.argument.isLiteral.code.l.map(_.replaceAll("\"", "")).mkString("/")
        ModelSupport.handlers(cpg, call, 1).map(_ -> s"vapor:${call.name.toUpperCase} /$path")
      }
    lifecycle ++ routes.iterator
  }
}

/** C and C++: there is no web framework to recognise, so the entry point is where the operating system or a fuzzing
  * harness hands control to the program.
  *
  * `main` takes `argv` and `envp` straight from the caller. `LLVMFuzzerTestOneInput` and `LLVMFuzzerInitialize` are how
  * a libFuzzer target receives its input, and a fuzz harness is the one place in a C codebase where attacker control is
  * a stated premise rather than an inference. `wmain` and `WinMain` are the Windows spellings.
  */
object CNativeModel extends FrameworkModel {
  val name = "c-native"

  private val entryNames = Map(
    "main"                   -> "c:entry:main",
    "wmain"                  -> "c:entry:main",
    "WinMain"                -> "c:entry:main",
    "wWinMain"               -> "c:entry:main",
    "LLVMFuzzerTestOneInput" -> "c:entry:libfuzzer",
    "LLVMFuzzerInitialize"   -> "c:entry:libfuzzer"
  )

  def appliesTo(cpg: Cpg): Boolean = Set("NEWC", "C").contains(ModelSupport.language(cpg))

  def entryPoints(cpg: Cpg): Iterator[(Method, String)] =
    cpg.method.filterNot(_.isExternal).flatMap(m => entryNames.get(m.name).map(m -> _))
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
