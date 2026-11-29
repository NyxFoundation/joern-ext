// The Joern release this build is pinned to. Bump both together with `./updateDependencies.sh`.
val joernVersion = "4.0.695"
val cpgVersion   = "1.7.79"

ThisBuild / organization := "io.nyxfoundation"
ThisBuild / scalaVersion := "3.9.0"
ThisBuild / licenses     := List("Apache-2.0" -> url("https://www.apache.org/licenses/LICENSE-2.0"))
ThisBuild / homepage     := Some(url("https://github.com/NyxFoundation/joern-ext"))
ThisBuild / dynverSeparator := "-"

ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "--release", "17", "-no-indent", "-old-syntax")
ThisBuild / javacOptions ++= Seq("--release", "17")

ThisBuild / Test / fork := true

ThisBuild / libraryDependencies ++= Seq(
  "org.slf4j"                % "slf4j-api"         % Versions.slf4j,
  "org.apache.logging.log4j" % "log4j-slf4j2-impl" % Versions.log4j % Optional,
  "org.apache.logging.log4j" % "log4j-core"        % Versions.log4j % Optional
)
ThisBuild / dependencyOverrides ++= Seq("com.google.guava" % "guava" % "33.5.0-jre")

ThisBuild / resolvers ++= Seq(
  Resolver.mavenLocal,
  "Sonatype OSS" at "https://oss.sonatype.org/content/repositories/public",
  // the javasrc2cpg dependency chain needs these, same as upstream joern/build.sbt
  "Atlassian" at "https://packages.atlassian.com/mvn/maven-atlassian-external",
  "Gradle Releases" at "https://repo.gradle.org/gradle/libs-releases/",
  "Google Maven" at "https://maven.google.com/"
)

lazy val solidity2cpg = project.in(file("frontends/solidity2cpg"))
lazy val overlays     = project.in(file("overlays"))
lazy val runner       = project.in(file("runner")).dependsOn(solidity2cpg, overlays)

lazy val root = project
  .in(file("."))
  .aggregate(solidity2cpg, overlays, runner)
  .settings(name := "joern-ext", publish / skip := true)

Global / onChangedBuildSource := ReloadOnSourceChanges
