import sbt.*

import java.net.{HttpURLConnection, URI, URL}
import scala.util.Try
import scala.sys.process.stringToProcess

/** Helpers for downloading external artifacts (astgen binaries) at build time. Ported from joernio/joern's
  * `project/DownloadHelper.scala` to sbt 1.x (no cached-task API).
  */
object DownloadHelper {

  def appConfigVersion(resourceDirectory: File, configKey: String): String =
    com.typesafe.config.ConfigFactory
      .parseFile(resourceDirectory / "application.conf")
      .resolve()
      .getString(configKey)

  /** True if `binaryName --version` on the PATH reports at least `requiredVersion`. */
  def hasCompatibleVersionOnPath(binaryName: String, requiredVersion: String): Boolean = {
    Try(s"$binaryName --version".!!).toOption.map(_.trim) match {
      case Some(installed) if installed.nonEmpty => compareVersions(installed, requiredVersion) >= 0
      case _                                     => false
    }
  }

  private def compareVersions(a: String, b: String): Int = {
    val pa = a.split("[.-]").map(s => Try(s.toInt).getOrElse(0))
    val pb = b.split("[.-]").map(s => Try(s.toInt).getOrElse(0))
    pa.zipAll(pb, 0, 0).map { case (x, y) => x.compare(y) }.find(_ != 0).getOrElse(0)
  }

  /** The released binary name(s) for the build platform. Variants a release does not provide stay `None`; the
    * architecture-specific variant falls back to the generic one.
    */
  def platformBinaries(
    windows: Option[String] = None,
    windowsArm: Option[String] = None,
    linux: Option[String] = None,
    linuxArm: Option[String] = None,
    mac: Option[String] = None,
    macArm: Option[String] = None
  ): Seq[String] = {
    import Environment.{ArchitectureType => Arch, OperatingSystemType => OS}
    def pick(primary: Option[String], fallback: Option[String]): Seq[String] = primary.orElse(fallback).toSeq
    (Environment.operatingSystem, Environment.architecture) match {
      case (OS.Windows, Arch.ARMv8) => pick(windowsArm, windows)
      case (OS.Windows, _)          => pick(windows, windowsArm)
      case (OS.Linux, Arch.ARMv8)   => pick(linuxArm, linux)
      case (OS.Linux, _)            => pick(linux, linuxArm)
      case (OS.Mac, Arch.ARMv8)     => pick(macArm, mac)
      case (OS.Mac, _)              => pick(mac, macArm)
      case _                        => Seq(windows, windowsArm, linux, linuxArm, mac, macArm).flatten
    }
  }

  /** Downloads `url` to `localFile` unless it already exists. */
  def ensureIsAvailable(url: String, localFile: File, executable: Boolean = true): File = {
    if (!localFile.exists) {
      IO.createDirectory(localFile.getParentFile)
      println(s"[INFO] downloading $url to $localFile")
      downloadWithRetries(new URI(url).toURL, localFile)
    }
    if (executable) localFile.setExecutable(true, false)
    localFile
  }

  private def downloadWithRetries(url: URL, localFile: File, maxRetries: Int = 5): Unit = {
    var attempt = 1
    var done    = false
    while (!done) {
      try {
        val conn   = url.openConnection().asInstanceOf[HttpURLConnection]
        val status = conn.getResponseCode
        if (status < 200 || status > 299) {
          conn.disconnect()
          throw new RuntimeException(s"HTTP $status for $url")
        }
        try sbt.io.Using.bufferedInputStream(conn.getInputStream)(IO.transfer(_, localFile))
        finally conn.disconnect()
        done = true
      } catch {
        case e: Exception =>
          println(s"[WARN] Attempt $attempt/$maxRetries failed: ${e.getMessage}")
          if (attempt >= maxRetries) throw e
          Thread.sleep(5000L * attempt)
          attempt += 1
      }
    }
  }

  def copyIfChanged(src: File, tgt: File, executable: Boolean): Unit = {
    if (!tgt.isFile || (executable && !tgt.canExecute) || java.nio.file.Files.mismatch(src.toPath, tgt.toPath) != -1L) {
      IO.copyFile(src, tgt)
      if (executable) tgt.setExecutable(true, false)
    }
  }

  def stageArtifacts(artifacts: Seq[File], destinations: Seq[File], executable: Boolean = true): Unit = {
    destinations.foreach(_.mkdirs())
    for { src <- artifacts; dir <- destinations } copyIfChanged(src, dir / src.getName, executable)
  }
}
