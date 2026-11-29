/* reads version declarations from /build.sbt so that we can declare them in one place */
object Versions {
  val joern = parseVersion("joernVersion")
  val cpg   = parseVersion("cpgVersion")

  val log4j     = "2.20.0"
  val scalatest = "3.2.18"
  val scopt     = "4.1.0"
  val slf4j     = "2.0.7"

  private def parseVersion(key: String): String = {
    val versionRegexp = s""".*val $key[ ]+=[ ]?"(.*?)"""".r
    val versions: List[String] = scala.io.Source
      .fromFile("build.sbt")
      .getLines()
      .filter(_.contains(s"val $key"))
      .collect { case versionRegexp(version) => version }
      .toList
    assert(
      versions.size == 1,
      s"""unable to extract $key from build.sbt, expected exactly one line like `val $key= "0.0.0"`."""
    )
    versions.head
  }
}
