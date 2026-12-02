name := "joern-ext-overlays"

enablePlugins(JavaAppPackaging)

// the generated type stubs are read from the classpath (types/<lang>.types), see types/README.md
Compile / unmanagedResourceDirectories += (ThisBuild / baseDirectory).value / "types-resources"

libraryDependencies ++= Seq(
  "io.joern"      %% "x2cpg"             % Versions.joern,
  "io.joern"      %% "dataflowengineoss" % Versions.joern,
  "io.joern"      %% "x2cpg"             % Versions.joern     % Test classifier "tests",
  "io.joern"      %% "javasrc2cpg"       % Versions.joern     % Test,
  "io.joern"      %% "pysrc2cpg"         % Versions.joern     % Test,
  "io.joern"      %% "rubysrc2cpg"       % Versions.joern     % Test,
  // c2cpg is pure JVM (Eclipse CDT), so a C fixture needs no native astgen
  "io.joern"      %% "c2cpg"             % Versions.joern     % Test,
  "io.joern"      %% "joern-cli"         % Versions.joern     % Test,
  "io.joern"      %% "semanticcpg"       % Versions.joern     % Test classifier "tests",
  "io.joern"      %% "dataflowengineoss" % Versions.joern     % Test classifier "tests",
  "org.scalatest" %% "scalatest"         % Versions.scalatest % Test
)

/** Package this module as a Joern plugin: a zip of jars that `joern --add-plugin` installs into a stock Joern
  * distribution. Everything Joern already ships is left out.
  */
lazy val pluginZip = taskKey[File]("Create the Joern plugin zip (frameworkmodels-<version>.zip)")
pluginZip := {
  val jar     = (Compile / packageBin).value
  // Joern's PluginManager installs the jars as `joernext-<zip name>-<jar>` and derives the plugin name from the
  // first hyphen-delimited segment after `joernext-`. Naming the zip `frameworkmodels-<version>` therefore
  // registers the plugin as `frameworkmodels`, not `joernext`.
  val outFile = target.value / s"frameworkmodels-${version.value}.zip"
  IO.zip(Seq(jar -> s"lib/${jar.getName}"), outFile, None)
  streams.value.log.info(s"created plugin: $outFile")
  outFile
}
