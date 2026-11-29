import com.typesafe.sbt.packager.Keys.stagingDirectory

lazy val astGenVersion     = settingKey[String]("solidityastgen version")
lazy val astGenDlUrl       = settingKey[String]("solidityastgen download url")
lazy val astGenBinaryNames = settingKey[Seq[String]]("solidityastgen binary names for this platform")
lazy val astGenDownloadTask = taskKey[Seq[File]]("Download the solidityastgen binaries")
lazy val astGenStageTask =
  taskKey[Unit]("Stage the solidityastgen binaries into bin/astgen and the Universal staging directory")

lazy val AstgenWin      = "solidityastgen-win.exe"
lazy val AstgenLinux    = "solidityastgen-linux"
lazy val AstgenLinuxArm = "solidityastgen-linux-arm"
lazy val AstgenMac      = "solidityastgen-macos"
lazy val AstgenMacArm   = "solidityastgen-macos-arm"

name := "solidity2cpg"

enablePlugins(JavaAppPackaging, LauncherJarPlugin)

libraryDependencies ++= Seq(
  "io.joern"      %% "x2cpg"             % Versions.joern,
  "io.joern"      %% "x2cpg"             % Versions.joern     % Test classifier "tests",
  "io.joern"      %% "semanticcpg"       % Versions.joern     % Test classifier "tests",
  "io.joern"      %% "dataflowengineoss" % Versions.joern     % Test,
  "io.joern"      %% "dataflowengineoss" % Versions.joern     % Test classifier "tests",
  "org.scalatest" %% "scalatest"         % Versions.scalatest % Test
)

astGenVersion := DownloadHelper.appConfigVersion(
  (Compile / resourceDirectory).value,
  "solidity2cpg.solidityastgen_version"
)
astGenDlUrl :=
  s"https://github.com/NyxFoundation/joern-astgen/releases/download/solidity-astgen/v${astGenVersion.value}/"

astGenBinaryNames := {
  val userProvided = sys.env.contains("SOLIDITY_ASTGEN_BIN") ||
    DownloadHelper.hasCompatibleVersionOnPath("solidityastgen", astGenVersion.value)
  if (userProvided) Seq.empty
  else
    DownloadHelper.platformBinaries(
      windows = Some(AstgenWin),
      linux = Some(AstgenLinux),
      linuxArm = Some(AstgenLinuxArm),
      mac = Some(AstgenMac),
      macArm = Some(AstgenMacArm)
    )
}

astGenDownloadTask := {
  val dir = target.value / "astgen-download"
  astGenBinaryNames.value.map(name => DownloadHelper.ensureIsAvailable(astGenDlUrl.value + name, dir / name))
}

astGenStageTask := {
  DownloadHelper.stageArtifacts(
    astGenDownloadTask.value,
    Seq(baseDirectory.value / "bin" / "astgen", (Universal / stagingDirectory).value / "bin" / "astgen")
  )
}

Compile / compile := ((Compile / compile).dependsOn(astGenStageTask)).value

Compile / doc / scalacOptions ++= Seq("-doc-title", "solidity2cpg apidocs", "-doc-version", version.value)

Universal / packageName       := name.value
Universal / topLevelDirectory := None

Compile / packageBin / packageOptions +=
  Package.ManifestAttributes("Solidity-AstGen-Version" -> astGenVersion.value)
