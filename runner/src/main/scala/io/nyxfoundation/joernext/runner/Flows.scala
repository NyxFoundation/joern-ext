package io.nyxfoundation.joernext.runner

import io.joern.dataflowengineoss.language.*
import io.joern.dataflowengineoss.queryengine.EngineContext
import io.shiftleft.codepropertygraph.generated.Cpg
import io.nyxfoundation.joernext.overlays.SourcesAndSinks
import io.shiftleft.codepropertygraph.generated.nodes.{AstNode, Call, CfgNode, Expression, Method, MethodParameterIn}
import io.shiftleft.semanticcpg.language.*

/** The question this project exists to answer, as one command: does attacker-controlled data reach a dangerous call?
  *
  * Sources are the nodes tagged `SOURCE` plus the parameters of every method tagged `ENTRY_POINT`; sinks are the
  * arguments of every call tagged `SINK`. Nothing here knows the project, the framework or the language — the overlays
  * put the tags on, and this walks the data-flow graph between them.
  *
  * The output is JSON so another tool can consume it. One finding per source/sink pair, shortest path kept.
  */
object Flows {

  final case class Options(maxFlows: Int = 500, maxSteps: Int = 40)

  def compute(cpg: Cpg, language: String, options: Options)(using EngineContext): ujson.Obj = {
    val sourceNodes = taggedCfgNodes(cpg, "SOURCE")
    val entryParams = cpg.method
      .where(_.tag.nameExact("ENTRY_POINT"))
      .parameter
      .filterNot(isPlumbing)
      .l
    val sinkCalls = cpg.tag.nameExact("SINK").l.flatMap(_._taggedByIn.l).collect { case c: Call => c }.distinct

    val paths = sinkCalls.iterator.argument
      .reachableByFlows(sourceNodes.iterator, entryParams.iterator)
      .take(options.maxFlows + 1)
      .l

    val truncated = paths.sizeIs > options.maxFlows
    val findings  = paths
      .take(options.maxFlows)
      .flatMap(path => describe(path.elements, options))
      .groupBy(f => (f("source")("file").str, lineOf(f("source")), f("sink")("file").str, lineOf(f("sink"))))
      .values
      .map(mergeArguments)
      .toList
      .sortBy(f => (f("sink")("file").str, lineOf(f("sink")), lineOf(f("source"))))

    ujson.Obj(
      "language"             -> language,
      "joernVersion"         -> Versions.joern,
      "joernExtVersion"      -> Versions.joernExt,
      "sources"              -> sourceNodes.size,
      "entryPointParameters" -> entryParams.size,
      "sinks"                -> sinkCalls.size,
      "findings"             -> findings.size,
      "truncated"            -> truncated,
      "note"                 -> note(findings.size, sourceNodes.size, entryParams.size, sinkCalls.size),
      "results"              -> ujson.Arr.from(findings)
    )
  }

  /** An empty result has three different meanings and only one of them is informative. Saying which costs a line and
    * stops a caller reading "no findings" as "no problem".
    */
  private[runner] def note(findings: Int, sources: Int, entryParams: Int, sinks: Int): ujson.Value =
    if (findings > 0) ujson.Null
    else if (sources == 0 && entryParams == 0 && sinks == 0)
      ujson.Str(
        "nothing was tagged in this project: no source, no entry point and no sink. No reachability question could " +
          "be asked, so this result says nothing about the code."
      )
    else if (sources == 0 && entryParams == 0)
      ujson.Str(
        s"$sinks dangerous calls were found but no source or entry point was, so there was nowhere for a flow to " +
          "start. This result says nothing about the code; it usually means no framework model matched."
      )
    else if (sinks == 0)
      ujson.Str(
        s"${sources + entryParams} possible flow starts were found but no dangerous call was, so there was nowhere " +
          "for a flow to end. This result says nothing about the code."
      )
    else if (sources == 0)
      ujson.Str(
        s"no flow was found from $entryParams entry-point parameters into $sinks dangerous calls. No specific " +
          "source read was recognised, so this is weaker than it looks: treat it as 'nothing obvious', not 'clean'."
      )
    else
      ujson.Str(
        s"no flow was found from $sources sources and $entryParams entry-point parameters into $sinks dangerous " +
          "calls. Dependencies are not analysed, so a flow that only exists through library code is not visible here."
      )

  /** One finding per source and dangerous call, listing every argument the data was found to reach.
    *
    * A call with no declared semantics over-approximates: taint at one argument marks the others, so the same source
    * and sink turn up once per argument. Keeping the shortest path and collecting the argument indices says the same
    * thing without repeating itself, and the indices are what separates "reaches the query string" from "reaches the
    * connection handle".
    */
  private def mergeArguments(group: List[ujson.Obj]): ujson.Obj = {
    val shortest  = group.minBy(_("steps").arr.size)
    val arguments = group.flatMap(_("sink")("arguments").arr.map(_.num)).distinct.sorted
    shortest("sink")("arguments") = ujson.Arr.from(arguments.map(ujson.Num.apply))
    shortest
  }

  /** A frontend leaves `lineNumber` empty on nodes it synthesised, so a place can carry a null line. */
  private def lineOf(place: ujson.Value): Double = place("line").numOpt.getOrElse(-1.0)

  /** `res`, `next`, `this` and friends are not attacker input; see SourcesAndSinks.PlumbingParameterNames. A parameter
    * that carries its own SOURCE tag is kept regardless, so a real input named `response` still counts.
    */
  private def isPlumbing(parameter: MethodParameterIn): Boolean =
    SourcesAndSinks.isPlumbingParameter(parameter.name, hasOwnSourceTag = parameter.tag.nameExact("SOURCE").nonEmpty)

  private def taggedCfgNodes(cpg: Cpg, tag: String): List[CfgNode] =
    cpg.tag.nameExact(tag).l.flatMap(_._taggedByIn.l).collect { case n: CfgNode => n }.distinct

  /** A flow becomes a finding: where it starts, which dangerous call it arrives at, and the steps in between. */
  private def describe(elements: List[AstNode], options: Options): Option[ujson.Obj] =
    for {
      first <- elements.headOption
      last  <- elements.lastOption
      sink  <- enclosingSink(last)
    } yield {
      val argumentIndex = last match {
        case expression: Expression => Option(expression.argumentIndex)
        case _                      => None
      }
      val category = tagValues(sink, "SINK").headOption.flatMap(categoryOf)
      // The route or handler that makes this reachable from outside. A finding without one is a flow inside the
      // program; a finding with one is a flow an outsider can start, and that is a different thing to be told.
      val entryPoint = enclosingMethod(first).toList.flatMap(method => tagValues(method, TagEntryPoint))
      ujson.Obj(
        "category"   -> category.map(ujson.Str.apply).getOrElse(ujson.Null),
        "entryPoint" -> ujson.Arr.from(entryPoint.map(ujson.Str.apply)),
        "source"     -> place(
          first,
          ujson.Obj(
            "kind" -> (if (first.isInstanceOf[io.shiftleft.codepropertygraph.generated.nodes.MethodParameterIn])
                         "ENTRY_POINT"
                       else "SOURCE"),
            "tags" -> ujson.Arr.from(sourceTags(first).map(ujson.Str.apply))
          )
        ),
        "sink" -> place(
          sink,
          ujson.Obj(
            "name"      -> sink.name,
            "arguments" -> ujson.Arr.from(argumentIndex.map(i => ujson.Num(i.toDouble)).toList),
            "tags"      -> ujson.Arr.from(tagValues(sink, "SINK").map(ujson.Str.apply))
          )
        ),
        "steps" -> ujson.Arr.from(elements.take(options.maxSteps).map(node => place(node, ujson.Obj())))
      )
    }

  /** The `SINK`-tagged call a flow's last element belongs to: the element is one of the call's arguments. */
  private def enclosingSink(node: AstNode): Option[Call] = node match {
    case call: Call if tagValues(call, "SINK").nonEmpty => Some(call)
    case expression: Expression                         =>
      expression.inCall.l.find(call => tagValues(call, "SINK").nonEmpty)
    case _ => None
  }

  private def sourceTags(node: AstNode): List[String] = node match {
    case parameter: io.shiftleft.codepropertygraph.generated.nodes.MethodParameterIn =>
      tagValues(parameter.method, TagEntryPoint)
    case other => tagValues(other, "SOURCE")
  }

  private val TagEntryPoint = "ENTRY_POINT"

  private def tagValues(node: AstNode, name: String): List[String] =
    node.tag.nameExact(name).value.l

  /** `<language>:<category>:<what>` — the middle field is the vulnerability class. */
  private def categoryOf(tagValue: String): Option[String] = tagValue.split(':') match {
    case Array(_, category, _*) => Some(category)
    case _                      => None
  }

  private def place(node: AstNode, extra: ujson.Obj): ujson.Obj = {
    val location = node.location
    val base     = ujson.Obj(
      "file"   -> location.filename,
      "line"   -> location.lineNumber.map(n => ujson.Num(n.toDouble)).getOrElse(ujson.Null),
      "method" -> enclosingMethod(node).map(m => ujson.Str(m.fullName)).getOrElse(ujson.Null),
      "code"   -> node.code.replaceAll("\\s+", " ").take(200)
    )
    extra.value.foreach { case (key, value) => base(key) = value }
    base
  }

  private def enclosingMethod(node: AstNode): Option[Method] = node match {
    case method: Method   => Some(method)
    case cfgNode: CfgNode => scala.util.Try(cfgNode.method).toOption
    case _                => None
  }
}
