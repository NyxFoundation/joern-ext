package io.nyxfoundation.joernext.runner

import io.joern.dataflowengineoss.language.*
import io.joern.dataflowengineoss.queryengine.EngineContext
import io.joern.dataflowengineoss.semanticsloader.Semantics
import io.joern.joerncli.CpgBasedTool
import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.codepropertygraph.generated.nodes.{Call, CfgNode}
import io.shiftleft.semanticcpg.language.*
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.file.{Files, Path}
import java.util.Comparator
import scala.util.Using

/** The end-to-end claim this project makes: a tagged CPG answers "does attacker input reach a dangerous call" without
  * the query knowing anything about the project. These tests run the real runner over a small project and ask it.
  *
  * They need a Joern distribution (`JOERN_HOME`) and, for PHP, a `php` interpreter, and skip themselves otherwise.
  */
class TaintEndToEndTests extends AnyWordSpec with Matchers {

  private val joernHome = sys.env.get("JOERN_HOME")

  /** solidity2cpg looks for its astgen binary next to its own classes, which is not where the runner's test JVM
    * resolves to, and exits the process when it cannot find it. Only run the Solidity case when the binary is named
    * explicitly.
    */
  private def canRun(language: String): Boolean =
    joernHome.isDefined && (language != "SOLIDITY" || sys.env.contains("SOLIDITY_ASTGEN_BIN"))

  private def withProject(language: String, files: Map[String, String])(body: (Cpg, Semantics) => Unit): Boolean =
    joernHome.filter(_ => canRun(language)).exists { home =>
      val dir = Files.createTempDirectory("joern-ext-taint")
      try {
        files.foreach { case (name, content) =>
          val file = dir.resolve(name)
          Files.createDirectories(file.getParent)
          Files.writeString(file, content)
        }
        val out    = dir.resolve("out")
        val config = Main.Config(
          command = "run",
          input = dir.toString,
          out = out.toString,
          language = language,
          joernHome = Some(home)
        )
        Pipeline.execute(config) shouldBe 0
        Using.resource(CpgBasedTool.loadFromFile(out.resolve("cpg.bin").toString)) { cpg =>
          body(cpg, Pipeline.semanticsOf(config, language))
        }
        true
      } finally {
        Using.resource(Files.walk(dir))(_.sorted(Comparator.reverseOrder[Path]()).forEach(Files.delete(_)))
      }
    }

  /** Flows from everything tagged SOURCE, and from the parameters of every entry point, into everything tagged SINK. */
  private def sourceToSinkFlows(cpg: Cpg)(using EngineContext): Int = {
    val tagged =
      cpg.tag.nameExact("SOURCE").l.flatMap(_._taggedByIn.l).collect { case n: CfgNode => n }.iterator
    val entryParam = cpg.method.where(_.tag.nameExact("ENTRY_POINT")).parameter
    val sinks      =
      cpg.tag.nameExact("SINK").l.flatMap(_._taggedByIn.l).collect { case c: Call => c }.iterator.argument
    sinks.reachableByFlows(tagged, entryParam).size
  }

  "PHP" should {
    "carry $_GET into mysqli_query, and stop at a sanitizer" in {
      val ran = withProject(
        "PHP",
        Map(
          "vuln.php" -> """<?php
              |function lookup($conn) {
              |  $id = $_GET['id'];
              |  mysqli_query($conn, "SELECT * FROM users WHERE id = '" . $id . "'");
              |}
              |""".stripMargin,
          "safe.php" -> """<?php
              |function search($conn) {
              |  $name = $_GET['name'];
              |  $clean = mysqli_real_escape_string($conn, $name);
              |  mysqli_query($conn, "SELECT * FROM users WHERE name = '" . $clean . "'");
              |}
              |""".stripMargin
        )
      ) { (cpg, semantics) =>
        given EngineContext = EngineContext(semantics)
        cpg.tag.nameExact("SOURCE").size should be >= 2
        cpg.tag.nameExact("SINK").size should be >= 2
        val sources = cpg.tag.nameExact("SOURCE").l.flatMap(_._taggedByIn.l).collect { case n: CfgNode => n }
        val flows   = cpg.call.nameExact("mysqli_query").argument.reachableByFlows(sources.iterator).l
        val files   = flows.flatMap(_.elements.lastOption).flatMap(_.file.name.headOption).distinct
        withClue(s"flows reached: $files ") {
          files should contain("vuln.php")
          files should not contain "safe.php"
        }
      }
      if (!ran) info("skipped: JOERN_HOME (and for Solidity SOLIDITY_ASTGEN_BIN) not set")
    }
  }

  "the flows command" should {
    "report the vulnerable call as a finding, and say which argument the data arrives at" in {
      val ran = withProject(
        "PHP",
        Map(
          "vuln.php" -> """<?php
              |function lookup($conn) {
              |  $id = $_GET['id'];
              |  mysqli_query($conn, "SELECT * FROM users WHERE id = '" . $id . "'");
              |}
              |""".stripMargin,
          "safe.php" -> """<?php
              |function search($conn) {
              |  $name = $_GET['name'];
              |  $clean = mysqli_real_escape_string($conn, $name);
              |  mysqli_query($conn, "SELECT * FROM users WHERE name = '" . $clean . "'");
              |}
              |""".stripMargin
        )
      ) { (cpg, semantics) =>
        given EngineContext = EngineContext(semantics)
        val report          = Flows.compute(cpg, "PHP", Flows.Options())
        val results         = report("results").arr.toList

        report("sinks").num should be > 0.0
        results should not be empty

        val sqlFindings = results.filter(_("sink")("name").str == "mysqli_query")
        withClue(s"findings: ${results.map(f => f("sink")("file").str -> f("sink")("line").num)} ") {
          sqlFindings.map(_("sink")("file").str).distinct should contain only "vuln.php"
        }
        every(sqlFindings.map(_("category").str)) shouldBe "sql"
        every(sqlFindings.map(_("steps").arr.size)) should be > 1
        every(sqlFindings.map(_("source")("kind").str)) shouldBe "SOURCE"
        every(sqlFindings.flatMap(_("source")("tags").arr.map(_.str))) shouldBe "php:request:superglobal"

        // One finding per source and call, listing the arguments the data reached. The query string is argument 2
        // of mysqli_query; argument 1 is the connection, which the engine also marks because an undeclared call
        // over-approximates. Reporting both indices is what lets a consumer keep the first and drop the second.
        val arguments = sqlFindings.flatMap(_("sink")("arguments").arr.map(_.num))
        withClue(s"arguments reached: $arguments ") { arguments should contain(2.0) }
        sqlFindings should have size 1
      }
      if (!ran) info("skipped: JOERN_HOME not set")
    }
  }

  "Solidity" should {
    "carry an entry point's parameter into a low-level call" in {
      val ran = withProject(
        "SOLIDITY",
        Map("Bank.sol" -> """contract Bank {
              |  function withdraw(address payable to, uint amount) external {
              |    (bool ok, ) = to.call{value: amount}("");
              |    require(ok);
              |  }
              |}
              |""".stripMargin)
      ) { (cpg, semantics) =>
        given EngineContext = EngineContext(semantics)
        sourceToSinkFlows(cpg) should be > 0
      }
      if (!ran) info("skipped: JOERN_HOME (and for Solidity SOLIDITY_ASTGEN_BIN) not set")
    }
  }
}
