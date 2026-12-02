package io.joern.solidity2cpg.passes.ast

import io.joern.solidity2cpg.testfixtures.Solidity2CpgSuite
import io.shiftleft.semanticcpg.language.*

/** Overload resolution, and the two things it needs to work: a stable name for a nested type, and a type for the fields
  * of a struct.
  *
  * A library written over a generic container -- OpenZeppelin's `EnumerableMap` is the pattern -- overloads a name on
  * nothing but its first parameter, and the overload for one container calls the overload for another. Choosing by
  * argument count alone takes whichever was declared first, which is usually the function doing the calling, so the
  * graph gains a recursion the program does not have and loses the edge it does.
  */
class OverloadTests extends Solidity2CpgSuite {

  "a library overloading on a struct parameter" should {
    val cpg = code("""
        |library Store {
        |  struct Inner { uint256 n; }
        |  struct Outer { Inner _inner; }
        |
        |  function put(Inner storage s, uint256 v) internal { s.n = v; }
        |  function put(Outer storage s, uint256 v) internal { put(s._inner, v); }
        |}
        |""".stripMargin)

    "name a nested type the same way wherever it appears" in {
      // The signature of `put` is built before its body is walked. If the contract's own types are not registered
      // by then, the parameter reads `Inner` while the method node says `Store.Inner`, and a call resolved through
      // the signature names a method that no node has.
      cpg.method.nameExact("put").fullName.sorted.l shouldBe List(
        "Store.put:void(Store.Inner,uint256)",
        "Store.put:void(Store.Outer,uint256)"
      )
    }

    "give a struct field the type it was declared with" in {
      cpg.call.code("s._inner").typeFullName.l shouldBe List("Store.Inner")
    }

    "resolve the inner call to the other overload, not to itself" in {
      val inner = cpg.method.fullNameExact("Store.put:void(Store.Outer,uint256)").call.nameExact("put").l
      inner.methodFullName.l shouldBe List("Store.put:void(Store.Inner,uint256)")
      inner.callee(NoResolve).fullName.l shouldBe List("Store.put:void(Store.Inner,uint256)")
    }
  }

  "overloads that differ only in an array element type" should {
    val cpg = code("""
        |library Pick {
        |  function at(uint256[] storage a, uint256 i) internal view returns (uint256) { return a[i]; }
        |  function at(address[] storage a, uint256 i) internal view returns (address) { return a[i]; }
        |  function first(address[] storage a) internal view returns (address) { return at(a, 0); }
        |}
        |""".stripMargin)

    "choose by the argument's type" in {
      cpg.method
        .fullNameExact("Pick.first:address(address[])")
        .call
        .nameExact("at")
        .methodFullName
        .l shouldBe List("Pick.at:address(address[],uint256)")
    }
  }
}
