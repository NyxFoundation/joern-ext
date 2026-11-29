package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class SourcesAndSinksTests extends AnyWordSpec with Matchers {

  private def run(cpg: Cpg): Unit = new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))

  private def values(cpg: Cpg, name: String): List[String] = cpg.tag.nameExact(name).value.l.distinct.sorted

  "Python sources and sinks" should {
    "tag request members and dangerous calls" in {
      FrontendFixtures.pythonCpg(Map("views.py" -> """import os, subprocess, pickle
            |def view(request):
            |    name = request.GET.get("name")
            |    os.system("ping " + name)
            |    subprocess.Popen(["ls", name])
            |    cursor.execute("SELECT * FROM t WHERE n = '%s'" % name)
            |    pickle.loads(request.body)
            |    eval(name)
            |    return name
            |""".stripMargin)) { cpg =>
        run(cpg)
        values(cpg, SourcesAndSinks.SourceTag) shouldBe List("python:request:request")
        values(cpg, SourcesAndSinks.SinkTag) shouldBe List(
          "python:code:eval",
          "python:command:subprocess",
          "python:deserialize:pickle",
          "python:sql:execute"
        )
        cpg.call.nameExact("system").tag.nameExact(SourcesAndSinks.SinkTag).size should be >= 1
        cpg.call.nameExact("Popen").tag.nameExact(SourcesAndSinks.SinkTag).size should be >= 1
        cpg.call.codeExact("request.GET").tag.nameExact(SourcesAndSinks.SourceTag).size should be >= 1
      }
    }
  }

  "Java sources and sinks" should {
    "tag servlet parameters, Spring bindings and JDBC/command sinks" in {
      FrontendFixtures.javaCpg(Map("C.java" -> """package demo;
            |import javax.servlet.http.*;
            |import java.sql.*;
            |import org.springframework.web.bind.annotation.*;
            |public class C {
            |  @GetMapping("/x")
            |  public String x(@RequestParam String q, HttpServletRequest req) throws Exception {
            |    String p = req.getParameter("p");
            |    Statement st = null;
            |    st.executeQuery("select " + p);
            |    Runtime.getRuntime().exec(q);
            |    return p;
            |  }
            |}
            |""".stripMargin)) { cpg =>
        run(cpg)
        values(cpg, SourcesAndSinks.SourceTag) shouldBe List("java:request:servlet", "java:request:spring-binding")
        values(cpg, SourcesAndSinks.SinkTag) shouldBe List("java:command:runtime", "java:sql:jdbc")
        cpg.method.nameExact("x").parameter.nameExact("q").tag.size shouldBe 1
      }
    }
  }

  "PHP sources and sinks (needs JOERN_HOME and php)" should {
    "tag superglobals and the classic sinks" in {
      val ran = FrontendFixtures.viaJoernParse(
        "PHP",
        Map("login.php" -> """<?php
            |$u = $_POST['user'];
            |$r = mysqli_query($conn, "SELECT * FROM users WHERE name = '$u'");
            |system("ping " . $_GET['host']);
            |echo $u;
            |include($_GET['page']);
            |""".stripMargin)
      ) { cpg =>
        run(cpg)
        values(cpg, SourcesAndSinks.SourceTag) shouldBe List("php:request:superglobal")
        values(cpg, SourcesAndSinks.SinkTag) should contain allOf (
          "php:command:shell",
          "php:sql:query",
          "php:xss:output"
        )
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }
}
