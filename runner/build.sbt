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
  "com.github.scopt" %% "scopt"     % Versions.scopt,
  "org.scalatest"    %% "scalatest" % Versions.scalatest % Test
)

Compile / mainClass  := Some("io.nyxfoundation.joernext.runner.Main")
executableScriptName := "joern-ext"

// the bundled semantics files are read from the classpath (semantics/<lang>.semantics)
Compile / unmanagedResourceDirectories += (ThisBuild / baseDirectory).value / "semantics-resources"

Universal / packageName       := "joern-ext"
Universal / topLevelDirectory := None

// Bundle the solidityastgen binaries the frontend staged under frontends/solidity2cpg/bin/astgen, so that the
// distribution works without a network connection: AstGenRunner resolves `<stage>/bin/astgen` relative to the jars.
Universal / mappings ++= {
  val dir = (LocalProject("solidity2cpg") / baseDirectory).value / "bin" / "astgen"
  (dir ** "*").get.filter(_.isFile).map(f => f -> s"bin/astgen/${f.getName}")
}
Universal / stage := ((Universal / stage).dependsOn(LocalProject("solidity2cpg") / Compile / compile)).value

Compile / packageBin / packageOptions += Package.ManifestAttributes("Joern-Version" -> Versions.joern)
