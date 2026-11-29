package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.codepropertygraph.generated.Operators
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*

class ExpressionTests extends Solidity2CpgSuite {

  "operators and literals" should {
    val cpg = code("""
        |contract C {
        |  mapping(address => uint) balances;
        |  function f(uint a, uint b, address who) public returns (uint) {
        |    uint c = a ** b + (a << 1) - ~b;
        |    bool t = a >= b && !(a == b);
        |    c += 1 ether;
        |    c++;
        |    delete c;
        |    uint d = t ? a : b;
        |    uint e = balances[who];
        |    bytes memory m = hex"deadbeef";
        |    string memory s = "hello";
        |    (a, b) = (b, a);
        |    return [a, b][0];
        |  }
        |}
        |""".stripMargin)

    "map binary and unary operators" in {
      cpg.call.name.l should contain allOf (
        "<operator>.exponentiation",
        Operators.addition,
        Operators.shiftLeft,
        Operators.subtraction,
        Operators.not,
        Operators.greaterEqualsThan,
        Operators.logicalAnd,
        Operators.logicalNot,
        Operators.equals,
        Operators.assignmentPlus,
        Operators.postIncrement,
        "<operator>.delete",
        Operators.conditional,
        Operators.indexAccess,
        Operators.arrayInitializer,
        "<operator>.tupleLiteral"
      )
    }

    "type comparisons as bool and arithmetic from the operands" in {
      cpg.call.nameExact(Operators.greaterEqualsThan).typeFullName.l shouldBe List("bool")
      cpg.call.nameExact(Operators.addition).typeFullName.l shouldBe List("uint256")
    }

    "type literals" in {
      cpg.literal.codeExact("1 ether").typeFullName.l shouldBe List("uint256")
      cpg.literal.codeExact("hex\"deadbeef\"").typeFullName.l shouldBe List("bytes")
      cpg.literal.codeExact("\"hello\"").typeFullName.l shouldBe List("string")
    }

    "type a mapping lookup with the value type" in {
      inside(cpg.call.nameExact(Operators.indexAccess).codeExact("balances[who]").l) { case access :: Nil =>
        access.typeFullName shouldBe "uint256"
        access.argument(1).code shouldBe "balances"
        access.argument(1).asInstanceOf[Call].name shouldBe Operators.fieldAccess
      }
    }

    "lower a tuple swap to indexed assignments" in {
      cpg.assignment.code.l should contain allOf ("<tmp>0 = (b, a)", "a = <tmp>0[0]", "b = <tmp>0[1]")
      cpg.assignment.target.isIdentifier.nameExact("a").refsTo.l.map(_.label) shouldBe List("METHOD_PARAMETER_IN")
    }
  }
}
