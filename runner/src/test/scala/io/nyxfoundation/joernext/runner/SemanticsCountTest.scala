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
