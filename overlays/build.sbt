name := "joern-ext-overlays"

enablePlugins(JavaAppPackaging)

libraryDependencies ++= Seq(
  "io.joern"      %% "x2cpg"             % Versions.joern,
  "io.joern"      %% "dataflowengineoss" % Versions.joern,
  "io.joern"      %% "x2cpg"             % Versions.joern     % Test classifier "tests",
  "io.joern"      %% "javasrc2cpg"       % Versions.joern     % Test,
  "io.joern"      %% "pysrc2cpg"         % Versions.joern     % Test,
  "io.joern"      %% "rubysrc2cpg"       % Versions.joern     % Test,
  "io.joern"      %% "joern-cli"         % Versions.joern     % Test,
  "io.joern"      %% "semanticcpg"       % Versions.joern     % Test classifier "tests",
  "io.joern"      %% "dataflowengineoss" % Versions.joern     % Test classifier "tests",
  "org.scalatest" %% "scalatest"         % Versions.scalatest % Test
)

/** Package this module as a Joern plugin: a zip of jars that `joern --add-plugin` installs into a stock Joern
  * distribution. Everything Joern already ships is left out.
  */
lazy val pluginZip = taskKey[File]("Create the Joern plugin zip (joernext-frameworkmodels-<version>.zip)")
pluginZip := {
  val jar     = (Compile / packageBin).value
  // PluginManager derives the plugin name from `joernext-<name>-...`, so the name must not contain a hyphen
  val outFile = target.value / s"joernext-frameworkmodels-${version.value}.zip"
  IO.zip(Seq(jar -> s"lib/${jar.getName}"), outFile, None)
  streams.value.log.info(s"created plugin: $outFile")
  outFile
}
