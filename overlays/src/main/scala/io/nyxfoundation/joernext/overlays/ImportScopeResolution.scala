package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, PropertyNames}
import io.shiftleft.codepropertygraph.generated.nodes.{Call, NewTag}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.language.importresolver.*

/** Resolves calls the frontend could not attribute to a package, against the import scope of the file they are in.
  *
  * Two shapes, one scope rule each, both of them the language's own:
  *
  *   - **An import whose local name the frontend guessed wrong.** Go takes a package's name from its `package` clause,
  *     not from its path, so `github.com/golang-jwt/jwt/v5` is called `jwt` and not `v5`. `gosrc2cpg` derives the name
  *     from the path, so the call site's qualifier matches no import it recorded and it writes
  *     `<unknown>.<jwt>.NewWithClaims`.
  *   - **A dot-import.** `. "github.com/onsi/gomega"` puts that package's exported names into the file's scope, so
  *     `Expect(x)` is a call into gomega. `gosrc2cpg` attributes it to the importing package instead, which means a
  *     method that package does not have -- 4511 of them on oauth2-proxy, every one reported as resolved.
  *
  * Neither is guessed at. A candidate is kept only if the declaration table or the CPG says that package really
  * declares the name, and the call is rewritten only when exactly one candidate does. Calls it changes are tagged
  * [[ImportScopeResolution.Tag]].
  */
object ImportScopeResolution {
  val Tag = "CALL_RESOLVED_BY_IMPORT_SCOPE"

  /** `<unknown>.<jwt>.NewWithClaims` -- a qualifier the frontend could not map to a package, and what followed it. */
  private[overlays] val UnresolvedQualifier = """^<unknown>\.<([^>]+)>\.(.+)$""".r

  /** The name a dot-import contributes a scope for, as the CPG records it. */
  private[overlays] val DotImport = "."
}

class ImportScopeResolutionPass(cpg: Cpg, table: TypeStubs.Table) extends CpgPass(cpg) {
  import ImportScopeResolution.*

  private lazy val methodNames: Set[String] = cpg.method.map(_.fullName.takeWhile(_ != ':')).toSet

  /** What the analysed sources actually declare. A frontend also leaves a stub for every name it invented, so asking
    * whether a package declares something has to ignore those -- a dot-imported `Expect` is attributed to the importing
    * package and gets a stub there, which would otherwise answer "yes, it declares it".
    */
  private lazy val declaredInSources: Set[String] =
    cpg.method.filterNot(_.isExternal).map(_.fullName.takeWhile(_ != ':')).toSet

  /** Namespaces the analysed sources declare something in. A dot-imported name is attributed to the package doing the
    * importing, so that is the only place it can be found wrongly -- and the only place worth rewriting. Without this
    * the rule would fire on every correctly resolved library call: `assert.Equal` from testify is not declared in the
    * project either, and a file that also dot-imports gomega would have it moved onto `gomega.Equal`.
    */
  private lazy val sourcePackages: Set[String] =
    declaredInSources.map(name => name.dropRight(name.reverse.takeWhile(_ != '.').length + 1)).filter(_.nonEmpty)

  private def declares(entity: String, member: String): Boolean = {
    val head = s"$entity.${member.takeWhile(_ != '.')}"
    table.contains(head) || methodNames.contains(head)
  }

  /** Imports in scope for each file, as (local name, package path). */
  private lazy val importsByFile: Map[String, Seq[(String, String)]] =
    cpg.imports
      .flatMap { imported =>
        for {
          entity <- imported.importedEntity
          file   <- imported.file.name.headOption
        } yield file -> (imported.importedAs.getOrElse(entity), entity)
      }
      .l
      .groupMap(_._1)(_._2)

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    cpg.call.filterNot(_.name.startsWith("<operator")).foreach { call =>
      val inScope = importsByFile.getOrElse(call.method.filename, Nil)
      if (inScope.nonEmpty) resolve(call, inScope).foreach(link(diffGraph, call, _))
    }
  }

  private def resolve(call: Call, inScope: Seq[(String, String)]): Option[String] =
    call.methodFullName match {
      case UnresolvedQualifier(_, member) =>
        // The recorded local name is exactly what the frontend got wrong here, so every import of the file is a
        // candidate and the declaration check is what narrows them.
        unique(inScope.map(_._2).distinct.filter(declares(_, member)), member)
      case fullName =>
        // A name the importing package does not declare, where a dot-import does: that is the scope rule, not a guess.
        val member    = fullName.reverse.takeWhile(_ != '.').reverse
        val qualifier = fullName.dropRight(member.length + 1)
        // Either the frontend blamed the importing package, or it had no type to blame at all (`ANY.Expect`). A
        // package-level function has no receiver, and requiring that keeps a method call on an untyped value from
        // being read as a dot-imported function that happens to share its name.
        val mistakable = sourcePackages.contains(qualifier) || TypeStubResolution.isUnknownType(qualifier)
        Option
          .when(
            member.nonEmpty && mistakable && !declaredInSources.contains(fullName) &&
              call.argument.find(_.argumentIndex == 0).isEmpty
          ) {
            inScope.collect { case (DotImport, entity) => entity }.distinct.filter(declares(_, member))
          }
          .flatMap(unique(_, member))
    }

  private def unique(candidates: Seq[String], member: String): Option[String] =
    candidates match {
      case Seq(only) => Some(s"$only.$member")
      case _         => None
    }

  private def link(diffGraph: DiffGraphBuilder, call: Call, target: String): Unit = {
    diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, target)
    val tag = NewTag().name(ImportScopeResolution.Tag).value(target)
    diffGraph.addNode(tag)
    diffGraph.addEdge(call, tag, EdgeTypes.TAGGED_BY)
    cpg.method.fullNameExact(target).filterNot(_.isExternal).headOption.foreach { method =>
      call.outE(EdgeTypes.CALL).foreach(edge => diffGraph.removeEdge(edge))
      diffGraph.addEdge(call, method, EdgeTypes.CALL)
    }
  }
}
