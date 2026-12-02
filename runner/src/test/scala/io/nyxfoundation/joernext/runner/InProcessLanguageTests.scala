package io.nyxfoundation.joernext.runner

import io.shiftleft.codepropertygraph.generated.Cpg
import io.nyxfoundation.joernext.overlays.TypeStubResolution
import io.shiftleft.semanticcpg.language.*
import io.joern.joerncli.CpgBasedTool
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import io.shiftleft.semanticcpg.utils.ExternalCommand

import java.nio.file.{Files, Path, Paths}
import java.util.Comparator
import scala.util.Using

/** The claim these guard: these languages need no Joern distribution at all.
  *
  * `joernHome = None` is the whole point of the test. If a frontend ever starts needing the distribution's launcher,
  * `Pipeline.execute` falls back to `joern-parse` and fails here rather than silently depending on a machine that
  * happens to have `JOERN_HOME` set.
  */
class InProcessLanguageTests extends AnyWordSpec with Matchers {

  private def build(language: String, files: Map[String, String])(body: Cpg => Unit): Unit = {
    val dir = Files.createTempDirectory("joern-ext-inprocess")
    try {
      files.foreach { case (name, content) =>
        val file = dir.resolve(name)
        Files.createDirectories(file.getParent)
        Files.writeString(file, content)
      }
      val out = dir.resolve("out")
      Pipeline.execute(
        Main.Config(command = "run", input = dir.toString, out = out.toString, language = language, joernHome = None)
      ) shouldBe 0
      Using.resource(CpgBasedTool.loadFromFile(out.resolve("cpg.bin").toString))(body)
    } finally {
      Using.resource(Files.walk(dir))(_.sorted(Comparator.reverseOrder[Path]()).forEach(Files.delete(_)))
    }
  }

  "C, with no Joern distribution" should {
    "build a graph and carry argv into both a buffer copy and a command" in {
      build(
        "NEWC",
        Map("main.c" -> """#include <stdlib.h>
            |#include <string.h>
            |int main(int argc, char **argv) {
            |    char buf[16];
            |    strcpy(buf, argv[1]);
            |    system(buf);
            |    return 0;
            |}
            |""".stripMargin)
      ) { cpg =>
        cpg.method.nameExact("main").size shouldBe 1
        cpg.method.where(_.tag.nameExact("ENTRY_POINT")).name.l shouldBe List("main")
        cpg.call.nameExact("strcpy").where(_.tag.nameExact("SINK")).size shouldBe 1
        cpg.call.nameExact("system").where(_.tag.nameExact("SINK")).size shouldBe 1
      }
    }

    // c2cpg does not preprocess, so a macro is a call to a body-less stub and it is easy to assume the data stops
    // there. It does not: the expansion is in the AST under the call, and that is what gets analysed. Both the code
    // a macro hides and the sink a macro hides stay visible, and this pins that.
    "see through a function-like macro, both at the sink and on the way to it" in {
      build(
        "NEWC",
        Map("main.c" -> """#include <stdio.h>
            |#include <stdlib.h>
            |#include <string.h>
            |#define COPY(dst, src) strcpy((dst), (src))
            |#define RUN(cmd) system(cmd)
            |void through(void) {
            |    char buf[256];
            |    char cmd[512];
            |    fgets(buf, sizeof(buf), stdin);
            |    COPY(cmd, buf);
            |    system(cmd);
            |}
            |void hidden_sink(void) {
            |    char buf[256];
            |    fgets(buf, sizeof(buf), stdin);
            |    RUN(buf);
            |}
            |""".stripMargin)
      ) { cpg =>
        // the macro itself is a stub with no body, which is what makes the rest worth asserting
        cpg.method.fullName(".*:COPY:.*").forall(_.isExternal) shouldBe true
        // the expansion is a real call, tagged like any other
        cpg.call.nameExact("strcpy").where(_.tag.nameExact("SINK")).size shouldBe 1
        cpg.call.nameExact("system").where(_.tag.nameExact("SINK")).size shouldBe 2
      }
    }
  }

  // A guard like `if (s.length() > 0) v = s;` lost the taint entirely, because `length` was declared as a
  // sanitizer and an entry with no mappings tells the reaching-def pass the receiver is unused. It then drops
  // the edges into it, severing every later use of that variable. Six control-flow shapes, all six broken by
  // one wrong declaration, so all six are pinned here.
  "taint through ordinary control flow" should {
    val shapes = Map(
      "a_direct"    -> "sink(p);",
      "b_ifElse"    -> "String v; if (p.length() > 2) { v = p; } else { v = \"safe\"; } sink(v);",
      "c_whileFlag" -> "String v = \"\"; boolean f = true; while (f) { v = p; f = false; } sink(v);",
      "d_nestedIf"  -> "String v = \"\"; if (p != null) { if (p.length() > 0) { v = p; } } sink(v);",
      "e_switch"    -> "String v = \"\"; switch (p.length()) { case 1: v = p; break; default: v = \"safe\"; } sink(v);",
      "f_guarded"   -> "String v = \"x\"; if (p.length() > 0) v = p; sink(v);"
    )
    val body = shapes
      .map { case (name, stmt) =>
        s"""    public void $name(javax.servlet.http.HttpServletRequest r) throws Exception {
         |        String p = r.getParameter("x");
         |        $stmt
         |    }""".stripMargin
      }
      .mkString("\n")

    "survive every shape" in {
      build(
        "JAVASRC",
        Map("CF.java" -> s"""import javax.servlet.http.*;
           |import java.sql.*;
           |public class CF extends HttpServlet {
           |    Connection conn = null;
           |    void sink(String s) throws Exception { conn.createStatement().executeQuery("X" + s); }
           |$body
           |}
           |""".stripMargin)
      ) { cpg =>
        given io.joern.dataflowengineoss.queryengine.EngineContext =
          io.joern.dataflowengineoss.queryengine
            .EngineContext(Pipeline.semanticsOf(Main.Config(command = "flows", language = "JAVASRC"), "JAVASRC"))
        val report  = Flows.compute(cpg, "JAVASRC", Flows.Options())
        val reached = report("results").arr.map(_("source")("method").str.takeWhile(_ != ':')).toSet
        shapes.keys.foreach { name =>
          withClue(s"$name did not reach the sink; reached: $reached ") {
            reached.exists(_.endsWith(name)) shouldBe true
          }
        }
      }
    }
  }

  "Swift, with no Joern distribution" should {
    "recognise both a Vapor route and an app deep link, and the sinks they reach" in {
      build(
        "SWIFTSRC",
        Map("App.swift" -> """import Foundation
            |import Vapor
            |
            |func routes(_ app: Application) throws {
            |    app.get("search") { req -> String in
            |        let term = req.query["q"] ?? ""
            |        return String(format: term)
            |    }
            |}
            |
            |func application(_ app: UIApplication, openURL url: URL) -> Bool {
            |    let name = url.absoluteString
            |    try? name.write(toFile: "/tmp/x", atomically: true, encoding: .utf8)
            |    return true
            |}
            |""".stripMargin)
      ) { cpg =>
        val reasons = cpg.method.where(_.tag.nameExact("ENTRY_POINT")).tag.nameExact("ENTRY_POINT").value.l
        withClue(s"entry points: $reasons ") {
          reasons should contain("vapor:GET /search")
          reasons should contain("swift:app:lifecycle")
        }
        cpg.call.nameExact("write").where(_.tag.nameExact("SINK")).size should be >= 1
      }
    }

    // vapor/api-template reported no entry points at all until `router` was accepted alongside `app`. It also uses
    // the `use:` form, where the handler is a method reference rather than a closure.
    "recognise the older router spelling and the use: form" in {
      build(
        "SWIFTSRC",
        Map("routes.swift" -> """import Vapor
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
            |""".stripMargin)
      ) { cpg =>
        val reasons = cpg.method.where(_.tag.nameExact("ENTRY_POINT")).tag.nameExact("ENTRY_POINT").value.l
        withClue(s"entry points: $reasons ") {
          reasons should contain("vapor:GET /hello")
          reasons should contain("vapor:POST /todos")
        }
      }
    }
  }

  "PHP, with no Joern distribution" should {
    // The one in-process language with an external requirement: php2cpg runs the bundled PHP-Parser phar through a
    // system `php`. Skipped where there is none, which is also exactly what the runner refuses to guess about.
    "find the bundled phar and carry both superglobals to their sinks" in {
      if (ExternalCommand.run(Seq("php", "--version"), Some(Paths.get("."))).exitCode != 0) {
        cancel("no `php` on PATH")
      }
      build(
        "PHP",
        Map("vuln.php" -> """<?php
            |function lookup($conn) {
            |  $id = $_GET['id'];
            |  mysqli_query($conn, "SELECT * FROM users WHERE id = '" . $id . "'");
            |  system("ping " . $_POST['host']);
            |}
            |""".stripMargin)
      ) { cpg =>
        cpg.method.nameExact("lookup").size shouldBe 1
        cpg.call.nameExact("mysqli_query").where(_.tag.nameExact("SINK")).size shouldBe 1
        cpg.call.nameExact("system").where(_.tag.nameExact("SINK")).size shouldBe 1
      }
    }
  }

  "Go, with no Joern distribution" should {
    "find the bundled goastgen and carry a request parameter into exec.Command" in {
      build(
        "GOLANG",
        Map(
          "go.mod"  -> "module example.com/demo\n\ngo 1.21\n",
          "main.go" -> """package main
            |
            |import (
            |  "net/http"
            |  "os/exec"
            |)
            |
            |func handler(w http.ResponseWriter, r *http.Request) {
            |  cmd := r.URL.Query().Get("cmd")
            |  exec.Command("sh", "-c", cmd).Run()
            |}
            |""".stripMargin
        )
      ) { cpg =>
        cpg.method.nameExact("handler").size shouldBe 1
        cpg.call.nameExact("Command").where(_.tag.nameExact("SINK")).size shouldBe 1
        // r.URL.Query() is a request read, not a database call: the Go sql rule excludes it by receiver
        cpg.call.code(".*URL.Query.*").where(_.tag.nameExact("SINK")).size shouldBe 0
        // The second and third links of `r.URL.Query().Get("cmd")` are only resolvable against the standard
        // library's own declarations; without them gosrc2cpg writes the receiver expression where a type belongs.
        cpg.call.nameExact("Query").methodFullName.l shouldBe List("net/url.URL.Query")
        cpg.call.nameExact("Get").methodFullName.l shouldBe List("net/url.Values.Get")
        cpg.call.nameExact("Get").tag.nameExact(TypeStubResolution.Tag).size shouldBe 1
      }
    }

    "pick the right half of a two-value return, and leave the call alone when nothing fits" in {
      build(
        "GOLANG",
        Map(
          "go.mod"  -> "module example.com/demo\n\ngo 1.21\n",
          "main.go" -> """package main
            |
            |import "os"
            |
            |func name() string {
            |  f, err := os.CreateTemp("", "x")
            |  if err != nil {
            |    return err.Error()
            |  }
            |  return f.Name()
            |}
            |""".stripMargin
        )
      ) { cpg =>
        // `f` and `err` carry the same unknown type, so the halves of `(*os.File, error)` are told apart by which
        // one has the member being called: only *os.File has `Name`.
        cpg.call.nameExact("Name").methodFullName.l shouldBe List("os.File.Name")
        // `error` is a builtin, declared in no package and so in no stub table. Nothing fits, and the resolver
        // leaves the call as the frontend left it rather than picking the other half.
        cpg.call.nameExact("Error").tag.nameExact(TypeStubResolution.Tag).size shouldBe 0
      }
    }

    "put a dot-imported call back in the package it came from" in {
      build(
        "GOLANG",
        Map(
          "go.mod"           -> "module example.com/demo\n\ngo 1.21\n",
          "helper/helper.go" -> """package helper
            |
            |func Shout(s string) string { return s + "!" }
            |""".stripMargin,
          "main.go" -> """package main
            |
            |import (
            |	. "example.com/demo/helper"
            |	"os/exec"
            |)
            |
            |func run(x string) {
            |	exec.Command("sh", "-c", Shout(x)).Run()
            |}
            |""".stripMargin
        )
      ) { cpg =>
        // A dot-import puts the imported package's names into this file's scope, so `Shout` is a call into
        // helper. gosrc2cpg attributes it to `main`, where no such function exists and no body can be reached.
        cpg.call.nameExact("Shout").methodFullName.l shouldBe List("example.com/demo/helper.Shout")
        cpg.call.nameExact("Shout").callee(NoResolve).filterNot(_.isExternal).size shouldBe 1
      }
    }

    "name a promoted method after the type that declares it" in {
      build(
        "GOLANG",
        Map(
          "go.mod"       -> "module example.com/demo\n\ngo 1.21\n",
          "demo_test.go" -> """package demo
            |
            |import "testing"
            |
            |func TestThing(t *testing.T) {
            |	t.Fatal("no")
            |}
            |""".stripMargin
        )
      ) { cpg =>
        // `Fatal` is in *testing.T's method set through the embedded `common`, which is where the body is.
        cpg.call.nameExact("Fatal").methodFullName.l shouldBe List("testing.common.Fatal")
      }
    }
  }

  "C#, with no Joern distribution" should {
    // csharpsrc2cpg names a call after the type it was made on, not the type that declares the method, so an
    // inherited call points at a name no type has while the base class holds the body. On Newtonsoft.Json that was
    // 2896 of 7780 calls, and the resolution ratio doubled when they were pointed at the hierarchy instead.
    "follow an inherited call up to the class that declares it" in {
      build(
        "CSHARPSRC",
        Map("Writers.cs" -> """namespace Demo
            |{
            |    public class Writer
            |    {
            |        protected void Emit(string text) { System.Console.Write(text); }
            |    }
            |
            |    public class JsonWriter : Writer
            |    {
            |        public void WriteName(string name) { Emit(name); }
            |    }
            |}
            |""".stripMargin)
      ) { cpg =>
        cpg.method
          .fullName(".*JsonWriter.WriteName.*")
          .call
          .nameExact("Emit")
          .callee(NoResolve)
          .filterNot(_.isExternal)
          .fullName
          .l shouldBe List("Demo.Writer.Emit:System.Void(System.String)")
      }
    }
  }

  "Ruby, with no Joern distribution" should {
    // rubysrc2cpg lowers `X.new(..)` to a temporary plus an `initialize` call, and the `<operator>.alloc` between
    // them carries no type and no children: the class survives only in the call's code. Every such call then
    // resolves to `__core.Array.initialize`, which is right for an array literal and wrong for a constructor --
    // 305 of them in one subtree of discourse.
    "send a constructor call to the class the source named" in {
      build(
        "RUBYSRC",
        Map("app/models/report.rb" -> """class Report
            |  def initialize(name)
            |    @name = name
            |  end
            |end
            |
            |class Runner
            |  def run(name)
            |    Report.new(name)
            |  end
            |end
            |""".stripMargin)
      ) { cpg =>
        cpg.method
          .fullName(".*Runner.run")
          .call
          .nameExact("initialize")
          .methodFullName
          .l shouldBe List("app/models/report.rb:<main>.Report.initialize")
      }
    }
  }

  "JavaScript, with no Joern distribution" should {
    "find the bundled astgen and recognise the Express route" in {
      build(
        "JSSRC",
        Map("app.js" -> """const express = require('express');
            |const { exec } = require('child_process');
            |const app = express();
            |app.get('/run', (req, res) => { exec(req.query.cmd); });
            |""".stripMargin)
      ) { cpg =>
        cpg.method.where(_.tag.nameExact("ENTRY_POINT")).tag.nameExact("ENTRY_POINT").value.l shouldBe
          List("express:GET /run")
        cpg.call.nameExact("exec").where(_.tag.nameExact("SINK")).size should be >= 1
      }
    }

    // jssrc2cpg resolves a method call by name across the file and leaves AST_PARENT_FULL_NAME empty, so the
    // receiver's type -- which it recorded correctly on the very same call -- decided nothing. On zod that put 37
    // calls inside ZodString onto ZodDate's method.
    "send a call to the method of the receiver's own class, not to another class of the same name" in {
      build(
        "JSSRC",
        Map("shapes.js" -> """class Circle {
            |  area() { return 1; }
            |  describe() { return this.area(); }
            |}
            |class Square {
            |  area() { return 2; }
            |  describe() { return this.area(); }
            |}
            |module.exports = { Circle, Square };
            |""".stripMargin)
      ) { cpg =>
        cpg.method
          .fullName(".*Circle:describe")
          .call
          .nameExact("area")
          .methodFullName
          .l shouldBe List("shapes.js::program:Circle:area")
        cpg.method
          .fullName(".*Square:describe")
          .call
          .nameExact("area")
          .methodFullName
          .l shouldBe List("shapes.js::program:Square:area")
      }
    }
  }

  "Kotlin, with no Joern distribution" should {
    "build a graph from a Gradle-shaped source tree" in {
      // kotlin2cpg finds no files in a flat directory, which is its own behaviour and not ours: the distribution's
      // launcher does the same. A conventional source root is what it looks for.
      build(
        "KOTLIN",
        Map("src/main/kotlin/Greeter.kt" -> """class Greeter {
            |    fun greet(name: String): String = "hello " + name
            |}
            |""".stripMargin)
      ) { cpg =>
        cpg.method.nameExact("greet").size should be >= 1
      }
    }
  }
}
