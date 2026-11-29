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
