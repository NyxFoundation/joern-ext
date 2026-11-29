package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.codepropertygraph.generated.ControlStructureTypes
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*

class AssemblyTests extends Solidity2CpgSuite {

  "inline assembly" should {
    val cpg = code("""
        |contract Proxy {
        |  bytes32 constant SLOT = 0x1;
        |  function impl() internal view returns (address a) {
        |    bytes32 slot = SLOT;
        |    assembly { a := sload(slot) }
        |  }
        |  function run(address target) external {
        |    assembly {
        |      let size := calldatasize()
        |      calldatacopy(0, 0, size)
        |      let ok := delegatecall(gas(), target, 0, size, 0, 0)
        |      switch ok
        |      case 0 { revert(0, 0) }
        |      default { return(0, 0) }
        |      function twice(x) -> y { y := mul(x, 2) }
        |    }
        |  }
        |}
        |""".stripMargin)

    "lower Yul instructions to <yul> calls with arguments" in {
      inside(cpg.call.nameExact("sload").l) { case sload :: Nil =>
        sload.methodFullName shouldBe "<yul>.sload"
        sload.argument(1).code shouldBe "slot"
        sload.argument(1).asInstanceOf[Identifier].refsTo.size shouldBe 1
      }
      cpg.call.nameExact("delegatecall").methodFullName.l shouldBe List("<yul>.delegatecall")
      cpg.call.nameExact("delegatecall").argument.code.l should contain("target")
    }

    "create locals and assignments for let bindings" in {
      cpg.method.nameExact("run").local.name.l should contain allOf ("size", "ok")
      cpg.method.nameExact("run").assignment.code.l should contain("let size := calldatasize()")
      cpg.method.nameExact("impl").assignment.target.isIdentifier.nameExact("a").refsTo.size shouldBe 1
    }

    "lower switch to a SWITCH with jump targets" in {
      cpg.method
        .nameExact("run")
        .controlStructure
        .controlStructureTypeExact(ControlStructureTypes.SWITCH)
        .size shouldBe 1
      cpg.method.nameExact("run").ast.collect { case j: JumpTarget => j }.name.l shouldBe List("case", "default")
    }

    "create a nested method for a Yul function" in {
      inside(cpg.method.nameExact("twice").l) { case twice :: Nil =>
        twice.parameter.name.l shouldBe List("x")
        twice.astParentFullName shouldBe "Proxy.run:void(address)"
      }
      cpg.methodRef.methodFullName.l shouldBe List("Proxy.run:void(address).twice:uint256(uint256)")
    }
  }
}
