package io.nyxfoundation.joernext.runner

import scopt.OParser

import java.nio.file.Paths

/** Command line of the joern-ext runner.
  *
  * {{{
  *   joern-ext run    --in <src> --out <dir> [--language SOLIDITY|auto] [--semantics <file>]... [--export pdg]...
  *   joern-ext enrich --cpg <cpg.bin> [--semantics <file>]... [--export pdg]... --out <dir>
  *   joern-ext export --cpg <cpg.bin> --out <dir> --export pdg --format dot
  *   joern-ext flows  --cpg <cpg.bin> [--out <dir>] [--max-flows <n>]
  *   joern-ext stats  --cpg <cpg.bin> [--out <dir>]
  * }}}
  */
object Main {

  final case class Config(
    command: String = "",
    input: String = "",
    cpgPath: String = "",
    out: String = "out",
    language: String = "auto",
    semanticsFiles: Seq[String] = Nil,
    exports: Seq[String] = Nil,
    format: String = "dot",
    dataflow: Boolean = true,
    maxNumberOfDefinitions: Int = 4000,
    joernHome: Option[String] = sys.env.get("JOERN_HOME"),
    excludeRegex: Option[String] = None,
    frontendArgs: Seq[String] = Nil,
    nameLinking: Option[Boolean] = None,
    typeRecovery: Option[Boolean] = None,
    typeStubs: Boolean = true,
    typeStubFiles: Seq[String] = Nil,
    classpath: Seq[String] = Nil,
    tagName: Option[String] = None,
    samples: Int = 3,
    withDependencies: Boolean = false,
    dependenciesPath: Option[String] = None,
    maxFlows: Int = 500,
    maxSteps: Int = 40
  )

  private val parser: OParser[Unit, Config] = {
    val builder = OParser.builder[Config]
    import builder.*
    val common = Seq(
      opt[String]('o', "out").action((x, c) => c.copy(out = x)).text("output directory (default: out)"),
      opt[String]("semantics")
        .unbounded()
        .action((x, c) => c.copy(semanticsFiles = c.semanticsFiles :+ x))
        .text("extra data-flow semantics file (Joern semantics DSL); may be given several times"),
      opt[String]("export")
        .unbounded()
        .action((x, c) => c.copy(exports = c.exports :+ x))
        .text("graph to export: ast|cfg|ddg|cdg|pdg|cpg14|cpg|all; may be given several times"),
      opt[String]("format").action((x, c) => c.copy(format = x)).text("export format: dot|graphml|graphson|neo4jcsv"),
      opt[Unit]("no-dataflow").action((_, c) => c.copy(dataflow = false)).text("skip the data-flow overlay"),
      opt[Unit]("no-name-linking")
        .action((_, c) => c.copy(nameLinking = Some(false)))
        .text("do not link unresolved calls to the unique project method of the same name (tag CALL_LINKED_BY_NAME)"),
      opt[Unit]("name-linking")
        .action((_, c) => c.copy(nameLinking = Some(true)))
        .text("link unresolved calls by name even for a statically typed language, where it is off by default"),
      opt[Unit]("no-type-recovery")
        .action((_, c) => c.copy(typeRecovery = Some(false)))
        .text("skip the frontend's type-recovery post-processing"),
      opt[Unit]("no-type-stubs")
        .action((_, c) => c.copy(typeStubs = false))
        .text("do not resolve calls through the bundled standard-library declarations (see types/README.md)"),
      opt[Unit]("type-recovery")
        .action((_, c) => c.copy(typeRecovery = Some(true)))
        .text("run the frontend's type-recovery post-processing even where it is off by default"),
      opt[Int]("max-defs")
        .action((x, c) => c.copy(maxNumberOfDefinitions = x))
        .text("max number of definitions per method for the data-flow overlay (default: 4000)")
    )
    OParser.sequence(
      programName("joern-ext"),
      head("joern-ext", Versions.joernExt, s"(Joern ${Versions.joern})"),
      cmd("run")
        .action((_, c) => c.copy(command = "run"))
        .text("parse source code, apply the overlays, export graphs and write stats")
        .children(
          (Seq(
            opt[String]('i', "in").required().action((x, c) => c.copy(input = x)).text("source directory"),
            opt[String]("language")
              .action((x, c) => c.copy(language = x.toUpperCase))
              .text(
                "SOLIDITY (in-process) or any joern-parse language (needs --joern-home / $JOERN_HOME); default auto"
              ),
            opt[String]("types")
              .unbounded()
              .valueName("<file>")
              .action((x, c) => c.copy(typeStubFiles = c.typeStubFiles :+ x))
              .text(
                "extra type stubs, for libraries the frontend cannot see. Generate them with " +
                  "types/gen (see types/README.md); the bundled standard-library stubs are used either way. " +
                  "May be given several times"
              ),
            opt[String]("classpath")
              .unbounded()
              .valueName("<jar|dir>")
              .action((x, c) => c.copy(classpath = c.classpath :+ x))
              .text(
                "jars to resolve library types against, for JVM languages: a jar, a directory searched for jars, " +
                  "or a classpath string. Unlike --with-dependencies this only reads jars that already exist; " +
                  "it never runs the project's build tool. May be given several times"
              ),
            opt[String]("joern-home")
              .action((x, c) => c.copy(joernHome = Some(x)))
              .text("Joern distribution used for languages other than Solidity"),
            opt[String]("exclude-regex")
              .action((x, c) => c.copy(excludeRegex = Some(x)))
              .text("exclude files whose path relative to --in matches this regex"),
            opt[String]("frontend-arg")
              .unbounded()
              .action((x, c) => c.copy(frontendArgs = c.frontendArgs :+ x))
              .text("extra argument passed to the language frontend (in-process frontends then run from --joern-home)"),
            opt[Unit]("with-dependencies")
              .action((_, c) => c.copy(withDependencies = true))
              .text(
                "let the frontend see the project's dependencies: PHP downloads composer packages, Java fetches " +
                  "Maven/Gradle artifacts, Rust expands proc-macros (needs cargo), Python parses the virtualenv " +
                  "(see --dependencies-path), Solidity just needs lib/ and node_modules/ not excluded"
              ),
            opt[String]("dependencies-path")
              .valueName("<path>")
              .action((x, c) => c.copy(dependenciesPath = Some(x)))
              .text("where the dependencies are, relative to --in (Python: the virtualenv, default .venv)")
          ) ++ common)*
        ),
      cmd("enrich")
        .action((_, c) => c.copy(command = "enrich"))
        .text("apply the overlays to an existing cpg.bin (in place), then export and write stats")
        .children((Seq(opt[String]("cpg").required().action((x, c) => c.copy(cpgPath = x))) ++ common)*),
      cmd("export")
        .action((_, c) => c.copy(command = "export"))
        .text("export graphs of an enriched cpg.bin")
        .children((Seq(opt[String]("cpg").required().action((x, c) => c.copy(cpgPath = x))) ++ common)*),
      cmd("tags")
        .action((_, c) => c.copy(command = "tags"))
        .text("list what the overlays tagged, with sample call sites, to review the rules against real code")
        .children(
          opt[String]("cpg").required().action((x, c) => c.copy(cpgPath = x)),
          opt[String]("tag")
            .action((x, c) => c.copy(tagName = Some(x)))
            .text("only this tag: ENTRY_POINT, SOURCE, SINK, CALL_LINKED_BY_NAME, ..."),
          opt[Int]("samples").action((x, c) => c.copy(samples = x)).text("sample sites per tag value (default 3)")
        ),
      cmd("flows")
        .action((_, c) => c.copy(command = "flows"))
        .text("find the flows from SOURCE and ENTRY_POINT to SINK in an enriched cpg.bin, as JSON")
        .children(
          (Seq(
            opt[String]("cpg").required().action((x, c) => c.copy(cpgPath = x)),
            opt[Int]("max-flows")
              .action((x, c) => c.copy(maxFlows = x))
              .text("stop after this many flows and report truncated (default 500)"),
            opt[Int]("max-steps")
              .action((x, c) => c.copy(maxSteps = x))
              .text("max path steps kept per finding (default 40)")
          ) ++ common)*
        ),
      cmd("stats")
        .action((_, c) => c.copy(command = "stats"))
        .text("print the stats of a cpg.bin as JSON")
        .children((Seq(opt[String]("cpg").required().action((x, c) => c.copy(cpgPath = x))) ++ common)*),
      help("help"),
      checkConfig(c =>
        if (c.command.isEmpty) failure("a command is required: run | enrich | export | flows | tags | stats")
        else success
      )
    )
  }

  def main(args: Array[String]): Unit = {
    OParser.parse(parser, args, Config()) match {
      case Some(config) =>
        val exitCode =
          try Pipeline.execute(config)
          catch {
            case e: Throwable =>
              System.err.println(s"[ERROR] ${e.getMessage}")
              e.printStackTrace()
              1
          }
        System.exit(exitCode)
      case None => System.exit(2)
    }
  }
}

object Versions {
  val joern: String =
    Option(classOf[io.joern.x2cpg.X2CpgFrontend].getPackage.getImplementationVersion).getOrElse("local")
  val joernExt: String = Option(Main.getClass.getPackage.getImplementationVersion).getOrElse("dev")
}
