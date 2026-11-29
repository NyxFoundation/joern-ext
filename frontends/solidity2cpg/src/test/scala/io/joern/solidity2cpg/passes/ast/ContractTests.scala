package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.codepropertygraph.generated.{ModifierTypes, NodeTypes}
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*

class ContractTests extends Solidity2CpgSuite {

  "a contract with inheritance, state variables and nested types" should {
    val cpg = code("""
        |pragma solidity ^0.8.0;
        |interface IOwnable { function owner() external view returns (address); }
        |abstract contract Base is IOwnable {
        |  address internal _owner;
        |}
        |contract Vault is Base {
        |  uint256 public total = 10;
        |  mapping(address => uint256) private balances;
        |  struct Deposit { uint256 amount; address from; }
        |  enum Status { Open, Closed }
        |  event Deposited(address indexed from, uint256 amount);
        |  error TooMuch(uint256 amount);
        |  function owner() external view override returns (address) { return _owner; }
        |}
        |""".stripMargin)

    "create a TYPE_DECL per contract with its kind and bases" in {
      cpg.typeDecl.nameExact("Vault").inheritsFromTypeFullName.l shouldBe List("Base")
      cpg.typeDecl.nameExact("Base").inheritsFromTypeFullName.l shouldBe List("IOwnable")
      cpg.typeDecl.nameExact("Base").modifier.modifierType.l shouldBe List(ModifierTypes.ABSTRACT)
      cpg.typeDecl.nameExact("IOwnable").modifier.modifierType.l shouldBe List(ModifierTypes.ABSTRACT)
      cpg.typeDecl.nameExact("Vault").astParentType.l shouldBe List(NodeTypes.NAMESPACE_BLOCK)
    }

    "set the META_DATA language" in {
      cpg.metaData.language.l shouldBe List("SOLIDITY")
    }

    "create members for state variables with their types" in {
      inside(cpg.typeDecl.nameExact("Vault").member.sortBy(_.name).l) { case balances :: total :: Nil =>
        total.name shouldBe "total"
        total.typeFullName shouldBe "uint256"
        total.modifier.modifierType.l shouldBe List(ModifierTypes.PUBLIC)
        balances.typeFullName shouldBe "mapping(address=>uint256)"
        balances.modifier.modifierType.l shouldBe List(ModifierTypes.PRIVATE)
      }
    }

    "lower state variable initializers into a static initializer" in {
      inside(cpg.typeDecl.nameExact("Vault").method.nameExact("<clinit>").l) { case clinit :: Nil =>
        clinit.fullName shouldBe "Vault.<clinit>:void()"
        clinit.assignment.code.l shouldBe List("total = 10")
        clinit.assignment.target.code.l shouldBe List("total")
      }
    }

    "create nested TYPE_DECLs for structs and enums" in {
      inside(cpg.typeDecl.fullNameExact("Vault.Deposit").l) { case deposit :: Nil =>
        deposit.astParentType shouldBe NodeTypes.TYPE_DECL
        deposit.astParentFullName shouldBe "Vault"
        deposit.member.map(m => (m.name, m.typeFullName)).l shouldBe List(("amount", "uint256"), ("from", "address"))
      }
      cpg.typeDecl.fullNameExact("Vault.Status").member.name.l shouldBe List("Open", "Closed")
    }

    "create method stubs for events and errors" in {
      inside(cpg.method.nameExact("Deposited").l) { case event :: Nil =>
        event.fullName shouldBe "Vault.Deposited:void(address,uint256)"
        event.annotation.name.l shouldBe List("event")
        event.parameter.name.l shouldBe List("from", "amount")
      }
      cpg.method.nameExact("TooMuch").fullName.l shouldBe List("Vault.TooMuch:void(uint256)")
      cpg.method.nameExact("TooMuch").annotation.name.l shouldBe List("error")
    }

    "resolve an inherited state variable to a field access on this" in {
      inside(cpg.method.nameExact("owner").ast.isCall.nameExact("<operator>.fieldAccess").l) { case access :: Nil =>
        access.code shouldBe "_owner"
        access.argument(1).code shouldBe "this"
        access.argument(2).asInstanceOf[FieldIdentifier].canonicalName shouldBe "_owner"
      }
    }
  }

  "a library and a free function" should {
    val cpg = code("""
        |library Math { function max(uint a, uint b) internal pure returns (uint) { return a > b ? a : b; } }
        |function helper(uint x) pure returns (uint) { return x + 1; }
        |""".stripMargin)

    "create a TYPE_DECL for the library and a method under the namespace for the free function" in {
      cpg.typeDecl.nameExact("Math").method.fullName.l shouldBe List("Math.max:uint256(uint256,uint256)")
      inside(cpg.method.nameExact("helper").l) { case helper :: Nil =>
        helper.fullName shouldBe "helper:uint256(uint256)"
        helper.astParentType shouldBe NodeTypes.NAMESPACE_BLOCK
      }
    }
  }

  "imports" should {
    val cpg = code("""
        |import "./Other.sol";
        |import {A as B, C} from "./Lib.sol";
        |contract X {}
        |""".stripMargin)

    "be recorded as IMPORT nodes" in {
      cpg.imports.map(i => (i.importedEntity.getOrElse(""), i.importedAs.getOrElse(""))).l shouldBe List(
        ("./Other.sol", "./Other.sol"),
        ("./Lib.sol:A", "B"),
        ("./Lib.sol:C", "C")
      )
    }
  }
}

class PublicGetterTests extends Solidity2CpgSuite {
  "public state variables" should {
    val cpg = code("""
        |contract Token {
        |  address public owner;
        |  mapping(address => mapping(uint256 => bool)) public allowed;
        |  uint256[] public ids;
        |  function check(address a) public view returns (bool) { return allowed(a, 1) && owner() == a; }
        |}
        |contract User {
        |  function who(Token t) public view returns (address) { return t.owner(); }
        |}
        |""".stripMargin)

    "get compiler-style getter methods with mapping keys and array indices as parameters" in {
      cpg.method.nameExact("owner").fullName.l shouldBe List("Token.owner:address()")
      cpg.method.nameExact("allowed").fullName.l shouldBe List("Token.allowed:bool(address,uint256)")
      cpg.method.nameExact("ids").fullName.l shouldBe List("Token.ids:uint256(uint256)")
      cpg.method.nameExact("allowed").annotation.name.l shouldBe List("view", "getter")
      cpg.method.nameExact("allowed").ast.isReturn.astChildren.code.l shouldBe List("allowed[key0][key1]")
    }

    "resolve calls to the getters inside and across contracts" in {
      cpg.call.nameExact("allowed").methodFullName.l shouldBe List("Token.allowed:bool(address,uint256)")
      cpg.call.nameExact("owner").methodFullName.toSet shouldBe Set("Token.owner:address()")
      cpg.call.nameExact("owner").size shouldBe 2
    }
  }
}
