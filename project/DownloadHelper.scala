import sbt.*

import java.net.{HttpURLConnection, URI, URL}
import scala.util.Try
import scala.sys.process.stringToProcess

/** Helpers for downloading external artifacts (astgen binaries) at build time. Ported from joernio/joern's
  * `project/DownloadHelper.scala` to sbt 1.x (no cached-task API).
  */
/** One upstream frontend's native AST generator.
  *
  * The release naming is not uniform across the astgen-monorepo projects -- Swift publishes `SwiftAstGen-mac` and
  * `SwiftAstGen-win.exe` where the others use `-macos` and `-windows.exe` -- so the per-platform suffixes are data
  * rather than a convention this build can assume.
  */
final case class AstGenTarget(
  jarPrefix: String,
  configKey: String,
  tagPrefix: String,
  binary: String,
  windows: String = "-windows.exe",
  linux: String = "-linux",
  linuxArm: String = "-linux-arm64",
  mac: String = "-macos",
  macArm: String = "-macos-arm64"
)

object DownloadHelper {

  /** The value of a `val name = "..."` in Joern's own `project/Versions.scala`, at the pinned release.
    *
    * php2cpg does not record the PHP-Parser version in a resource the way the astgen frontends do, so the only
    * authoritative place is Joern's build. Reading it keeps the phar in step with `joernVersion` instead of relying
    * on someone remembering.
    */
  def joernBuildVersion(joernVersion: String, name: String): String = {
    val url  = s"https://raw.githubusercontent.com/joernio/joern/v$joernVersion/project/Versions.scala"
    val tmp  = IO.createTemporaryDirectory / "Versions.scala"
    try {
      downloadWithRetries(new URI(url).toURL, tmp)
      val pattern = s"""val\\s+$name\\s*=\\s*"([^"]+)"""".r
      pattern.findFirstMatchIn(IO.read(tmp)).map(_.group(1)).getOrElse(sys.error(s"no `val $name` in $url"))
    } finally IO.delete(tmp.getParentFile)
  }

  /** Downloads `url` to `localFile` and checks it against a checksum recorded by hand. */
  def ensureIsAvailablePinned(url: String, localFile: File, expectedSha256: String): File = {
    if (localFile.exists && sha256Of(localFile) == expectedSha256) return localFile
    IO.delete(localFile)
    ensureIsAvailable(url, localFile, executable = false)
    val actual = sha256Of(localFile)
    if (actual != expectedSha256) {
      IO.delete(localFile)
      sys.error(s"checksum mismatch for $url: expected $expectedSha256, got $actual")
    }
    localFile
  }

  /** Reads a config key out of the `application.conf` inside a dependency jar.
    *
    * Each upstream frontend pins the astgen version it was built against (`jssrc2cpg.astgen_version`, ...), so
    * reading it from the jar that is actually on the classpath keeps the binary we download in step with whatever
    * `joernVersion` says. Hardcoding it here would let the weekly Joern bump drift silently, and the frontend
    * rejects a binary whose `--version` does not match.
    */
  def versionFromDependencyJar(classpath: Seq[File], jarNamePrefix: String, configKey: String): String = {
    val jar = classpath
      .find(f => f.getName.startsWith(jarNamePrefix) && f.getName.endsWith(".jar"))
      .getOrElse(sys.error(s"no jar starting with '$jarNamePrefix' on the classpath"))
    val loader = new java.net.URLClassLoader(Array(jar.toURI.toURL), null)
    try {
      val stream = Option(loader.getResourceAsStream("application.conf"))
        .getOrElse(sys.error(s"${jar.getName} has no application.conf"))
      val text = try scala.io.Source.fromInputStream(stream, "UTF-8").mkString
      finally stream.close()
      com.typesafe.config.ConfigFactory.parseString(text).resolve().getString(configKey)
    } finally loader.close()
  }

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

  /** Downloads `url` to `localFile` and checks it against the `SHA256SUMS` published beside it.
    *
    * These binaries are fetched over the network at build time and then executed by the frontend, so an unverified
    * download would be the weakest link in the whole build. The sums file is fetched fresh each time rather than
    * cached, so a tampered local copy cannot vouch for itself.
    */
  def ensureIsAvailableVerified(baseUrl: String, name: String, localFile: File): File = {
    val expected = sha256From(s"${baseUrl}SHA256SUMS", name)
    if (localFile.exists && sha256Of(localFile) == expected) {
      localFile.setExecutable(true, false)
      return localFile
    }
    IO.delete(localFile)
    ensureIsAvailable(s"$baseUrl$name", localFile)
    val actual = sha256Of(localFile)
    if (actual != expected) {
      IO.delete(localFile)
      sys.error(s"checksum mismatch for $name: expected $expected, got $actual")
    }
    localFile
  }

  private def sha256From(sumsUrl: String, name: String): String = {
    val tmp = IO.createTemporaryDirectory / "SHA256SUMS"
    try {
      downloadWithRetries(new URI(sumsUrl).toURL, tmp)
      IO.read(tmp)
        .linesIterator
        .map(_.trim.split("\\s+").toList)
        .collectFirst { case sum :: file :: Nil if file.stripPrefix("*") == name => sum.toLowerCase }
        .getOrElse(sys.error(s"$name is not listed in $sumsUrl"))
    } finally IO.delete(tmp.getParentFile)
  }

  private def sha256Of(file: File): String = {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val buffer = new Array[Byte](65536)
    sbt.io.Using.fileInputStream(file) { in =>
      var read = in.read(buffer)
      while (read > 0) { digest.update(buffer, 0, read); read = in.read(buffer) }
    }
    digest.digest().map(b => f"$b%02x").mkString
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
