package io.nyxfoundation.joernext.runner

import io.joern.x2cpg.Defines
import io.nyxfoundation.joernext.overlays.FrameworkModels
import io.shiftleft.codepropertygraph.generated.{Cpg, NodeTypes}
import io.shiftleft.semanticcpg.language.*

/** Measurable properties of a CPG, used by the bench harness to compare frontends and versions. */
object Stats {

  def compute(cpg: Cpg, language: String): ujson.Obj = {
    val methods         = cpg.method.l
    val internalMethods = methods.filterNot(_.isExternal)
    val calls           = cpg.call.l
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
    val typedIdentifiers = cpg.identifier.l
    val anyTyped         = typedIdentifiers.count(_.typeFullName == Defines.Any)
    val entryPoints      = cpg.tag.nameExact(FrameworkModels.TagEntryPoint).l

    def ratio(num: Int, den: Int): Double =
      if (den == 0) 0.0 else BigDecimal(num.toDouble / den).setScale(4, BigDecimal.RoundingMode.HALF_UP).toDouble

    ujson.Obj(
      "language"                   -> language,
      "joernVersion"               -> Versions.joern,
      "joernExtVersion"            -> Versions.joernExt,
      "files"                      -> cpg.file.size,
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
      "entryPoints"         -> entryPoints.size,
      "entryPointReasons"   -> ujson.Obj.from(
        entryPoints.groupBy(_.value).view.mapValues(v => ujson.Num(v.size)).toSeq.sortBy(_._1)
      )
    )
  }
}
