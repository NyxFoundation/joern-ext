package io.nyxfoundation.joernext.overlays

import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Python and Ruby get Joern's own naive linking in their post-processing; Java does not, so it shows the effect. */
class NameBasedCallLinkerTests extends AnyWordSpec with Matchers {

  "the name-based call linker" should {
    "link a call on an unknown receiver to the unique project method of that name, and skip ambiguous or generic ones" in {
      FrontendFixtures.javaCpg(
        Map(
          "Repo.java" -> """package demo;
            |public class Repo {
            |  public String getUserById(String id) { return id; }
            |  public String helper(String a, String b) { return a; }
            |}
            |""".stripMargin,
          "Other.java" -> """package demo;
            |public class Other {
            |  public String helper(String a) { return a; }
            |}
            |""".stripMargin,
          "Use.java" -> """package demo;
            |public class Use {
            |  void use(String x) {
            |    var repo = Unknown.make();
            |    repo.getUserById(x);
            |    repo.helper(x, x);
            |    repo.render(x);
            |  }
            |}
            |""".stripMargin
        )
      ) { cpg =>
        cpg.call.nameExact("getUserById").methodFullName.l.head should include("<unresolved")
        new io.joern.joernext.CallLinking().run(new LayerCreatorContext(cpg))
        cpg.call.nameExact("getUserById").methodFullName.l shouldBe List(
          "demo.Repo.getUserById:java.lang.String(java.lang.String)"
        )
        cpg.call.nameExact("getUserById").tag.nameExact(NameBasedCallLinker.Tag).size shouldBe 1
        cpg.call.nameExact("getUserById").callee(NoResolve).fullName.l shouldBe List(
          "demo.Repo.getUserById:java.lang.String(java.lang.String)"
        )
        cpg.call.nameExact("helper").tag.size shouldBe 0 // two candidates
        cpg.call.nameExact("render").tag.size shouldBe 0 // generic name
      }
    }

    "leave a call alone when the frontend named its declaring type and only missed the overload" in {
      FrontendFixtures.javaCpg(
        Map(
          "Store.java" -> """package demo;
            |public class Store {
            |  public void open() {}
            |}
            |""".stripMargin,
          "Use.java" -> """package demo;
            |import com.example.Session;
            |public class Use {
            |  void use(Session s) {
            |    s.open();
            |  }
            |}
            |""".stripMargin
        )
      ) { cpg =>
        // `com.example.Session` is not on the classpath, so the signature is unresolved -- but the
        // frontend knows exactly which type declares `open`, and `demo.Store.open` is not it. Linking
        // by name here is how 619 OWASP calls were moved off `HttpServletRequest.getSession` onto a
        // project `HibernateUtil.getSession`; see bench/callgraph.
        val before = cpg.call.nameExact("open").methodFullName.l
        before.head should startWith("com.example.Session.open")
        new io.joern.joernext.CallLinking().run(new LayerCreatorContext(cpg))
        cpg.call.nameExact("open").methodFullName.l shouldBe before
        cpg.call.nameExact("open").tag.size shouldBe 0
      }
    }
  }
}

class NameBasedCallLinkerJsTests extends AnyWordSpec with Matchers {
  "the name-based call linker (needs JOERN_HOME)" should {
    "link calls to functions assigned to properties" in {
      val ran = FrontendFixtures.viaJoernParse(
        "JSSRC",
        Map(
          "dao.js" -> """function UserDAO(db) {
            |  this.getUserById = function(id, cb) { cb(null, id); };
            |}
            |module.exports = { UserDAO };
            |""".stripMargin,
          "app.js" -> """const { UserDAO } = require("./dao");
            |const dao = new UserDAO({});
            |dao.getUserById(1, function(err, user) {});
            |""".stripMargin
        )
      ) { cpg =>
        new io.joern.joernext.CallLinking().run(new LayerCreatorContext(cpg))
        cpg.call.nameExact("getUserById").callee(NoResolve).fullName.l shouldBe List(
          "dao.js::program:UserDAO:<lambda>0"
        )
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }
}
