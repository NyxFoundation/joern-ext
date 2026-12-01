package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.semanticcpg.language.*

/** Solidity before 0.7 wrote `to.call.value(n)()` where current code writes `to.call{value: n}("")`.
  *
  * Both mean the same thing and must lower the same way. The old form parses as a call on a call, so without
  * normalisation `to.call` is a plain member access, the outer call gets `<unknownFullName>` and no rule can match it.
  * That was worth 29 of 31 reentrancy contracts on SmartBugs Curated, whose contracts are all pragma 0.4.
  */
class LegacyValueCallTests extends Solidity2CpgSuite {

  "the legacy value-call syntax" should {
    val cpg = code("""
        |contract Bank {
        |    mapping (address => uint256) balances;
        |    function collect(uint _am) public payable {
        |        if (msg.sender.call.value(_am)()) {
        |            balances[msg.sender] -= _am;
        |        }
        |    }
        |}
        |""".stripMargin)

    "lower `x.call.value(n)()` the same way as `x.call{value: n}()`" in {
      val calls = cpg.call.nameExact("call").l
      calls.size should be >= 1
      calls.map(_.methodFullName).distinct shouldBe List("<builtin>.address.call")
    }

    "carry the value along as an argument rather than losing it" in {
      cpg.call.nameExact("call").argument.code.l.exists(_.contains("_am")) shouldBe true
    }
  }
}
