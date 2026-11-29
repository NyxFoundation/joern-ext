package io.nyxfoundation.joernext.runner

import io.joern.x2cpg.Defines
import io.nyxfoundation.joernext.overlays.FrameworkModels
import io.shiftleft.codepropertygraph.generated.{Cpg, NodeTypes}
import io.shiftleft.semanticcpg.language.*

/** Measurable properties of a CPG, used by the bench harness to compare frontends and versions. */
object Stats {

  /** Files that belong to dependencies rather than to the project (virtualenvs, vendored packages, ...). */
  private val DependencyPath = """(^|/)(\.?venv|site-packages|node_modules|vendor|target/debug|target/release)(/|$)""".r

  /** Foundry keeps dependencies in `lib/`; for other languages `lib/` is project code. */
  private val SolidityDependencyPath = """(^|/)lib(/|$)""".r

  private def isDependencyFile(filename: String, language: String): Boolean =
    DependencyPath.findFirstIn(filename).isDefined ||
      (language == "SOLIDITY" && SolidityDependencyPath.findFirstIn(filename).isDefined)

  def compute(cpg: Cpg, language: String): ujson.Obj = {
    val base = computeFor(cpg, language, cpg.method.l, cpg.call.l, cpg.identifier.l)
    // when dependencies were parsed into the CPG, also report the numbers for the project's own files
    def isDependencyFile(filename: String): Boolean = Stats.isDependencyFile(filename, language)
    val projectMethods                              = cpg.method.filterNot(m => isDependencyFile(m.filename)).l
    if (projectMethods.size < cpg.method.size) {
      // via CONTAINS (not AST): nested functions would otherwise be counted for every enclosing method
      val projectCalls =
        cpg.call.filter(c => scala.util.Try(c.method).toOption.exists(m => !isDependencyFile(m.filename))).l
      val projectIds =
        cpg.identifier.filter(i => scala.util.Try(i.method).toOption.exists(m => !isDependencyFile(m.filename))).l
      base("projectOnly") = computeFor(cpg, language, projectMethods, projectCalls, projectIds)
    }
    base
  }

  private def computeFor(
    cpg: Cpg,
    language: String,
    methods: List[io.shiftleft.codepropertygraph.generated.nodes.Method],
    calls: List[io.shiftleft.codepropertygraph.generated.nodes.Call],
    typedIdentifiers: List[io.shiftleft.codepropertygraph.generated.nodes.Identifier]
  ): ujson.Obj = {
    val internalMethods = methods.filterNot(_.isExternal)
    val unresolved      = calls.count { call =>
      call.methodFullName.contains(Defines.UnresolvedNamespace) ||
      call.methodFullName.contains(Defines.UnresolvedSignature) ||
      call.methodFullName == Defines.DynamicCallUnknownFullName
    }
    val nonOperatorCalls      = calls.filterNot(_.name.startsWith("<operator>"))
    val unresolvedNonOperator = nonOperatorCalls.count { call =>
      call.methodFullName.contains(Defines.UnresolvedNamespace) ||
      call.methodFullName.contains(Defines.UnresolvedSignature) ||
      call.methodFullName == Defines.DynamicCallUnknownFullName
    }
    // built-ins and Yul instructions are known by name even though they have no body
    val builtinCalls =
      nonOperatorCalls.count(c => c.methodFullName.startsWith("<builtin>") || c.methodFullName.startsWith("<yul>"))
    // callee is a method with a body in the CPG; stubs created for unresolved names do not count
    val callsWithCallee = nonOperatorCalls.count { call =>
      cpg.method.fullNameExact(call.methodFullName).filterNot(_.isExternal).nonEmpty
    }
    val anyTyped     = typedIdentifiers.count(_.typeFullName == Defines.Any)
    val entryReasons = methods.flatMap(_.tag.nameExact(FrameworkModels.TagEntryPoint).value.l)

    def ratio(num: Int, den: Int): Double =
      if (den == 0) 0.0 else BigDecimal(num.toDouble / den).setScale(4, BigDecimal.RoundingMode.HALF_UP).toDouble

    ujson.Obj(
      "language"                   -> language,
      "joernVersion"               -> Versions.joern,
      "joernExtVersion"            -> Versions.joernExt,
      "files"                      -> methods.iterator.map(_.filename).toSet.size,
      "typeDecls"                  -> cpg.typeDecl.filterNot(_.isExternal).size,
      "methods"                    -> internalMethods.size,
      "externalMethodStubs"        -> (methods.size - internalMethods.size),
      "calls"                      -> calls.size,
      "callsNonOperator"           -> nonOperatorCalls.size,
      "callsUnresolved"            -> unresolved,
      "callsNonOperatorUnresolved" -> unresolvedNonOperator,
      "callsBuiltin"               -> builtinCalls,
      "callsNonOperatorWithCallee" -> callsWithCallee,
      "callResolutionRatio"        -> ratio(callsWithCallee + builtinCalls, nonOperatorCalls.size),
      // calls whose callee is at least known by full name (external library stubs included)
      "callNamedRatio"      -> ratio(nonOperatorCalls.size - unresolvedNonOperator, nonOperatorCalls.size),
      "identifiers"         -> typedIdentifiers.size,
      "identifiersTypedAny" -> anyTyped,
      "typeRecoveryRatio"   -> ratio(typedIdentifiers.size - anyTyped, typedIdentifiers.size),
      "controlStructures"   -> cpg.controlStructure.size,
      "unknownNodes"        -> cpg.graph.nodeCount(NodeTypes.UNKNOWN),
      // the most frequent unresolved callees: where precision work pays off first
      "topUnresolved" -> ujson.Arr.from(
        nonOperatorCalls
          .filter(c =>
            c.methodFullName.contains(Defines.UnresolvedNamespace) ||
              c.methodFullName.contains(Defines.UnresolvedSignature) ||
              c.methodFullName == Defines.DynamicCallUnknownFullName
          )
          .groupBy(_.methodFullName)
          .toSeq
          .sortBy { case (name, calls) => (-calls.size, name) }
          .take(20)
          .map { case (name, calls) => ujson.Obj("name" -> name, "count" -> calls.size) }
      ),
      "entryPoints"       -> methods.count(_.tag.nameExact(FrameworkModels.TagEntryPoint).nonEmpty),
      "entryPointReasons" -> ujson.Obj.from(
        entryReasons.groupBy(identity).view.mapValues(v => ujson.Num(v.size)).toSeq.sortBy(_._1)
      )
    )
  }
}
