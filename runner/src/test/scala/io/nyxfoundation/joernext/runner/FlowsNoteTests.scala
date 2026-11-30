package io.nyxfoundation.joernext.runner

import org.scalatest.OptionValues
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** "0 findings" has several meanings and only one of them is informative. A caller that reads an empty result as a
  * clean bill of health is the failure this guards against.
  */
class FlowsNoteTests extends AnyWordSpec with Matchers with OptionValues {

  private def note(findings: Int, sources: Int, entryParams: Int, sinks: Int): Option[String] =
    Flows.note(findings, sources, entryParams, sinks).strOpt

  "the note on a flows result" should {

    "say nothing when there are findings to read" in {
      note(findings = 3, sources = 10, entryParams = 2, sinks = 5) shouldBe None
    }

    "say that nothing was tagged at all" in {
      val n = note(0, 0, 0, 0).value
      n should include("nothing was tagged")
      n should include("says nothing about the code")
    }

    "say when there was nowhere for a flow to start" in {
      val n = note(0, sources = 0, entryParams = 0, sinks = 86).value
      n should include("86 dangerous calls")
      n should include("nowhere for a flow to start")
    }

    "say when there was nowhere for a flow to end" in {
      val n = note(0, sources = 4, entryParams = 1, sinks = 0).value
      n should include("5 possible flow starts")
      n should include("nowhere for a flow to end")
    }

    "warn that an entry-point-only search is weak" in {
      val n = note(0, sources = 0, entryParams = 24, sinks = 9).value
      n should include("24 entry-point parameters")
      n should include("not 'clean'")
    }

    "still name the dependency caveat on a real empty search" in {
      val n = note(0, sources = 12, entryParams = 3, sinks = 7).value
      n should include("no flow was found")
      n should include("Dependencies are not analysed")
    }
  }
}
