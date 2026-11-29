package io.joern.solidity2cpg.dataflow

import io.joern.dataflowengineoss.language.*
import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.semanticcpg.language.*

class DataflowTests extends Solidity2CpgSuite(withOssDataflow = true) {

  "data flow from a parameter to an external call" should {
    val cpg = code("""
        |contract Bank {
        |  mapping(address => uint) balances;
        |  function withdraw(address payable to, uint amount) external {
        |    uint fee = amount / 100;
        |    uint payout = amount - fee;
        |    (bool ok, ) = to.call{value: payout}("");
        |    require(ok, "failed");
        |    balances[msg.sender] -= amount;
        |  }
        |}
        |""".stripMargin)

    "reach the value option of the low-level call" in {
      val source = cpg.method.nameExact("withdraw").parameter.nameExact("amount")
      val sink   = cpg.call.nameExact("call").argument.argumentName("value")
      sink.reachableBy(source).size shouldBe 1
    }

    "reach the receiver of the low-level call from the `to` parameter" in {
      val source = cpg.method.nameExact("withdraw").parameter.nameExact("to")
      val sink   = cpg.call.nameExact("call").argument(0)
      sink.reachableBy(source).size shouldBe 1
    }

    "flow through the tuple lowering into the require" in {
      val source = cpg.call.nameExact("call")
      val sink   = cpg.call.nameExact("require").argument(1)
      sink.reachableBy(source).size shouldBe 1
    }
  }

  "data flow through modifiers and inherited helpers" should {
    val cpg = code("""
        |contract Base {
        |  function scale(uint x) internal pure returns (uint) { return x * 2; }
        |}
        |contract C is Base {
        |  uint public last;
        |  function set(uint v) external {
        |    last = scale(v);
        |  }
        |}
        |""".stripMargin)

    "cross the resolved inherited call" in {
      val source = cpg.method.nameExact("set").parameter.nameExact("v")
      val sink   = cpg.method.nameExact("set").assignment.codeExact("last = scale(v)")
      sink.reachableBy(source).size shouldBe 1
    }
  }
}
