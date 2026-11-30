name := "joern-ext-runner"

enablePlugins(JavaAppPackaging, LauncherJarPlugin)

libraryDependencies ++= Seq(
  "io.joern"         %% "joern-cli"   % Versions.joern,
  // Frontends that run in-process. The test is whether the frontend ships a native AST generator next to its jars:
  // jssrc2cpg (astgen), csharpsrc2cpg (dotnetastgen), gosrc2cpg (goastgen), rust2cpg (rust_ast_gen),
  // swiftsrc2cpg (SwiftAstGen) and php2cpg (a .phar plus a php interpreter) all do, and still need a Joern
  // distribution. These do not, so a Maven dependency is the whole cost of supporting them without one.
  "io.joern"         %% "javasrc2cpg" % Versions.joern,
  "io.joern"         %% "pysrc2cpg"   % Versions.joern,
  "io.joern"         %% "rubysrc2cpg" % Versions.joern,
  "io.joern"         %% "kotlin2cpg"  % Versions.joern,
  "io.joern"         %% "c2cpg"       % Versions.joern,
  "io.joern"         %% "jimple2cpg"  % Versions.joern,
  "io.joern"         %% "gosrc2cpg"     % Versions.joern,
  "io.joern"         %% "jssrc2cpg"     % Versions.joern,
  "io.joern"         %% "csharpsrc2cpg" % Versions.joern,
  "io.joern"         %% "rust2cpg"      % Versions.joern,
  "io.joern"         %% "php2cpg"       % Versions.joern,
  "io.joern"         %% "swiftsrc2cpg"  % Versions.joern,
  "com.github.scopt" %% "scopt"     % Versions.scopt,
  "org.scalatest"    %% "scalatest" % Versions.scalatest % Test
)

Compile / mainClass  := Some("io.nyxfoundation.joernext.runner.Main")
executableScriptName := "joern-ext"

// the bundled semantics files are read from the classpath (semantics/<lang>.semantics)
Compile / unmanagedResourceDirectories += (ThisBuild / baseDirectory).value / "semantics-resources"

Universal / packageName       := "joern-ext"
Universal / topLevelDirectory := None

// Upstream frontends that need a native AST generator. Every one of them resolves it from a `bin/astgen` directory
// beside the jars, and the binary names do not collide, so one shared directory serves all of them -- verified by
// running gosrc2cpg from this layout and watching it report "Using goastgen from <stage>/bin/astgen/goastgen-linux".
//
// Each frontend pins the astgen version it was built against in its own application.conf, so the version is read
// from the jar on the classpath rather than written here: the weekly Joern bump then keeps them in step on its own,
// and a mismatch would make the frontend reject the binary.
//
// swiftsrc2cpg is deliberately absent. Its SwiftAstGen is 183 MB, which is more than this whole distribution, for
// the language least asked for here. Swift still works through a Joern distribution.
lazy val astGenTargets = settingKey[Seq[AstGenTarget]]("the native AST generators to bundle")
astGenTargets := Seq(
  AstGenTarget("gosrc2cpg_3-", "gosrc2cpg.goastgen_version", "go-astgen", "goastgen"),
  AstGenTarget("jssrc2cpg_3-", "jssrc2cpg.astgen_version", "javascript-astgen", "astgen"),
  AstGenTarget("csharpsrc2cpg_3-", "csharpsrc2cpg.dotnetastgen_version", "dotnet-astgen", "dotnetastgen"),
  AstGenTarget("rust2cpg_3-", "rust2cpg.rust_ast_gen_version", "rust-astgen", "rust_ast_gen"),
  // Swift names its releases differently from the rest, hence the explicit suffixes
  AstGenTarget(
    "swiftsrc2cpg_3-",
    "swiftsrc2cpg.astgen_version",
    "swift-astgen",
    "SwiftAstGen",
    windows = "-win.exe",
    mac = "-mac",
    macArm = "-mac"
  )
)

lazy val astGenDownload = taskKey[Seq[File]]("Download the upstream astgen binaries for this platform")
astGenDownload := {
  val cp  = (Compile / dependencyClasspath).value.map(_.data)
  val log = streams.value.log
  astGenTargets.value.flatMap { t =>
    val version = DownloadHelper.versionFromDependencyJar(cp, t.jarPrefix, t.configKey)
    val base    = s"https://github.com/joernio/astgen-monorepo/releases/download/${t.tagPrefix}/v$version/"
    val names = DownloadHelper.platformBinaries(
      windows = Some(s"${t.binary}${t.windows}"),
      linux = Some(s"${t.binary}${t.linux}"),
      linuxArm = Some(s"${t.binary}${t.linuxArm}"),
      mac = Some(s"${t.binary}${t.mac}"),
      macArm = Some(s"${t.binary}${t.macArm}")
    )
    val into = target.value / "astgen" / s"${t.tagPrefix}-$version"
    names.map { name =>
      val file = DownloadHelper.ensureIsAvailableVerified(base, name, into / name)
      log.debug(s"astgen ready: $file")
      file
    }
  }
}

// Bundle the solidityastgen binaries the frontend staged under frontends/solidity2cpg/bin/astgen, plus the upstream
// ones above, so that the distribution works without a network connection: AstGenRunner resolves `<stage>/bin/astgen`
// relative to the jars.
Universal / mappings ++= {
  val dir = (LocalProject("solidity2cpg") / baseDirectory).value / "bin" / "astgen"
  (dir ** "*").get.filter(_.isFile).map(f => f -> s"bin/astgen/${f.getName}")
}
Universal / mappings ++= astGenDownload.value.map(f => f -> s"bin/astgen/${f.getName}")

// The frontends resolve `bin/astgen` relative to where their classes live, which in a test run is this module's
// base directory rather than the staged distribution. Copying them there is what lets the in-process language
// tests run; the directory is generated, and gitignored.
// php2cpg runs PHP-Parser as a .phar through a system `php` interpreter. The phar is a megabyte and can be
// bundled; the interpreter cannot, so PHP is the one in-process language with an external requirement. The
// frontend looks for `bin/php-parser/php-parser.php`, a one-line wrapper that requires the versioned phar.
lazy val phpParserDownload = taskKey[Seq[File]]("Download the pinned PHP-Parser phar and write its wrapper")
phpParserDownload := {
  val version = DownloadHelper.joernBuildVersion(Versions.joern, "phpParser")
  val sums = IO
    .readLines(baseDirectory.value / "php-parser-checksums.txt")
    .map(_.trim)
    .filterNot(l => l.isEmpty || l.startsWith("#"))
    .map(_.split("\\s+").toList)
    .collect { case v :: sum :: Nil => v -> sum }
    .toMap
  val sha = sums.getOrElse(
    version,
    sys.error(
      s"Joern $version pins PHP-Parser $version, which is not listed in runner/php-parser-checksums.txt. " +
        "Verify the phar against the copy in the matching Joern distribution and record its sha256 there."
    )
  )
  val pharName = s"php-parser-$version.phar"
  val into     = target.value / "php-parser" / version
  val phar = DownloadHelper.ensureIsAvailablePinned(
    s"https://github.com/joernio/PHP-Parser/releases/download/v$version/php-parser.phar",
    into / pharName,
    sha
  )
  val wrapper = into / "php-parser.php"
  IO.write(wrapper, s"<?php\nrequire('$pharName');?>")
  Seq(phar, wrapper)
}

Universal / mappings ++= phpParserDownload.value.map(f => f -> s"bin/php-parser/${f.getName}")

lazy val astGenStage = taskKey[Unit]("Copy the astgen binaries to runner/bin/astgen for tests")
astGenStage := {
  DownloadHelper.stageArtifacts(astGenDownload.value, Seq(baseDirectory.value / "bin" / "astgen"))
  DownloadHelper.stageArtifacts(
    phpParserDownload.value,
    Seq(baseDirectory.value / "bin" / "php-parser"),
    executable = false
  )
}
Test / compile := ((Test / compile).dependsOn(astGenStage)).value
Universal / stage := ((Universal / stage).dependsOn(LocalProject("solidity2cpg") / Compile / compile)).value

Compile / packageBin / packageOptions += Package.ManifestAttributes("Joern-Version" -> Versions.joern)
