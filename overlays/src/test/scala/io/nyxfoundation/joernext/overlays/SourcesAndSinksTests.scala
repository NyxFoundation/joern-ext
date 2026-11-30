package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class SourcesAndSinksTests extends AnyWordSpec with Matchers {

  private def run(cpg: Cpg): Unit = new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))

  private def values(cpg: Cpg, name: String): List[String] = cpg.tag.nameExact(name).value.l.distinct.sorted

  "the Vapor route model" should {
    // vapor/api-template reported no entry points at all until `router` was accepted alongside `app`, and it also
    // uses the `use:` form where the handler is a method reference rather than a closure.
    "recognise both the closure form and the use: form, on either receiver" in {
      FrontendFixtures.swiftCpg(Map("routes.swift" -> """import Vapor
            |
            |final class TodoController {
            |    func create(_ req: Request) throws -> String {
            |        return req.query["title"] ?? ""
            |    }
            |}
            |
            |func routes(_ router: Router) throws {
            |    let todoController = TodoController()
            |    router.get("hello") { req in
            |        return req.query["q"] ?? ""
            |    }
            |    router.post("todos", use: todoController.create)
            |}
            |""".stripMargin)) { cpg =>
        run(cpg)
        val reasons = cpg.method
          .where(_.tag.nameExact(FrameworkModels.TagEntryPoint))
          .tag
          .nameExact(FrameworkModels.TagEntryPoint)
          .value
          .l
        withClue(s"entry points: $reasons ") {
          reasons should contain("vapor:GET /hello")
          reasons should contain("vapor:POST /todos")
        }
      }
    }
  }

  "C sources and sinks" should {
    "tag argv, the input calls, and the memory-safety and command sinks" in {
      FrontendFixtures.cCpg(Map("main.c" -> """#include <stdlib.h>
            |#include <string.h>
            |#include <stdio.h>
            |int main(int argc, char **argv) {
            |    char buf[16];
            |    char *home = getenv("HOME");
            |    strcpy(buf, argv[1]);
            |    sprintf(buf, "%s", home);
            |    system(buf);
            |    printf(buf);
            |    fopen(argv[2], "r");
            |    return 0;
            |}
            |""".stripMargin)) { cpg =>
        run(cpg)
        values(cpg, SourcesAndSinks.SinkTag) should contain allOf (
          "c:buffer:unbounded-copy",
          "c:command:exec",
          "c:format:format-string",
          "c:file:path"
        )
        values(cpg, SourcesAndSinks.SourceTag) should contain("c:input:environment")
        cpg.call.nameExact("strcpy").where(_.tag.nameExact(SourcesAndSinks.SinkTag)).size shouldBe 1
        cpg.call.nameExact("system").where(_.tag.nameExact(SourcesAndSinks.SinkTag)).size shouldBe 1
        cpg.call.nameExact("getenv").where(_.tag.nameExact(SourcesAndSinks.SourceTag)).size shouldBe 1
      }
    }

    "treat main as the entry point" in {
      FrontendFixtures.cCpg(Map("m.c" -> "int main(int argc, char **argv) { return 0; }\n")) { cpg =>
        run(cpg)
        values(cpg, FrameworkModels.TagEntryPoint) shouldBe List("c:entry:main")
      }
    }

    "treat a libFuzzer harness as the entry point, because its input is attacker-controlled by premise" in {
      FrontendFixtures.cCpg(Map("fuzz.c" -> """#include <stddef.h>
            |#include <stdint.h>
            |int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) { return 0; }
            |""".stripMargin)) { cpg =>
        run(cpg)
        values(cpg, FrameworkModels.TagEntryPoint) shouldBe List("c:entry:libfuzzer")
      }
    }
  }

  "the entry-point parameter filter" should {
    // 139 of 594 findings across the bench corpus started from one of these before it existed.
    "skip the object and the framework's own response and continuation" in {
      List("this", "self", "res", "response", "next", "callback", "done", "This", "RES").foreach { name =>
        withClue(s"$name ") {
          SourcesAndSinks.isPlumbingParameter(name, hasOwnSourceTag = false) shouldBe true
        }
      }
    }

    "keep anything a rule already recognised as input, however it is named" in {
      // a Spring `@RequestParam String response` carries its own SOURCE tag
      SourcesAndSinks.isPlumbingParameter("response", hasOwnSourceTag = true) shouldBe false
    }

    "keep ordinary parameters" in {
      List("req", "request", "id", "name", "to", "amount").foreach { name =>
        withClue(s"$name ") {
          SourcesAndSinks.isPlumbingParameter(name, hasOwnSourceTag = false) shouldBe false
        }
      }
    }
  }

  "the Ruby file sink rule" should {
    // `require` means two unrelated things in a Rails codebase and only one of them is a sink.
    "tag send_file but not params.require" in {
      FrontendFixtures.rubyCpg(Map("downloads_controller.rb" -> """class DownloadsController < ApplicationController
            |  def create
            |    params.require(:field)
            |    send_file(params[:path])
            |  end
            |end
            |""".stripMargin)) { cpg =>
        run(cpg)
        cpg.call.nameExact("send_file").where(_.tag.nameExact(SourcesAndSinks.SinkTag)).size shouldBe 1
        withClue("params.require(:field) is Strong Parameters, and was every false positive this rule had ") {
          cpg.call.nameExact("require").where(_.tag.nameExact(SourcesAndSinks.SinkTag)).size shouldBe 0
        }
      }
    }
  }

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
