package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.codepropertygraph.generated.nodes.{Call, Method, MethodRef}
import io.shiftleft.semanticcpg.language.*

import scala.annotation.tailrec

/** Ktor: `routing { get("/users") { ... } }`. Each verb call takes the path as a string literal and the handler as a
  * trailing lambda, which kotlin2cpg represents as a method reference. `route("/api") { ... }` groups routes, so the
  * paths of the enclosing groups are prepended to the leaf path.
  *
  * Spring and JAX-RS on Kotlin are annotation-driven exactly as on Java, so [[JavaWebModel]] covers them; it applies to
  * `KOTLIN` as well.
  */
object KtorModel extends FrameworkModel {
  override val name = "ktor"

  private val Verbs    = Set("get", "post", "put", "delete", "patch", "head", "options")
  private val Grouping = Set("route", "routing", "authenticate")

  override def appliesTo(cpg: Cpg): Boolean =
    ModelSupport.language(cpg) == "KOTLIN" && cpg.call.nameExact("routing").nonEmpty

  /** A call is a Ktor route registration when it takes a literal path and a lambda, and is not a method on a value. */
  private def isRouteCall(call: Call, names: Set[String]): Boolean =
    names.contains(call.name) &&
      call.argument.find(_.argumentIndex == 0).isEmpty &&
      call.argument.collectAll[MethodRef].nonEmpty

  /** A method full name without its signature, which is how the nesting of lambdas is spelled. */
  private def withoutSignature(fullName: String): String = fullName.takeWhile(_ != ':')

  /** The lambda of every grouping call, mapped to the path prefix it introduces. */
  private def prefixes(cpg: Cpg): Map[String, String] =
    cpg.call
      .filter(isRouteCall(_, Grouping))
      .flatMap { call =>
        val prefix = ModelSupport.literalArg(call).getOrElse("")
        call.argument.collectAll[MethodRef].map(ref => withoutSignature(ref.methodFullName) -> prefix)
      }
      .toMap

  /** Walks out of the nested lambdas of a handler, collecting the prefixes they sit in. */
  private def pathOf(method: Method, leaf: String, prefixes: Map[String, String]): String = {
    @tailrec
    def collect(fullName: String, acc: List[String]): List[String] = {
      val parent = fullName.lastIndexOf('.') match {
        case -1 => ""
        case i  => fullName.substring(0, i)
      }
      if (parent.isEmpty) acc
      else collect(parent, prefixes.get(fullName).map(_ :: acc).getOrElse(acc))
    }
    val parts = collect(withoutSignature(method.fullName), Nil) :+ leaf
    val path  = parts.map(_.stripSuffix("/")).filter(_.nonEmpty).mkString
    if (path.isEmpty) "/" else path
  }

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val groupPrefixes = prefixes(cpg)
    cpg.call.filter(isRouteCall(_, Verbs)).iterator.flatMap { call =>
      val leaf = ModelSupport.literalArg(call).getOrElse("")
      call.argument.collectAll[MethodRef].l.flatMap { ref =>
        cpg.method.fullNameExact(ref.methodFullName).l.map { handler =>
          (handler, s"$name:${call.name.toUpperCase} ${pathOf(handler, leaf, groupPrefixes)}")
        }
      }
    }
  }
}
