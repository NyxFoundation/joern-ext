package io.nyxfoundation.joernext.runner

import io.shiftleft.codepropertygraph.generated.Cpg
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
