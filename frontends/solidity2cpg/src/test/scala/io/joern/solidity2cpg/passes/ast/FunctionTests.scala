package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.codepropertygraph.generated.{DispatchTypes, EvaluationStrategies, ModifierTypes, NodeTypes}
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*

class FunctionTests extends Solidity2CpgSuite {

  "functions of a contract" should {
    val cpg = code("""
        |contract Token {
        |  address owner;
        |  modifier onlyOwner() { require(msg.sender == owner, "not owner"); _; }
        |  constructor(address o) { owner = o; }
        |  receive() external payable {}
        |  fallback() external {}
        |  function transfer(address to, uint256 amount) external payable onlyOwner returns (bool ok) {
        |    ok = true;
        |  }
        |  function pair(uint a) internal pure virtual returns (uint, uint) { return (a, a); }
        |  function abstractOne(uint a) external view returns (uint);
        |}
        |""".stripMargin)

    "have full names with signatures" in {
      cpg.method.nameExact("transfer").fullName.l shouldBe List("Token.transfer:bool(address,uint256)")
      cpg.method.nameExact("pair").fullName.l shouldBe List("Token.pair:(uint256,uint256)(uint256)")
      cpg.method.nameExact("<init>").fullName.l shouldBe List("Token.<init>:void(address)")
      cpg.method.nameExact("receive").fullName.l shouldBe List("Token.receive:void()")
      cpg.method.nameExact("fallback").fullName.l shouldBe List("Token.fallback:void()")
      cpg.method.nameExact("onlyOwner").fullName.l shouldBe List("Token.onlyOwner:void()")
    }

    "be parented by the contract TYPE_DECL" in {
      inside(cpg.method.nameExact("transfer").l) { case transfer :: Nil =>
        transfer.astParentType shouldBe NodeTypes.TYPE_DECL
        transfer.astParentFullName shouldBe "Token"
        transfer.filename shouldBe "Test0.sol"
      }
    }

    "carry visibility and mutability" in {
      cpg.method.nameExact("transfer").modifier.modifierType.l shouldBe List(ModifierTypes.PUBLIC)
      cpg.method.nameExact("transfer").annotation.name.l shouldBe List("payable")
      cpg.method.nameExact("pair").modifier.modifierType.toSet shouldBe Set(
        ModifierTypes.INTERNAL,
        ModifierTypes.VIRTUAL
      )
      cpg.method.nameExact("pair").annotation.name.l shouldBe List("pure")
      cpg.method.nameExact("<init>").modifier.modifierType.toSet shouldBe Set(
        ModifierTypes.PUBLIC,
        ModifierTypes.CONSTRUCTOR
      )
      cpg.method.nameExact("abstractOne").modifier.modifierType.toSet shouldBe Set(
        ModifierTypes.PUBLIC,
        ModifierTypes.ABSTRACT
      )
      cpg.method.nameExact("onlyOwner").annotation.name.l shouldBe List("modifier")
    }

    "have parameters with index, type and evaluation strategy" in {
      inside(cpg.method.nameExact("transfer").parameter.sortBy(_.index).l) { case to :: amount :: Nil =>
        to.name shouldBe "to"
        to.index shouldBe 1
        to.typeFullName shouldBe "address"
        to.evaluationStrategy shouldBe EvaluationStrategies.BY_VALUE
        amount.typeFullName shouldBe "uint256"
      }
    }

    "declare named return values as locals and return their type" in {
      cpg.method.nameExact("transfer").local.name.l shouldBe List("ok")
      cpg.method.nameExact("transfer").methodReturn.typeFullName.l shouldBe List("bool")
      cpg.method.nameExact("pair").methodReturn.typeFullName.l shouldBe List("(uint256,uint256)")
      cpg.method.nameExact("receive").methodReturn.typeFullName.l shouldBe List("void")
    }

    "lower modifier invocations to calls at the start of the body" in {
      inside(cpg.method.nameExact("transfer").block.astChildren.isCall.l.headOption) { case Some(call) =>
        call.name shouldBe "onlyOwner"
        call.methodFullName shouldBe "Token.onlyOwner:void()"
        call.dispatchType shouldBe DispatchTypes.STATIC_DISPATCH
        cpg.method.fullNameExact(call.methodFullName).size shouldBe 1
      }
    }

    "link the assignment to the named return local" in {
      inside(cpg.method.nameExact("transfer").assignment.target.isIdentifier.l) { case ok :: Nil =>
        ok.name shouldBe "ok"
        ok.refsTo.l.map(_.name) shouldBe List("ok")
      }
    }
  }
}
