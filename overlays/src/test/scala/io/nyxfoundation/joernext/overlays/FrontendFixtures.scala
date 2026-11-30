package io.nyxfoundation.joernext.overlays

import io.joern.javasrc2cpg.{Config as JavaConfig, JavaSrc2Cpg}
import io.joern.pysrc2cpg.{Py2CpgOnFileSystem, Py2CpgOnFileSystemConfig}
import io.joern.rubysrc2cpg.{Config as RubyConfig, RubySrc2Cpg}
import io.joern.x2cpg.X2Cpg
import io.joern.x2cpg.frontendspecific.{javasrc2cpg, pysrc2cpg, rubysrc2cpg}
import io.joern.x2cpg.passes.frontend.XTypeRecoveryConfig
import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import io.shiftleft.semanticcpg.utils.ExternalCommand
import io.joern.joerncli.CpgBasedTool

import java.nio.file.{Files, Path}
import scala.util.Using

/** Builds CPGs for the framework-model tests: in-process for the pure-JVM frontends, through `$JOERN_HOME/joern-parse`
  * for the others (those tests are skipped when JOERN_HOME is not set).
  */
object FrontendFixtures {

  def withProject(files: Map[String, String])(body: Path => Unit): Unit = {
    val dir = Files.createTempDirectory("joern-ext-fixture")
    try {
      files.foreach { case (name, content) =>
        val file = dir.resolve(name)
        Files.createDirectories(file.getParent)
        Files.writeString(file, content)
      }
      body(dir)
    } finally {
      Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(Files.delete(_)))
    }
  }

  private def finish(cpg: Cpg, postProcessing: Option[io.shiftleft.semanticcpg.layers.LayerCreator]): Cpg = {
    X2Cpg.applyDefaultOverlays(cpg)
    postProcessing.foreach(_.run(new LayerCreatorContext(cpg)))
    cpg
  }

  def javaCpg(files: Map[String, String])(body: Cpg => Unit): Unit = withProject(files) { dir =>
    val cpg = new JavaSrc2Cpg().createCpg(JavaConfig().withInputPath(dir.toString)).get
    Using.resource(finish(cpg, Some(new javasrc2cpg.JavaPostProcessing(XTypeRecoveryConfig()))))(body)
  }

  def pythonCpg(files: Map[String, String])(body: Cpg => Unit): Unit = withProject(files) { dir =>
    val cpg = new Py2CpgOnFileSystem().createCpg(Py2CpgOnFileSystemConfig().withInputPath(dir.toString)).get
    Using.resource(finish(cpg, Some(new pysrc2cpg.PythonPostProcessing(XTypeRecoveryConfig()))))(body)
  }

  def swiftCpg(files: Map[String, String])(body: Cpg => Unit): Unit = withProject(files) { dir =>
    val cpg = new io.joern.swiftsrc2cpg.SwiftSrc2Cpg()
      .createCpg(io.joern.swiftsrc2cpg.Config().withInputPath(dir.toString))
      .get
    Using.resource(finish(cpg, None))(body)
  }

  def cCpg(files: Map[String, String])(body: Cpg => Unit): Unit = withProject(files) { dir =>
    val cpg = new io.joern.c2cpg.C2Cpg().createCpg(io.joern.c2cpg.Config().withInputPath(dir.toString)).get
    Using.resource(finish(cpg, None))(body)
  }

  def rubyCpg(files: Map[String, String])(body: Cpg => Unit): Unit = withProject(files) { dir =>
    val cpg = new RubySrc2Cpg().createCpg(RubyConfig().withInputPath(dir.toString)).get
    Using.resource(finish(cpg, Some(new rubysrc2cpg.RubyPostProcessing())))(body)
  }

  val joernHome: Option[String] = sys.env.get("JOERN_HOME")

  /** Runs joern-parse of the distribution at JOERN_HOME; `None` when it is not configured. */
  def viaJoernParse(language: String, files: Map[String, String])(body: Cpg => Unit): Option[Unit] =
    joernHome.map { home =>
      withProject(files) { dir =>
        val out = dir.resolve("cpg.bin")
        val cmd = Seq(s"$home/joern-parse", "--language", language, dir.toString, "-o", out.toString)
        ExternalCommand.run(cmd).logIfFailed().verifySuccess()
        Using.resource(CpgBasedTool.loadFromFile(out.toString))(body)
      }
    }
}
