package io.nyxfoundation.joernext.runner

import io.joern.dataflowengineoss.semanticsloader.FullNameSemanticsParser
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.io.Source
import scala.util.Using

/** The bundled semantics are data, so the thing that can break them is a typo. These tests parse each file the way the
  * runner does and check the shapes the data-flow engine relies on.
  */
class SemanticsTests extends AnyWordSpec with Matchers {

  private val languages = List("solidity", "php", "javasrc", "pythonsrc")

  private def load(language: String): List[io.joern.dataflowengineoss.semanticsloader.FlowSemantic] = {
    val resource = s"semantics/$language.semantics"
    val text     = Option(getClass.getClassLoader.getResourceAsStream(resource))
      .map(stream => Using.resource(Source.fromInputStream(stream, "UTF-8"))(_.mkString))
      .getOrElse(fail(s"$resource is not on the classpath"))
    new FullNameSemanticsParser().parse(text)
  }

  "every bundled semantics file" should {
    languages.foreach { language =>
      s"parse and define method names for $language" in {
        val semantics = load(language)
        semantics.size should be > 20
        semantics.map(_.methodFullName).foreach { name =>
          withClue(s"$language: ") {
            name.trim should not be empty
            name should not include "  "
          }
        }
        semantics.map(_.methodFullName).distinct.size shouldBe semantics.size
      }
    }

    "use regular expressions only where the frontend's names carry a signature" in {
      def isRegex(name: String) = name.startsWith("^") || name.endsWith("$")
      // php2cpg names built-ins plainly, so exact names are right there
      load("php").map(_.methodFullName).filter(isRegex) shouldBe empty
      load("solidity").map(_.methodFullName).filter(isRegex) shouldBe empty
      // javasrc2cpg and pysrc2cpg qualify with a signature or a module path, so every entry is a pattern
      load("javasrc").map(_.methodFullName).filterNot(isRegex) shouldBe empty
      load("pythonsrc").map(_.methodFullName).filterNot(isRegex) shouldBe empty
    }

    "compile every regular expression" in {
      List("javasrc", "pythonsrc").foreach { language =>
        load(language).map(_.methodFullName).foreach { pattern =>
          withClue(s"$language: $pattern") { noException should be thrownBy pattern.r }
        }
      }
    }

    "declare sanitizers with no mapping so that taint stops" in {
      load("php").find(_.methodFullName == "htmlspecialchars").map(_.mappings) shouldBe Some(Nil)
      load("php").find(_.methodFullName == "mysqli_real_escape_string").map(_.mappings) shouldBe Some(Nil)
      load("php").find(_.methodFullName == "trim").map(_.mappings.size) shouldBe Some(1)
    }
  }
}
