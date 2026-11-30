package io.nyxfoundation.joernext.runner

import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.codepropertygraph.generated.nodes.{AstNode, Tag}
import io.shiftleft.semanticcpg.language.*

/** Prints what the overlays tagged, grouped by tag value, with sample sites.
  *
  * The source and sink rules match on names and code patterns, so they are only as good as the sampling that checks
  * them. This is that sampling: it shows the code a rule actually matched, in the project a reviewer knows.
  */
object Tags {

  def print(cpg: Cpg, only: Option[String], samples: Int): Unit = {
    val tags = cpg.tag.l.filter(t => only.forall(_.equalsIgnoreCase(t.name)))
    if (tags.isEmpty) {
      println(only.map(name => s"no $name tags in this CPG").getOrElse("no tags in this CPG"))
      return
    }
    tags.groupBy(_.name).toSeq.sortBy(_._1).foreach { case (name, byName) =>
      println(s"\n== $name (${byName.size})")
      byName.groupBy(_.value).toSeq.sortBy { case (value, nodes) => (-nodes.size, value) }.foreach {
        case (value, nodes) =>
          println(f"  ${nodes.size}%5d  $value")
          nodes.take(samples).flatMap(site).foreach(line => println(s"           $line"))
      }
    }
  }

  /** `file:line  code` of the node a tag hangs on, shortened to one readable line. */
  private def site(tag: Tag): Option[String] = tag._taggedByIn.collectFirst { case node: AstNode =>
    val location = node.location
    val where    = s"${location.filename}:${location.lineNumber.getOrElse(0)}"
    val code     = node.code.replaceAll("\\s+", " ").take(90)
    s"$where  $code"
  }
}
