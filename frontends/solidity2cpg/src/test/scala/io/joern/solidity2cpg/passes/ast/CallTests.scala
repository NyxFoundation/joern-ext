package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.joern.x2cpg.Defines
import io.shiftleft.codepropertygraph.generated.{DispatchTypes, Operators}
import io.shiftleft.codepropertygraph.generated.nodes.*
import io.shiftleft.semanticcpg.language.*

class CallTests extends Solidity2CpgSuite {

  "internal, inherited and library calls" should {
    val cpg = code("""
        |library L { function add(uint a, uint b) internal pure returns (uint) { return a + b; } }
        |contract Base {
        |  function helper(uint x) internal pure returns (uint) { return x; }
        |}
        |contract C is Base {
        |  using L for uint256;
        |  function f(uint a) public pure returns (uint) {
        |    uint b = helper(a);
        |    uint c = L.add(a, b);
        |    uint d = a.add(c);
        |    return g(d) + unknownFn(1, 2);
        |  }
        |  function g(uint x) internal pure returns (uint) { return x; }
        |}
        |""".stripMargin)

    "resolve a call to a function of the same contract" in {
      inside(cpg.call.nameExact("g").l) { case g :: Nil =>
        g.methodFullName shouldBe "C.g:uint256(uint256)"
        g.signature shouldBe "uint256(uint256)"
        g.dispatchType shouldBe DispatchTypes.STATIC_DISPATCH
        g.typeFullName shouldBe "uint256"
        cpg.method.fullNameExact(g.methodFullName).size shouldBe 1
      }
    }

    "resolve a call to an inherited function through the inheritance chain" in {
      cpg.call.nameExact("helper").methodFullName.l shouldBe List("Base.helper:uint256(uint256)")
      cpg.call.nameExact("helper").methodFullName.flatMap(cpg.method.fullNameExact(_)).size shouldBe 1
    }

    "resolve a library call by its qualified name" in {
      inside(cpg.call.nameExact("add").sortBy(_.lineNumber.get).l) { case qualified :: usingFor :: Nil =>
        qualified.code shouldBe "L.add(a, b)"
        qualified.methodFullName shouldBe "L.add:uint256(uint256,uint256)"
        qualified.staticReceiver shouldBe Some("L")
        qualified.argument.code.l shouldBe List("a", "b")
        usingFor.code shouldBe "a.add(c)"
        usingFor.dispatchType shouldBe DispatchTypes.STATIC_DISPATCH
        usingFor.methodFullName shouldBe "L.add:uint256(uint256,uint256)"
        usingFor.argument.code.l shouldBe List("a", "c")
      }
    }

    "leave unknown calls unresolved with the argument count in the full name" in {
      cpg.call.nameExact("unknownFn").methodFullName.l shouldBe List(
        s"${Defines.UnresolvedNamespace}.unknownFn:${Defines.UnresolvedSignature}(2)"
      )
    }
  }

  "built-ins, casts, constructors and external calls" should {
    val cpg = code("""
        |contract Other { function h() external returns (uint) {} }
        |contract C {
        |  address owner;
        |  uint[] arr;
        |  event Sent(address to, uint amount);
        |  error Nope(uint code);
        |  function f(address payable to, uint amount, bytes calldata data) external payable {
        |    require(msg.sender == owner, "no");
        |    bytes32 h = keccak256(abi.encodePacked(amount, data));
        |    uint x = uint(h);
        |    Other o = new Other();
        |    uint[] memory tmp = new uint[](3);
        |    (bool ok, bytes memory ret) = to.call{value: amount}(data);
        |    to.transfer(amount);
        |    arr.push(amount);
        |    o.h();
        |    emit Sent(to, amount);
        |    if (!ok) revert Nope(1);
        |    revert("x");
        |  }
        |}
        |""".stripMargin)

    "lower built-in functions to <builtin> calls" in {
      cpg.call.nameExact("require").methodFullName.l shouldBe List("<builtin>.require")
      cpg.call.nameExact("keccak256").typeFullName.l shouldBe List("bytes32")
      cpg.call.nameExact("encodePacked").methodFullName.l shouldBe List("<builtin>.abi.encodePacked")
      cpg.call.nameExact("encodePacked").argument.code.l shouldBe List("amount", "data")
    }

    "lower msg.sender to a field access with a known type" in {
      inside(cpg.call.codeExact("msg.sender").l) { case access :: Nil =>
        access.name shouldBe Operators.fieldAccess
        access.typeFullName shouldBe "address"
      }
    }

    "lower type conversions to casts" in {
      inside(cpg.call.nameExact(Operators.cast).codeExact("uint(h)").l) { case cast :: Nil =>
        cast.typeFullName shouldBe "uint256"
        cast.argument(1).asInstanceOf[TypeRef].typeFullName shouldBe "uint256"
        cast.argument(2).code shouldBe "h"
      }
    }

    "lower `new` to a constructor call or an allocation" in {
      inside(cpg.call.nameExact("<init>").l) { case ctor :: Nil =>
        ctor.methodFullName shouldBe s"Other.<init>:${Defines.UnresolvedSignature}(0)"
        ctor.typeFullName shouldBe "Other"
      }
      cpg.call.nameExact(Operators.alloc).typeFullName.l shouldBe List("uint256[]")
    }

    "lower address members to <builtin>.address calls with the receiver as base" in {
      inside(cpg.call.nameExact("call").l) { case call :: Nil =>
        call.methodFullName shouldBe "<builtin>.address.call"
        call.dispatchType shouldBe DispatchTypes.DYNAMIC_DISPATCH
        call.argument(0).code shouldBe "to"
        call.argument.argumentName("value").code.l shouldBe List("amount")
        call.argument.code.l should contain("data")
      }
      cpg.call.nameExact("transfer").methodFullName.l shouldBe List("<builtin>.address.transfer")
      cpg.call.nameExact("push").methodFullName.l shouldBe List("<builtin>.array.push")
    }

    "lower tuple declarations to indexed assignments" in {
      cpg.method.nameExact("f").local.name.l should contain allOf ("ok", "ret", "<tmp>0")
      cpg.assignment.code.l should contain allOf (
        "<tmp>0 = to.call{value: amount}(data)",
        "ok = <tmp>0[0]",
        "ret = <tmp>0[1]"
      )
    }

    "resolve emit and revert to the event and error stubs" in {
      cpg.call.nameExact("Sent").methodFullName.l shouldBe List("C.Sent:void(address,uint256)")
      inside(cpg.call.nameExact("revert").sortBy(_.lineNumber.get).l) { case withError :: withString :: Nil =>
        withError.methodFullName shouldBe "<builtin>.revert"
        withError.argument(1).asInstanceOf[Call].methodFullName shouldBe "C.Nope:void(uint256)"
        withString.argument(1).code shouldBe "\"x\""
      }
    }

    "keep external calls on values dynamic with the receiver as base" in {
      inside(cpg.call.nameExact("h").l) { case h :: Nil =>
        h.dispatchType shouldBe DispatchTypes.DYNAMIC_DISPATCH
        h.argument(0).code shouldBe "o"
      }
    }
  }
}

class TypedCallResolutionTests extends Solidity2CpgSuite {

  "using-for, interface and cross-file calls" should {
    val cpg = code(
      """
        |library SafeMathLite { function add(uint256 a, uint256 b) internal pure returns (uint256) { return a + b; } }
        |interface IERC20 { function transfer(address to, uint256 amount) external returns (bool); }
        |contract Vault {
        |  using SafeMathLite for uint256;
        |  IERC20 public token;
        |  function f(address t, uint256 a) public returns (bool) {
        |    uint256 b = a.add(1);
        |    bool ok = IERC20(t).transfer(msg.sender, b);
        |    return token.transfer(msg.sender, b) && ok;
        |  }
        |}
        |""".stripMargin,
      "Vault.sol"
    ).moreCode(
      """
        |contract Base { uint256 internal counter; }
        |""".stripMargin,
      "Base.sol"
    ).moreCode(
      """
        |import "./Base.sol";
        |contract Child is Base {
        |  function bump() public { counter += 1; }
        |}
        |""".stripMargin,
      "Child.sol"
    )

    "lower a using-for call to a static library call with the receiver as first argument" in {
      inside(cpg.call.nameExact("add").l) { case add :: Nil =>
        add.methodFullName shouldBe "SafeMathLite.add:uint256(uint256,uint256)"
        add.dispatchType shouldBe DispatchTypes.STATIC_DISPATCH
        add.argument.code.l shouldBe List("a", "1")
        add.typeFullName shouldBe "uint256"
      }
    }

    "resolve calls on interface-typed receivers to the interface stub" in {
      inside(cpg.call.nameExact("transfer").sortBy(_.lineNumber.get).l) { case viaCast :: viaMember :: Nil =>
        viaCast.methodFullName shouldBe "IERC20.transfer:bool(address,uint256)"
        viaCast.dispatchType shouldBe DispatchTypes.DYNAMIC_DISPATCH
        viaCast.argument(0).code shouldBe "IERC20(t)"
        viaMember.methodFullName shouldBe "IERC20.transfer:bool(address,uint256)"
        viaMember.argument(0).code shouldBe "token"
        viaCast.typeFullName shouldBe "bool"
      }
    }

    "treat an unknown name in a contract with foreign bases as an inherited state variable" in {
      inside(cpg.method.nameExact("bump").ast.isCall.nameExact(Operators.fieldAccess).l) { case access :: Nil =>
        access.code shouldBe "counter"
        access.argument(1).code shouldBe "this"
      }
    }
  }
}

class SuperAndValueTypeTests extends Solidity2CpgSuite {
  "super calls, bytes.concat and user-defined value types" should {
    val cpg = code("""
        |type Price is uint128;
        |contract A { function f() public virtual returns (uint) { return 1; } }
        |contract B { function g() public virtual returns (uint) { return 2; } }
        |contract C is A, B {
        |  function g() public override returns (uint) { return super.g() + 1; }
        |  function h(bytes memory x, uint128 v) public returns (bytes memory) {
        |    Price p = Price.wrap(v);
        |    uint128 u = Price.unwrap(p) + p.unwrap();
        |    return bytes.concat(x, abi.encode(u));
        |  }
        |}
        |""".stripMargin)

    "resolve super.g() to the base that declares g, not the first base" in {
      cpg.call.codeExact("super.g()").methodFullName.l shouldBe List("B.g:uint256()")
    }

    "lower bytes.concat to a built-in" in {
      cpg.call.nameExact("concat").methodFullName.l shouldBe List("<builtin>.bytes.concat")
    }

    "lower wrap and unwrap of a user-defined value type to casts" in {
      cpg.call.codeExact("Price.wrap(v)").l.map(c => (c.name, c.typeFullName)) shouldBe List((Operators.cast, "Price"))
      cpg.call.code(".*unwrap\\(.*").nameExact(Operators.cast).l.map(c => (c.name, c.typeFullName)) shouldBe
        List((Operators.cast, "uint128"), (Operators.cast, "uint128"))
    }
  }
}

class FunctionTypeAndUsingForTests extends Solidity2CpgSuite {
  "calls through a function-typed variable" should {
    val cpg = code("""
        |contract Merkle {
        |  function verify(bytes32 a, bytes32 b, function(bytes32, bytes32) view returns (bytes32) hasher)
        |    internal view returns (bytes32) {
        |    bytes32 h = hasher(a, b);
        |    return h;
        |  }
        |}
        |""".stripMargin)

    "give the parameter a function type carrying its signature" in {
      cpg.method.nameExact("verify").parameter.nameExact("hasher").typeFullName.l shouldBe
        List("function:bytes32(bytes32,bytes32)")
    }

    "recover the call's signature and return type from the variable" in {
      inside(cpg.call.nameExact("hasher").l) { case call :: Nil =>
        call.dispatchType shouldBe DispatchTypes.DYNAMIC_DISPATCH
        call.signature shouldBe "bytes32(bytes32,bytes32)"
        call.typeFullName shouldBe "bytes32"
      }
    }
  }

  "using-for on a struct and with several libraries" should {
    val cpg = code("""
        |struct Counter { uint256 value; }
        |library CounterLib { function increment(Counter storage c) internal { c.value += 1; } }
        |library ExtraLib { function reset(Counter storage c) internal { c.value = 0; } }
        |contract Holder {
        |  using CounterLib for Counter;
        |  using ExtraLib for Counter;
        |  Counter private counter;
        |  function bump() public {
        |    counter.increment();
        |    counter.reset();
        |  }
        |}
        |""".stripMargin)

    "resolve a library call on a struct-typed state variable" in {
      inside(cpg.call.nameExact("increment").l) { case call :: Nil =>
        call.methodFullName shouldBe "CounterLib.increment:void(Counter)"
        call.dispatchType shouldBe DispatchTypes.STATIC_DISPATCH
        call.argument.code.l shouldBe List("counter")
      }
    }

    "pick the library that declares the member when several are bound to the type" in {
      cpg.call.nameExact("reset").methodFullName.l shouldBe List("ExtraLib.reset:void(Counter)")
    }
  }
}
