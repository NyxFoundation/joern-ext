package io.nyxfoundation.joernext.runner

import io.joern.dataflowengineoss.semanticsloader.FullNameSemanticsParser
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.io.Source
import scala.util.Using

/** Joern's semantics grammar drops an entry when a blank line follows a mapping, so the runner normalises the text
  * before parsing. These tests would catch a regression in that normalisation, and a typo that costs an entry.
  */
class SemanticsCountTest extends AnyWordSpec with Matchers {

  /** The shapes that make Joern's lexer swallow an entry. The first report of this (joernio/joern#6594) only found the
    * blank line; the maintainer identified the broader cause, that `WHITESPACE` contains `\n`, so any line break
    * followed by more whitespace is one skippable token. Each case below loses `htmlspecialchars` without the runner's
    * normalisation.
    */
  "the runner's normalisation" should {
    val cases = Map(
      "a blank line after a mapping"    -> "\"trim\" 1->-1\n\n\"htmlspecialchars\"\n",
      "a blank line, CRLF"              -> "\"trim\" 1->-1\r\n\r\n\"htmlspecialchars\"\r\n",
      "trailing spaces after a mapping" -> "\"trim\" 1->-1   \n\"htmlspecialchars\"\n",
      "a trailing tab after a mapping"  -> "\"trim\" 1->-1\t\n\"htmlspecialchars\"\n",
      "an indented next entry"          -> "\"trim\" 1->-1\n  \"htmlspecialchars\"\n"
    )
    cases.foreach { case (name, text) =>
      s"keep both entries across $name" in {
        val parsed = new FullNameSemanticsParser().parse(Pipeline.normalizeSemantics(text)).map(_.methodFullName)
        parsed should contain theSameElementsAs List("trim", "htmlspecialchars")
      }
      s"still need the normalisation for $name" in {
        // The signal for deleting the workaround. While the upstream bug is present this passes; once the pinned
        // Joern carries the fix it CANCELS rather than fails, so the weekly upstream-bump PR still gets opened and
        // its log carries the instruction. A failure here would stop that workflow before it opens anything.
        val raw = new FullNameSemanticsParser().parse(text).map(_.methodFullName)
        if (raw.sizeIs > 1) {
          cancel(
            s"Joern ${Versions.joern} no longer loses an entry across $name: joernio/joern#6599 has reached the " +
              "pinned release. When every case here cancels, delete Pipeline.normalizeSemantics, its call sites " +
              "and these tests."
          )
        }
        raw should have size 1
      }
    }
  }

  "the parser, with the runner's normalisation" should {
    List("solidity", "php", "javasrc", "pythonsrc").foreach { language =>
      s"keep every entry of $language.semantics" in {
        val resource = s"semantics/$language.semantics"
        val text     = Option(getClass.getClassLoader.getResourceAsStream(resource))
          .map(stream => Using.resource(Source.fromInputStream(stream, "UTF-8"))(_.mkString))
          .getOrElse(fail(s"$resource is not on the classpath"))
        val declared = text.linesIterator.filter(_.trim.startsWith("\"")).map(_.trim.split("\"")(1)).toList
        val parsed   = new FullNameSemanticsParser().parse(Pipeline.normalizeSemantics(text)).map(_.methodFullName)
        withClue(s"lost: ${declared.diff(parsed).mkString(", ")} ") { parsed should contain theSameElementsAs declared }
      }
    }
  }
}
