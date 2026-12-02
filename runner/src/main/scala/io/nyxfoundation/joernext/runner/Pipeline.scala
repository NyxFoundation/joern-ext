package io.nyxfoundation.joernext.runner

import io.joern.dataflowengineoss.DefaultSemantics
import io.joern.dataflowengineoss.layers.dataflows.*
import io.joern.dataflowengineoss.queryengine.EngineContext
import io.joern.dataflowengineoss.semanticsloader.{FlowSemantic, FullNameSemantics, FullNameSemanticsParser, Semantics}
import io.joern.joerncli.{CpgBasedTool, JoernExport}
import io.joern.joerncli.JoernExport.{Format, Representation}
import io.joern.c2cpg.C2Cpg
import io.joern.gosrc2cpg.GoSrc2Cpg
import io.joern.jssrc2cpg.JsSrc2Cpg
import io.joern.csharpsrc2cpg.CSharpSrc2Cpg
import io.joern.rust2cpg.Rust2Cpg
import io.joern.php2cpg.Php2Cpg
import io.joern.swiftsrc2cpg.SwiftSrc2Cpg
import io.joern.javasrc2cpg.{Config as JavaConfig, JavaSrc2Cpg}
import io.joern.jimple2cpg.Jimple2Cpg
import io.joern.kotlin2cpg.Kotlin2Cpg
import io.joern.pysrc2cpg.{Py2CpgOnFileSystem, Py2CpgOnFileSystemConfig}
import io.joern.rubysrc2cpg.{Config as RubyConfig, RubySrc2Cpg}
import io.joern.solidity2cpg.{Config as SolidityConfig, Solidity2Cpg}
import io.joern.x2cpg.frontendspecific.{javasrc2cpg, jssrc2cpg, php2cpg, pysrc2cpg, rubysrc2cpg, swiftsrc2cpg}
import io.joern.x2cpg.passes.frontend.XTypeRecoveryConfig
import io.joern.x2cpg.{X2Cpg, X2CpgConfig, X2CpgFrontend}
import scala.jdk.CollectionConverters.*
import io.shiftleft.semanticcpg.Overlays
import io.shiftleft.semanticcpg.layers.LayerCreator
import io.joern.x2cpg.layers.*
import io.joern.x2cpg.report.{ReportMode, RunStatus, ScanReport}
import io.joern.joernext.{CallLinking, FrameworkModels}
import io.nyxfoundation.joernext.overlays.{
  ImportScopeResolutionPass,
  MethodSetResolutionPass,
  TypeStubResolutionPass,
  TypeStubs
}
import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import io.shiftleft.semanticcpg.utils.ExternalCommand

import java.nio.file.{Files, Path, Paths}
import scala.io.Source
import scala.util.{Failure, Success, Try, Using}

object Pipeline {

  private val SolidityLanguage = "SOLIDITY"

  def execute(config: Main.Config): Int = {
    val outDir = Paths.get(config.out).toAbsolutePath
    Files.createDirectories(outDir)
    config.command match {
      case "run" =>
        val language = resolveLanguage(config)
        val cpgPath  = outDir.resolve("cpg.bin")
        log(s"language: $language")
        Using.resource(parse(config, language, cpgPath, outDir)) { cpg =>
          val semantics = enrich(cpg, config, language)
          exportAll(cpg, config, outDir)(using semantics)
          writeStats(cpg, outDir, language)
        }
        log(s"done: $cpgPath")
        0
      case "enrich" =>
        Using.resource(CpgBasedTool.loadFromFile(config.cpgPath)) { cpg =>
          val language  = languageOf(cpg)
          val semantics = enrich(cpg, config, language)
          exportAll(cpg, config, outDir)(using semantics)
          writeStats(cpg, outDir, language)
        }
        0
      case "export" =>
        Using.resource(CpgBasedTool.loadFromFile(config.cpgPath)) { cpg =>
          val language = languageOf(cpg)
          exportAll(cpg, config, outDir)(using semanticsFor(config, language))
        }
        0
      case "stats" =>
        Using.resource(CpgBasedTool.loadFromFile(config.cpgPath)) { cpg =>
          val stats = Stats.compute(cpg, languageOf(cpg))
          println(ujson.write(stats, indent = 2))
          Files.writeString(outDir.resolve("stats.json"), ujson.write(stats, indent = 2))
        }
        0
      case "flows" =>
        Using.resource(CpgBasedTool.loadFromFile(config.cpgPath)) { cpg =>
          val language        = languageOf(cpg)
          given EngineContext = EngineContext(semanticsFor(config, language))
          val options         = Flows.Options(maxFlows = config.maxFlows, maxSteps = config.maxSteps)
          val flows           = Flows.compute(cpg, language, options)
          val json            = ujson.write(flows, indent = 2)
          println(json)
          Files.writeString(outDir.resolve("flows.json"), json)
          log(
            s"flows: ${flows("findings").num.toInt} findings from ${flows("sources").num.toInt} sources " +
              s"and ${flows("entryPointParameters").num.toInt} entry-point parameters into ${flows("sinks").num.toInt} sinks"
          )
        }
        0
      case "tags" =>
        Using.resource(CpgBasedTool.loadFromFile(config.cpgPath))(Tags.print(_, config.tagName, config.samples))
        0
      case other =>
        System.err.println(s"unknown command: $other")
        2
    }
  }

  private def log(message: String): Unit = System.err.println(s"[joern-ext] $message")

  private def languageOf(cpg: Cpg): String = {
    import io.shiftleft.semanticcpg.language.*
    cpg.metaData.language.headOption.getOrElse("UNKNOWN")
  }

  /** Picks the frontend from the file extensions when `--language auto`. */
  private def resolveLanguage(config: Main.Config): String = {
    if (!config.language.equalsIgnoreCase("auto")) config.language
    else {
      val input       = Paths.get(config.input)
      val byExtension = Map(
        "sol"   -> SolidityLanguage,
        "java"  -> "JAVASRC",
        "js"    -> "JSSRC",
        "ts"    -> "JSSRC",
        "py"    -> "PYTHONSRC",
        "go"    -> "GOLANG",
        "rb"    -> "RUBYSRC",
        "cs"    -> "CSHARPSRC",
        "php"   -> "PHP",
        "kt"    -> "KOTLIN",
        "c"     -> "NEWC",
        "cc"    -> "NEWC",
        "cpp"   -> "NEWC",
        "h"     -> "NEWC",
        "rs"    -> "RUST",
        "swift" -> "SWIFTSRC"
      )
      val counts = Using.resource(Files.walk(input)) { stream =>
        stream
          .filter(Files.isRegularFile(_))
          .map[String](p => p.getFileName.toString.split('.').lastOption.getOrElse(""))
          .toArray
          .map(_.toString)
          .flatMap(byExtension.get)
          .groupBy(identity)
          .view
          .mapValues(_.length)
          .toMap
      }
      counts.maxByOption(_._2).map(_._1).getOrElse {
        throw new IllegalArgumentException(s"no supported source files found below $input; use --language")
      }
    }
  }

  /** Frontends that run inside this JVM, needing no Joern distribution at all.
    *
    * The dividing line is whether a frontend ships a native AST generator next to its jars. `jssrc2cpg` (astgen),
    * `csharpsrc2cpg` (dotnetastgen), `gosrc2cpg` (goastgen), `rust2cpg` (rust_ast_gen), `swiftsrc2cpg` (SwiftAstGen)
    * and `php2cpg` (a .phar plus a `php` interpreter) all do, and go through the distribution's launcher. The rest are
    * pure JVM, so a Maven dependency is the whole cost of supporting them here.
    */
  private val inProcessFrontends: Map[String, () => X2CpgFrontend] = Map(
    SolidityLanguage -> (() => new Solidity2Cpg()),
    "JAVASRC"        -> (() => new JavaSrc2Cpg()),
    "PYTHONSRC"      -> (() => new Py2CpgOnFileSystem()),
    "RUBYSRC"        -> (() => new RubySrc2Cpg()),
    "KOTLIN"         -> (() => new Kotlin2Cpg()),
    "NEWC"           -> (() => new C2Cpg()),
    "C"              -> (() => new C2Cpg()),
    "JAVA"           -> (() => new Jimple2Cpg()),
    "GOLANG"         -> (() => new GoSrc2Cpg()),
    "JSSRC"          -> (() => new JsSrc2Cpg()),
    "CSHARPSRC"      -> (() => new CSharpSrc2Cpg()),
    "RUST"           -> (() => new Rust2Cpg()),
    "PHP"            -> (() => new Php2Cpg()),
    "SWIFTSRC"       -> (() => new SwiftSrc2Cpg())
  )

  /** Languages whose frontend resolves calls from declarations rather than by inferring them from use.
    *
    * The distinction matters because the two passes that guess at unresolved calls -- the frontend's type recovery and
    * this project's name-based linker -- were designed for languages where most calls are unresolvable in principle. On
    * a language with a symbol solver, an unresolved call usually means the library is missing from the classpath, and
    * guessing produces a confident wrong answer where there was an honest unknown. `bench/callgraph` measures this: on
    * the OWASP Benchmark neither pass produced a single exactly-correct edge, while between them they misresolved 2571
    * calls. The fix for those calls is `--classpath`, not inference.
    *
    * Only the JVM languages are listed, because those are the ones the benchmark covers. The others keep the old
    * default until there is a deterministic graph to check them against.
    */
  private val ResolvedByDeclaration: Set[String] = Set("JAVASRC", "JAVA", "KOTLIN")

  /** The frontend-specific post-processing (type recovery, import resolution, ...) that `joern-parse` applies. */
  private def postProcessingLayer(language: String): Option[LayerCreator] = language match {
    case "JAVASRC"   => Some(new javasrc2cpg.JavaPostProcessing(XTypeRecoveryConfig()))
    case "PYTHONSRC" => Some(new pysrc2cpg.PythonPostProcessing(XTypeRecoveryConfig()))
    case "RUBYSRC"   => Some(new rubysrc2cpg.RubyPostProcessing())
    case "JSSRC"     => Some(new jssrc2cpg.JavaScriptPostProcessing(XTypeRecoveryConfig()))
    case "PHP"       => Some(new php2cpg.PhpPostProcessing())
    case "SWIFTSRC"  => Some(new swiftsrc2cpg.SwiftPostProcessing(XTypeRecoveryConfig()))
    case _           => None
  }

  /** Launchers of the frontends in a Joern distribution. They are invoked directly instead of through `joern-parse`,
    * because joern-parse hands `--frontend-args` to its post-processing step too, which rejects options such as
    * `--exclude-regex` for some languages (PHP). The post-processing layers are applied by this runner instead.
    */
  private val frontendLaunchers: Map[String, String] = Map(
    "JAVASRC"   -> "javasrc2cpg",
    "PYTHONSRC" -> "pysrc2cpg",
    "RUBYSRC"   -> "rubysrc2cpg",
    "JSSRC"     -> "jssrc2cpg.sh",
    "PHP"       -> "php2cpg",
    "GOLANG"    -> "gosrc2cpg",
    "CSHARPSRC" -> "csharpsrc2cpg",
    "RUST"      -> "rust2cpg",
    "SWIFTSRC"  -> "swiftsrc2cpg.sh",
    "KOTLIN"    -> "kotlin2cpg",
    "NEWC"      -> "c2cpg.sh",
    "C"         -> "c2cpg.sh",
    "JAVA"      -> "jimple2cpg",
    "GHIDRA"    -> "ghidra2cpg",
    "ABAP"      -> "abap2cpg"
  )

  /** The frontend options behind `--with-dependencies` for each language; `None` when the frontend has no such mode. */
  private def dependencyArgs(language: String, path: Option[String]): Seq[String] = language match {
    case "PHP"       => Seq("--download-dependencies")
    case "JAVASRC"   => Seq("--fetch-dependencies")
    case "RUST"      => Seq("--expand-proc-macros")
    case "PYTHONSRC" => Seq("--venvDir", path.filter(_.nonEmpty).getOrElse(".venv"), "--ignoreVenvDir", "false")
    // Solidity dependencies are plain sources (Foundry `lib/`, Hardhat `node_modules/`): nothing to pass, just do
    // not exclude them (the bench harness excludes them by default)
    case SolidityLanguage                 => Nil
    case "CSHARPSRC"                      => Seq("--download-dependencies")
    case "GOLANG"                         => Seq("--fetch-dependencies")
    case "KOTLIN"                         => Seq("--download-dependencies")
    case "SWIFTSRC" | "JSSRC" | "RUBYSRC" => Nil
    case _                                => Nil
  }

  private def parse(config: Main.Config, language: String, cpgPath: Path, outDir: Path): Cpg = {
    Files.deleteIfExists(cpgPath)
    val depArgs = if (config.withDependencies) dependencyArgs(language, config.dependenciesPath) else Nil
    if (config.withDependencies && depArgs.isEmpty && language != SolidityLanguage) {
      log(s"--with-dependencies has no effect for $language (the frontend has no dependency mode)")
    }
    val effective = config.copy(frontendArgs = depArgs ++ config.frontendArgs)
    // PHP is the one in-process frontend with a requirement this distribution cannot carry: php2cpg runs its
    // bundled .phar through a system `php`. Say that plainly rather than letting the frontend report that it
    // "could not be executed".
    if (language == "PHP" && ExternalCommand.run(Seq("php", "--version"), Some(Paths.get("."))).exitCode != 0) {
      throw new IllegalStateException(
        "PHP needs a `php` interpreter on PATH (7.1 or later): php2cpg runs PHP-Parser through it. " +
          "The Docker image already has one; otherwise install php-cli."
      )
    }
    inProcessFrontends.get(language) match {
      case Some(newFrontend) if effective.frontendArgs.isEmpty =>
        parseInProcess(effective, language, newFrontend(), cpgPath, outDir)
      case Some(_) if effective.joernHome.isDefined =>
        log(s"frontend arguments given: running the $language frontend of the Joern distribution instead of in-process")
        parseWithJoernParse(effective, language, cpgPath)
      case Some(_) =>
        throw new IllegalArgumentException(
          s"frontend arguments for $language need a Joern distribution (--joern-home or JOERN_HOME); the in-process frontend takes none"
        )
      case None => parseWithJoernParse(effective, language, cpgPath)
    }
  }

  /** Every jar named by `--classpath`, whether given as a jar, a directory to search, or a classpath string. */
  private def classpathJars(entries: Seq[String]): Set[String] = {
    def jarsUnder(dir: Path): Seq[Path] = {
      val stream = Files.walk(dir)
      try stream.iterator().asScala.filter(p => Files.isRegularFile(p) && p.toString.endsWith(".jar")).toList
      finally stream.close()
    }
    entries
      .flatMap(_.split(java.io.File.pathSeparatorChar).toSeq)
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(Paths.get(_))
      .flatMap {
        case dir if Files.isDirectory(dir) => jarsUnder(dir)
        case jar                           => Seq(jar)
      }
      .map(_.toAbsolutePath.toString)
      .toSet
  }

  /** The directories to search for jars: a directory as given, and the directory a named jar sits in.
    *
    * `kotlin2cpg` treats every classpath entry as a directory to walk and contributes nothing for an entry that names a
    * file, so handing it the expanded jar list finds no jars at all and changes nothing -- silently, since the frontend
    * has no way to say the classpath it was given was useless.
    */
  private def classpathRoots(entries: Seq[String]): Set[String] =
    entries
      .flatMap(_.split(java.io.File.pathSeparatorChar).toSeq)
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(Paths.get(_))
      .map(path => if (Files.isDirectory(path)) path else path.getParent)
      .filter(path => path != null && Files.isDirectory(path))
      .map(_.toAbsolutePath.toString)
      .toSet

  /** Hand the jars to whichever JVM frontend can use them for type resolution. Done on the config object rather than as
    * a frontend argument, so that `--classpath` does not force the run out of this JVM and into a Joern distribution.
    */
  private def withClasspath(config: X2CpgConfig[?], entries: Seq[String]): X2CpgConfig[?] = config match {
    case c: JavaConfig                 => c.withInferenceJarPaths(classpathJars(entries))
    case c: io.joern.kotlin2cpg.Config => c.withClasspath(classpathRoots(entries))
    case other                         => other
  }

  private def parseInProcess(
    config: Main.Config,
    language: String,
    frontend: X2CpgFrontend,
    cpgPath: Path,
    outDir: Path
  ): Cpg = {
    val report                              = new ScanReport()
    var frontendConfig: frontend.ConfigType = frontend.defaultConfig
      .withInputPath(config.input)
      .withOutputPath(cpgPath.toString)
      .withReportMode(ReportMode.Json(Some(outDir.resolve("report.json").toString)))
    config.excludeRegex.foreach(r => frontendConfig = frontendConfig.withIgnoredFilesRegex(r))
    if (config.classpath.nonEmpty) {
      val jars    = classpathJars(config.classpath)
      val updated = withClasspath(frontendConfig, config.classpath)
      if (updated eq frontendConfig) log(s"--classpath has no effect for $language")
      else {
        log(s"resolving library types against ${jars.size} jars")
        frontendConfig = updated.asInstanceOf[frontend.ConfigType]
      }
    }
    val frontendName = frontend.getClass.getSimpleName
    log(s"running $frontendName in-process")
    val result = frontend.createCpg(frontendConfig, report)
    report.finish(
      frontendName,
      Versions.joern,
      frontendConfig,
      if (result.isSuccess) RunStatus.Completed else RunStatus.Failed
    )
    result match {
      case Success(cpg) => cpg
      case Failure(e)   => throw new RuntimeException(s"$frontendName failed: ${e.getMessage}", e)
    }
  }

  private def parseWithJoernParse(config: Main.Config, language: String, cpgPath: Path): Cpg = {
    val home = config.joernHome.getOrElse {
      throw new IllegalArgumentException(
        s"language $language needs a Joern distribution: pass --joern-home or set JOERN_HOME"
      )
    }
    val excludeArgs   = config.excludeRegex.toSeq.flatMap(r => Seq("--exclude-regex", r))
    val jars          = classpathJars(config.classpath)
    val classpathArgs = (language, jars.nonEmpty) match {
      case ("JAVASRC", true) => Seq("--inference-jar-paths", jars.mkString(java.io.File.pathSeparator))
      case ("KOTLIN", true)  => jars.toSeq.flatMap(jar => Seq("--classpath", jar))
      case _                 => Nil
    }
    val frontendArgs = excludeArgs ++ classpathArgs ++ config.frontendArgs
    val launcher     = frontendLaunchers.get(language).map(Paths.get(home).resolve(_)).filter(Files.isExecutable(_))
    val command      = launcher match {
      case Some(frontend) =>
        Seq(frontend.toString, config.input, "-o", cpgPath.toString) ++ frontendArgs
      case None =>
        // joern-parse only knows its own options; --exclude-regex belongs to the frontend, after --frontend-args
        Seq(
          Paths.get(home).resolve("joern-parse").toString,
          "--language",
          language,
          config.input,
          "-o",
          cpgPath.toString
        ) ++
          (if (frontendArgs.nonEmpty) "--frontend-args" +: frontendArgs else Nil)
    }
    log(s"running: ${command.mkString(" ")}")
    val result = ExternalCommand.run(command, mergeStdErrInStdOut = true).logIfFailed()
    if (!result.successful) {
      val tail = result.stdOut.takeRight(30).mkString("\n")
      throw new RuntimeException(s"frontend failed for $language; last output lines:\n$tail")
    }
    CpgBasedTool.loadFromFile(cpgPath.toString)
  }

  /** Default Joern layers, the data-flow overlay with the language semantics, and the framework models. */
  private def enrich(cpg: Cpg, config: Main.Config, language: String): Semantics = {
    val context   = new LayerCreatorContext(cpg)
    val semantics = semanticsFor(config, language)
    log("applying base, control flow, type relations and call graph layers")
    X2Cpg.applyDefaultOverlays(cpg)
    postProcessingLayer(language)
      .filter(_ => config.typeRecovery.getOrElse(!ResolvedByDeclaration.contains(language)))
      .filterNot(l => Overlays.appliedOverlays(cpg).contains(l.overlayName))
      .foreach { layer =>
        log(s"applying ${layer.overlayName}")
        layer.run(context)
      }
    if (config.typeStubs) {
      // a stub the user generated for their own dependencies wins over the bundled standard library
      val stubs = config.typeStubFiles.foldLeft(TypeStubs.load(language)) { (table, path) =>
        table ++ Using.resource(Source.fromFile(path, "UTF-8"))(TypeStubs.parse)
      }
      if (stubs.nonEmpty) {
        log(s"resolving calls through ${stubs.size} $language declarations")
        // the import scope first: it fixes the head of a chain, which is what the type stubs then follow
        new ImportScopeResolutionPass(cpg, stubs).createAndApply()
        new TypeStubResolutionPass(cpg, stubs).createAndApply()
        // last: it moves calls the two above may have just resolved onto the type that holds the body
        new MethodSetResolutionPass(cpg, stubs).createAndApply()
      }
    }
    if (config.nameLinking.getOrElse(!ResolvedByDeclaration.contains(language))) {
      log("linking unresolved calls by unique name")
      new CallLinking().run(context)
    }
    if (config.dataflow) {
      log("applying the data-flow overlay")
      new OssDataFlow(new OssDataFlowOptions(config.maxNumberOfDefinitions, semantics)).run(context)
    }
    log("applying framework models")
    new FrameworkModels().run(context)
    semantics
  }

  /** Joern's defaults, then the bundled semantics of the language, then the user's files; later ones win.
    *
    * A method name that starts with `^` or ends with `$` is matched as a regular expression. The semantics DSL has no
    * syntax for that, but library method full names carry signatures that differ per call site
    * (`java.sql.Statement.executeQuery:java.sql.ResultSet(java.lang.String)`), so an exact name is rarely what one
    * wants outside the built-ins of a language.
    */
  private[runner] def semanticsOf(config: Main.Config, language: String): Semantics = semanticsFor(config, language)

  private def semanticsFor(config: Main.Config, language: String): Semantics = {
    val parser  = new FullNameSemanticsParser()
    val bundled = bundledSemantics(language).map(text => parser.parse(normalizeSemantics(text))).getOrElse(Nil)
    val user    = config.semanticsFiles.flatMap { file =>
      parser.parse(normalizeSemantics(Files.readString(Paths.get(file))))
    }
    val all = (bundled.toList ++ user.toList).map(asRegexWhenPatternLike)
    if (bundled.nonEmpty) log(s"loaded ${bundled.size} bundled semantics for $language")
    if (user.nonEmpty) log(s"loaded ${user.size} user semantics")
    DefaultSemantics().after(FullNameSemantics.fromList(all))
  }

  /** Trims every line and replaces blank ones with a comment before parsing.
    *
    * Joern's semantics grammar lets a mapping's destination carry an optional argument name in quotes (`dst: argIdx
    * (argName)?`), and its lexer puts `\n` inside the `WHITESPACE` token. A line break followed by any further
    * whitespace is therefore consumed as a single skippable token, leaving nothing between a mapping and the next
    * entry: the parser reads that entry's quoted name as the destination's argument name and the entry is silently
    * lost.
    *
    * Three shapes trigger it, and the first report of this only caught one of them (joernio/joern#6594, where the
    * maintainer identified the broader cause):
    *
    *   - a blank line after a mapping
    *   - trailing whitespace after a mapping, even a single space or tab
    *   - an indented next entry
    *
    * Trimming each line removes the trailing and leading whitespace, and a `#` keeps a single newline in the token
    * stream where a blank line was. Indentation and blank lines are not meaningful in this DSL, so nothing is lost.
    * Fixed upstream in joernio/joern#6599 by removing `\n` from `WHITESPACE`; this stays until a release carries it,
    * and costs nothing afterwards.
    */
  private[runner] def normalizeSemantics(text: String): String =
    text.linesIterator
      .map { line =>
        val trimmed = line.trim
        if (trimmed.isEmpty) "#" else trimmed
      }
      .mkString("\n") + "\n"

  private def asRegexWhenPatternLike(semantic: FlowSemantic): FlowSemantic = {
    val name = semantic.methodFullName
    if (name.startsWith("^") || name.endsWith("$")) semantic.copy(regex = true) else semantic
  }

  private def bundledSemantics(language: String): Option[String] = {
    val resource = s"semantics/${language.toLowerCase}.semantics"
    Option(getClass.getClassLoader.getResourceAsStream(resource)).map { stream =>
      Using.resource(Source.fromInputStream(stream, "UTF-8"))(_.mkString)
    }
  }

  private def exportAll(cpg: Cpg, config: Main.Config, outDir: Path)(using semantics: Semantics): Unit = {
    config.exports.foreach { exportName =>
      val representation = Representation.withNameIgnoreCase(exportName.toLowerCase)
      val format         = Format.withNameIgnoreCase(config.format.toLowerCase)
      val target         = outDir.resolve("export").resolve(exportName.toLowerCase)
      if (Files.exists(target)) deleteRecursively(target)
      Files.createDirectories(target)
      log(s"exporting $representation as $format to $target")
      Exporter.exportGraph(cpg, representation, format, target)
    }
  }

  private def writeStats(cpg: Cpg, outDir: Path, language: String): Unit = {
    val stats = Stats.compute(cpg, language)
    Files.writeString(outDir.resolve("stats.json"), ujson.write(stats, indent = 2))
    log(s"stats: ${ujson.write(stats)}")
  }

  private def deleteRecursively(path: Path): Unit = {
    Using.resource(Files.walk(path)) { stream =>
      stream.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(Files.delete(_))
    }
  }
}

/** Graph export with the pipeline's semantics (joern-export always uses Joern's defaults). */
object Exporter {

  def exportGraph(cpg: Cpg, representation: Representation, format: Format, outDir: Path)(using
    semantics: Semantics
  ): Unit = {
    val context   = new LayerCreatorContext(cpg)
    val outDirStr = outDir.toString
    (format, representation) match {
      case (Format.Dot, Representation.Ast)   => new DumpAst(AstDumpOptions(outDirStr)).create(context)
      case (Format.Dot, Representation.Cfg)   => new DumpCfg(CfgDumpOptions(outDirStr)).create(context)
      case (Format.Dot, Representation.Cdg)   => new DumpCdg(CdgDumpOptions(outDirStr)).create(context)
      case (Format.Dot, Representation.Ddg)   => new DumpDdg(DdgDumpOptions(outDirStr)).create(context)
      case (Format.Dot, Representation.Pdg)   => new DumpPdg(PdgDumpOptions(outDirStr)).create(context)
      case (Format.Dot, Representation.Cpg14) => new DumpCpg14(Cpg14DumpOptions(outDirStr)).create(context)
      case _                                  =>
        Files.createDirectories(outDir)
        JoernExport.exportCpg(cpg, representation, format, outDir)
    }
  }
}
