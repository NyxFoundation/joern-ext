package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.codepropertygraph.generated.{ControlStructureTypes, Operators}
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*

class StatementTests extends Solidity2CpgSuite {

  "control structures" should {
    val cpg = code("""
        |contract C {
        |  function f(uint n) public pure returns (uint s) {
        |    for (uint i = 0; i < n; i++) {
        |      if (i == 2) continue;
        |      else if (i == 5) break;
        |      s += i;
        |    }
        |    while (s > 100) { s--; }
        |    do { s++; } while (s < 3);
        |    unchecked { s = s * 2; }
        |    return s;
        |  }
        |  function g(address a) public {
        |    try Other(a).ping() returns (uint v) { v; } catch Error(string memory reason) { reason; } catch (bytes memory) {}
        |  }
        |}
        |interface Other { function ping() external returns (uint); }
        |""".stripMargin)

    "create a FOR with locals, init, condition and update" in {
      inside(cpg.method.nameExact("f").controlStructure.controlStructureTypeExact(ControlStructureTypes.FOR).l) {
        case forLoop :: Nil =>
          forLoop.astChildren.isLocal.name.l shouldBe List("i")
          forLoop.condition.code.l shouldBe List("i < n")
          forLoop.astChildren.isCall.code.l should contain allOf ("uint i = 0", "i++")
      }
    }

    "create IF, WHILE and DO structures with continue and break" in {
      cpg.method.nameExact("f").controlStructure.controlStructureType.l.sorted shouldBe
        List("BREAK", "CONTINUE", "DO", "FOR", "IF", "IF", "WHILE")
      cpg.method
        .nameExact("f")
        .controlStructure
        .controlStructureTypeExact(ControlStructureTypes.IF)
        .condition
        .code
        .l shouldBe
        List("i == 2", "i == 5")
    }

    "create a RETURN with its argument" in {
      cpg.method.nameExact("f").ast.isReturn.astChildren.code.l shouldBe List("s")
    }

    "lower try/catch to a TRY structure with the call bound to the return variable" in {
      inside(cpg.method.nameExact("g").controlStructure.controlStructureTypeExact(ControlStructureTypes.TRY).l) {
        case tryNode :: Nil =>
          tryNode.astChildren.isBlock.size shouldBe 3
          cpg.method.nameExact("g").assignment.code.l shouldBe List("v = Other(a).ping()")
          cpg.method.nameExact("g").local.name.l shouldBe List("v", "reason")
      }
    }
  }

  "local scoping" should {
    val cpg = code("""
        |contract C {
        |  uint x;
        |  function f() public {
        |    uint x = 1;
        |    { uint y = x; }
        |    x = 2;
        |  }
        |}
        |""".stripMargin)

    "bind identifiers to the innermost declaration" in {
      cpg.method.nameExact("f").assignment.target.isIdentifier.nameExact("x").refsTo.size shouldBe 2
      cpg.method.nameExact("f").ast.isCall.nameExact(Operators.fieldAccess).size shouldBe 0
    }
  }
}
