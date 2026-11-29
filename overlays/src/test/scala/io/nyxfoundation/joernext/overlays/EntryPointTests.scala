package io.nyxfoundation.joernext.overlays

import io.joern.x2cpg.X2Cpg
import io.shiftleft.codepropertygraph.generated.{Cpg, ModifierTypes}
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Builds a tiny Solidity-shaped CPG by hand so the overlay can be tested without the frontend. */
class EntryPointTests extends AnyWordSpec with Matchers {

  private def solidityCpg(): Cpg = {
    val cpg  = Cpg.empty
    val diff = Cpg.newDiffGraphBuilder
    diff.addNode(NewMetaData().language("SOLIDITY"))
    val typeDecl = NewTypeDecl().name("C").fullName("C")
    diff.addNode(typeDecl)
    def method(name: String, fullName: String, modifiers: Seq[String], annotations: Seq[String]): Unit = {
      val m = NewMethod().name(name).fullName(fullName).astParentType("TYPE_DECL").astParentFullName("C")
      diff.addNode(m)
      diff.addEdge(typeDecl, m, "AST")
      modifiers.foreach { mod =>
        val node = NewModifier().modifierType(mod)
        diff.addNode(node)
        diff.addEdge(m, node, "AST")
      }
      annotations.foreach { ann =>
        val node = NewAnnotation().name(ann).fullName(ann).code(ann)
        diff.addNode(node)
        diff.addEdge(m, node, "AST")
      }
    }
    method("deposit", "C.deposit:void()", Seq(ModifierTypes.PUBLIC), Seq("payable"))
    method("helper", "C.helper:void()", Seq(ModifierTypes.INTERNAL), Nil)
    method("Sent", "C.Sent:void()", Seq(ModifierTypes.ABSTRACT, ModifierTypes.PUBLIC), Seq("event"))
    method("receive", "C.receive:void()", Seq(ModifierTypes.PUBLIC), Seq("payable"))
    flatgraph.DiffGraphApplier.applyDiff(cpg.graph, diff)
    cpg
  }

  "the framework model layer" should {
    "tag public, external, receive and fallback functions of a Solidity CPG" in {
      val cpg = solidityCpg()
      new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))
      cpg.method.where(_.tag.nameExact(FrameworkModels.TagEntryPoint)).name.l.sorted shouldBe List("deposit", "receive")
      cpg.tag.nameExact(FrameworkModels.TagEntryPoint).value.l.sorted shouldBe
        List("solidity:public:payable", "solidity:receive:payable")
    }

    "not apply to other languages" in {
      val cpg  = Cpg.empty
      val diff = Cpg.newDiffGraphBuilder
      diff.addNode(NewMetaData().language("FORTRAN"))
      flatgraph.DiffGraphApplier.applyDiff(cpg.graph, diff)
      FrameworkModels.applicable(cpg) shouldBe empty
    }
  }
}
