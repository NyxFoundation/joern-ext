package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, Properties, PropertyNames}
import io.shiftleft.codepropertygraph.generated.nodes.{AstNode, Call, Expression, NewTag}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*

import scala.collection.mutable
import scala.io.Source
import scala.util.Using

/** Declarations of a language's standard library, so that calls through it can be resolved.
  *
  * A frontend resolves a call from the receiver's type, and knows the receiver's type only if it has seen the
  * declaration. Nothing in the analysed sources declares `net/http.Request`, so `gosrc2cpg` writes the receiver
  * expression where a type belongs -- `time.Now.<ReturnType>.<unknown>.Add` -- and every link after the first in a
  * chain is lost. Measured against the compiler's own call graph on oauth2-proxy that is 18.4% of all calls, and not
  * one of them was a chain the project's own declarations could have typed: they all run through the standard library.
  * See `types/README.md` and `bench/callgraph/`.
  */
object TypeStubs {

  /** One declaration.
    *
    * @param yields
    *   what using the name gives: a function or method yields its results, a field or package variable its own type.
    * @param declaredBy
    *   the type the body actually lives on, when the name is reached through another type -- Go's promoted methods,
    *   where `testing.T.Fatal` is in `testing.T`'s method set but written on the embedded `testing.common`.
    */
  case class Entry(yields: Seq[String], declaredBy: Option[String])

  type Table = Map[String, Entry]

  def load(language: String): Table = {
    val resource = s"types/${language.toLowerCase}.types"
    Option(getClass.getClassLoader.getResourceAsStream(resource))
      .map(stream => Using.resource(Source.fromInputStream(stream, "UTF-8"))(parse))
      .getOrElse(Map.empty)
  }

  def parse(source: Source): Table =
    source
      .getLines()
      .flatMap { line =>
        line.split("\t", 3).toList match {
          case name :: rest if name.nonEmpty =>
            val yields     = rest.headOption.getOrElse("").split(",").map(_.trim).filter(_.nonEmpty).toSeq
            val declaredBy = rest.drop(1).headOption.map(_.trim).filter(_.nonEmpty)
            Some(name -> Entry(yields, declaredBy))
          case _ => None
        }
      }
      .toMap
}

/** Resolves calls whose receiver the frontend could not type, against a table of declarations it never saw.
  *
  * The rule is unification against the receiver's candidate types, not inference from the call's name: a call is
  * resolved only when **exactly one** candidate type declares a member of that name. That is also what disambiguates a
  * multi-value return -- `file, err := os.CreateTemp(...)` leaves both names with the same unknown type, and
  * `file.Name()` resolves because `error` has no `Name` while `*os.File` does.
  *
  * The pass is monotone: it only fills in what the frontend left unknown, never replaces a type or a resolution the
  * frontend produced. That discipline is the whole difference between this and name-based type recovery, which on the
  * OWASP Benchmark produced no correct edges at all and 1237 wrong ones by guessing past the frontend.
  *
  * Every call it changes is tagged [[TypeStubResolution.Tag]].
  */
object TypeStubResolution {
  val Tag = "CALL_RESOLVED_BY_TYPE_STUB"

  /** A receiver type the frontend wrote as an expression: `<base>.<ReturnType>.<unknown>` for the result of a call,
    * `<base>.<FieldAccess>.<unknown>` for a field read. The base is taken greedily, so a chain whose inner link is
    * itself unresolved yields a base that is in no table and is left alone rather than guessed at.
    */
  private[overlays] val Spliced = """^(.*)\.<(?:ReturnType|FieldAccess)>\.<unknown>$""".r

  private[overlays] val Marker = """<(unresolved\w*|unknown\w*|empty|ReturnType|FieldAccess|member|returnValue)>""".r

  def isUnknownType(typeFullName: String): Boolean =
    typeFullName.isEmpty || typeFullName == "ANY" || Marker.findFirstIn(typeFullName).isDefined
}

class TypeStubResolutionPass(cpg: Cpg, table: TypeStubs.Table) extends CpgPass(cpg) {
  import TypeStubResolution.*

  /** Declarations the CPG itself holds, so a chain that ends in the project resolves like any other. */
  private lazy val fromCpg: Map[String, Seq[String]] =
    cpg.method.map(m => m.fullName.takeWhile(_ != ':') -> Seq(m.methodReturn.typeFullName)).toMap

  private def yieldsOf(name: String): Option[Seq[String]] =
    table.get(name).map(_.yields).orElse(fromCpg.get(name).filterNot(_.forall(isUnknownType)))

  /** A pointer, a slice of, or a map of some type is still reached through that type's name. */
  private def bare(typeFullName: String): String = typeFullName.stripPrefix("*").stripPrefix("[]")

  private def declares(typeFullName: String, member: String): Boolean =
    yieldsOf(s"${bare(typeFullName)}.$member").isDefined

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    // Resolved so far, in this pass: a node's type, and a call's target. Held here rather than written straight to the
    // diff graph because each link of a chain is resolved from the one before it, and the whole chain has to settle.
    val typeOf   = mutable.Map.empty[Expression, String]
    val targetOf = mutable.Map.empty[Call, String]

    def candidateTypes(node: Expression): Seq[String] = {
      typeOf.get(node) match {
        case Some(settled) => Seq(settled)
        case None          =>
          val declared = node match {
            case call: Call => targetOf.get(call).orElse(Some(call.methodFullName))
            case _          => None
          }
          // a call that has been resolved yields whatever its target yields
          val fromTarget = declared.flatMap(yieldsOf)
          val fromType   = node.propertyOption(Properties.TypeFullName) match {
            case Some(t) if !isUnknownType(t) => Some(Seq(t))
            // the receiver may be a pointer to, or a slice of, the thing whose member is wanted
            case Some(Spliced(base)) => yieldsOf(bare(base))
            case _                   => None
          }
          fromType.orElse(fromTarget).getOrElse(Seq.empty)
      }
    }

    val unresolved = cpg.call
      .filterNot(_.name.startsWith("<"))
      .filter(c => isUnknownType(c.methodFullName.takeWhile(_ != ':')))
      .l

    var changed = true
    while (changed) {
      changed = false
      unresolved.filterNot(targetOf.contains).foreach { call =>
        call.argument.find(_.argumentIndex == 0).foreach { receiver =>
          candidateTypes(receiver).filter(declares(_, call.name)) match {
            case Seq(only) =>
              val target = s"${bare(only)}.${call.name}"
              targetOf(call) = target
              typeOf(receiver) = only
              // Only when it is unambiguous: a multi-value return leaves the call's own type open, and the next link
              // of the chain re-derives its candidates from the target instead.
              yieldsOf(target).filter(_.sizeIs == 1).foreach(ts => typeOf(call) = ts.head)
              changed = true
            case _ =>
          }
        }
      }
    }

    targetOf.foreach { case (call, target) =>
      diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, target)
      val tag = NewTag().name(TypeStubResolution.Tag).value(target)
      diffGraph.addNode(tag)
      diffGraph.addEdge(call, tag, EdgeTypes.TAGGED_BY)
      cpg.method.fullNameExact(target).filterNot(_.isExternal).headOption.foreach { method =>
        call.outE(EdgeTypes.CALL).foreach(edge => diffGraph.removeEdge(edge))
        diffGraph.addEdge(call, method, EdgeTypes.CALL)
      }
    }
    typeOf.foreach { case (node, typeFullName) =>
      diffGraph.setNodeProperty(node, PropertyNames.TypeFullName, typeFullName)
    }
  }
}
