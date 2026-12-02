package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, ModifierTypes, NodeTypes}
import io.shiftleft.codepropertygraph.generated.nodes.{Call, Expression, Literal, Method, MethodRef, TypeDecl}
import io.shiftleft.semanticcpg.language.*

import scala.collection.mutable

/** Helpers shared by the framework models. */
private[overlays] object ModelSupport {

  def language(cpg: Cpg): String = cpg.metaData.language.headOption.getOrElse("")

  /** The code of the receiver (argument index 0), or "" when the call has none. */
  def receiverCode(call: Call): String = call.argument.find(_.argumentIndex == 0).map(_.code).getOrElse("")

  /** Unquotes a string literal; Python prefixes (`r'x'`, `b"x"`) and a Ruby symbol colon (`:users`) are dropped. */
  def stripQuotes(code: String): String = {
    val unprefixed = if (code.matches("^[rbfRBF]{1,2}[\"'].*")) code.dropWhile(c => c != '"' && c != '\'') else code
    unprefixed.stripPrefix("\"").stripSuffix("\"").stripPrefix("'").stripSuffix("'").stripPrefix(":")
  }

  /** The first positional string literal argument of a call, unquoted. Looks inside wrapper expressions such as Rust's
    * `&*"/"` adjustments; named arguments (`name="x"`) come last.
    */
  def literalArg(call: Call): Option[String] = {
    def isString(l: Literal): Boolean = l.code.matches("^[rbfRBF]{0,2}[\"'].*")
    call.argument.l
      .sortBy(a => if (a.argumentIndex > 0) a.argumentIndex else Int.MaxValue)
      .iterator
      .flatMap {
        case l: Literal => Option(l).filter(isString)
        case other      => other.ast.isLiteral.filter(isString).headOption
      }
      .nextOption()
      .map(l => stripQuotes(l.code))
  }

  /** The method a handler argument refers to: a method reference, or an identifier naming a function of the same file.
    */
  def handlerOf(cpg: Cpg, arg: Expression): List[Method] = arg match {
    case ref: MethodRef => cpg.method.fullNameExact(ref.methodFullName).l
    case ident: io.shiftleft.codepropertygraph.generated.nodes.Identifier =>
      val file = ident.file.name.headOption
      cpg.method.nameExact(ident.name).filterNot(_.isExternal).filter(m => file.forall(_ == m.filename)).l
    case access: Call if access.name == "<operator>.fieldAccess" =>
      // `handlers.login` or `require("./x").login`: a named function in another file, or a function assigned
      // to a property (`this.login = (req, res) => ...`, `module.exports.login = function ...`)
      access.argument.l
        .collectFirst { case f: io.shiftleft.codepropertygraph.generated.nodes.FieldIdentifier =>
          val named = cpg.method.nameExact(f.canonicalName).filterNot(_.isExternal).l
          if (named.nonEmpty) named else functionsAssignedToProperties(cpg).getOrElse(f.canonicalName, Nil)
        }
        .getOrElse(Nil)
    case _ => Nil
  }

  private val propertyIndex = new java.util.WeakHashMap[Cpg, Map[String, List[Method]]]()

  /** property name -> functions assigned to a property of that name anywhere in the CPG */
  def functionsAssignedToProperties(cpg: Cpg): Map[String, List[Method]] = propertyIndex.synchronized {
    Option(propertyIndex.get(cpg)).getOrElse {
      // methods by full name, built once: looking each one up with `cpg.method.fullNameExact` inside the loop below
      // scans every method in the graph per assignment, which is quadratic and becomes the slowest thing in the run
      // as soon as a project's dependencies are in the CPG
      val methodsByFullName = cpg.method.l.groupBy(_.fullName)
      val index             = cpg.assignment.l
        .flatMap { assignment =>
          val target = assignment.argument.find(_.argumentIndex == 1)
          val source = assignment.argument.find(_.argumentIndex == 2)
          (target, source) match {
            case (Some(access: Call), Some(ref: MethodRef)) if access.name == "<operator>.fieldAccess" =>
              access.argument.l
                .collectFirst { case f: io.shiftleft.codepropertygraph.generated.nodes.FieldIdentifier =>
                  methodsByFullName.getOrElse(ref.methodFullName, Nil).map(m => f.canonicalName -> m)
                }
                .getOrElse(Nil)
            case _ => Nil
          }
        }
        .groupMap(_._1)(_._2)
      propertyIndex.put(cpg, index)
      index
    }
  }

  /** All methods reachable through the handler arguments of `call`, starting at `fromIndex`. */
  def handlers(cpg: Cpg, call: Call, fromIndex: Int): List[Method] =
    call.argument.filter(_.argumentIndex >= fromIndex).l.flatMap(handlerOf(cpg, _))

  /** Type declarations whose inheritance chain (by name or full name) reaches one of `bases`. */
  def typeDeclsInheriting(cpg: Cpg, bases: Set[String]): List[TypeDecl] = {
    val byName                                                = cpg.typeDecl.l.groupBy(_.name)
    def chainReaches(t: TypeDecl, seen: Set[String]): Boolean = {
      val parents = t.inheritsFromTypeFullName.l
      parents.exists(p => bases.contains(p) || bases.contains(p.split("[.:]").last)) ||
      parents.exists { p =>
        val short = p.split("[.:]").last.stripSuffix("<class>")
        !seen.contains(short) && byName.getOrElse(short, Nil).exists(pt => chainReaches(pt, seen + short))
      }
    }
    cpg.typeDecl.filterNot(_.isExternal).filter(t => chainReaches(t, Set(t.name))).l
  }

  def publicMethodsOf(typeDecl: TypeDecl): List[Method] =
    typeDecl.method
      .filterNot(m => m.name.startsWith("<") || m.name == "initialize")
      .filter(m => m.modifier.modifierType.toSet.contains(ModifierTypes.PUBLIC))
      .l
}

/** Rails: public actions of controllers (classes inheriting ApplicationController / ActionController::*) together with
  * the routes of `config/routes.rb` that reach them.
  */
object RailsModel extends FrameworkModel {
  override val name = "rails"

  // deliberately not the bare `Base`/`API`: every ActiveRecord model inherits from `ActiveRecord::Base`
  private val ControllerBases = Set("ApplicationController", "ActionController::Base", "ActionController::API")
  private val Verbs           = Set("get", "post", "put", "patch", "delete", "match")
  private val ResourceActions = List("index", "show", "new", "create", "edit", "update", "destroy")

  override def appliesTo(cpg: Cpg): Boolean =
    ModelSupport.language(cpg) == "RUBYSRC" && cpg.typeDecl.name(".*Controller").nonEmpty

  /** controller class name -> (action -> route description) */
  private def routes(cpg: Cpg): Map[String, Map[String, String]] = {
    val result = mutable.Map.empty[String, mutable.Map[String, String]]
    def add(controller: String, action: String, route: String): Unit =
      result.getOrElseUpdate(controller, mutable.Map.empty).getOrElseUpdate(action, route)
    def controllerClass(snake: String): String =
      snake.split("/").last.split("_").map(_.capitalize).mkString + "Controller"
    cpg.file.name(".*routes\\.rb").method.ast.isCall.foreach { call =>
      val literals = call.argument.isLiteral.code.l.map(ModelSupport.stripQuotes)
      if (Verbs.contains(call.name)) {
        literals.find(_.contains("#")).foreach { target =>
          val Array(ctrl, action) = target.split("#", 2)
          val path                = literals.find(!_.contains("#")).getOrElse("")
          add(controllerClass(ctrl), action, s"${call.name.toUpperCase} $path")
        }
      } else if (call.name == "resources" || call.name == "resource") {
        literals.headOption.orElse(call.argument.code.l.find(_.startsWith(":")).map(_.stripPrefix(":"))).foreach {
          res =>
            ResourceActions.foreach(action => add(controllerClass(res), action, s"${call.name} $res#$action"))
        }
      }
    }
    result.view.mapValues(_.toMap).toMap
  }

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val routeTable  = routes(cpg)
    val controllers = ModelSupport.typeDeclsInheriting(cpg, ControllerBases) ++
      cpg.typeDecl.filterNot(_.isExternal).name(".*Controller").l
    controllers.distinct.filterNot(_.name.endsWith("<class>")).iterator.flatMap { controller =>
      ModelSupport.publicMethodsOf(controller).map { action =>
        val route = routeTable.getOrElse(controller.name, Map.empty).get(action.name)
        (action, route.map(r => s"$name:$r").getOrElse(s"$name:public ${controller.name}#${action.name}"))
      }
    }
  }
}

/** Python web frameworks: Flask / FastAPI route decorators, Django Rest Framework `api_view`, and Django URL patterns
  * (`path(..., view)` and class-based views via `as_view()`).
  */
object PythonWebModel extends FrameworkModel {
  override val name = "python-web"

  private val DecoratorPattern = """^([\w.]+)\.(route|get|post|put|patch|delete|head|options|api_route|websocket)\(""".r
  private val PathPattern      = """\(\s*["']([^"']*)["']""".r
  // `@app.route("/x", methods=["POST", "PUT"])`: the decorator's name says nothing about the verb, the keyword does
  private val MethodsPattern   = """methods\s*=\s*[\[(]([^\])]*)[\])]""".r
  private val VerbPattern      = """["'](\w+)["']""".r
  private val ClassViewMethods = Set("get", "post", "put", "patch", "delete", "head", "options", "dispatch")
  private val ViewSetActions   = Set("list", "retrieve", "create", "update", "partial_update", "destroy")

  override def appliesTo(cpg: Cpg): Boolean = Set("PYTHONSRC", "PYTHON").contains(ModelSupport.language(cpg))

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val decorated = cpg.call.filter(_.argument.isMethodRef.nonEmpty).l.flatMap { call =>
      val code = call.code
      DecoratorPattern.findFirstMatchIn(code) match {
        case Some(m) =>
          val declared = MethodsPattern
            .findFirstMatchIn(code)
            .map(found => VerbPattern.findAllMatchIn(found.group(1)).map(_.group(1).toUpperCase).mkString("|"))
            .filter(_.nonEmpty)
          val verb = m.group(2) match {
            case "route" | "api_route" => declared.getOrElse("ANY")
            case v                     => v.toUpperCase
          }
          val path = PathPattern.findFirstMatchIn(code).map(_.group(1)).getOrElse("")
          ModelSupport.handlers(cpg, call, 1).map(h => (h, s"flask:$verb $path"))
        case None if code.startsWith("api_view(") =>
          ModelSupport.handlers(cpg, call, 1).map(h => (h, s"drf:api_view"))
        case None => Nil
      }
    }
    val urlPatterns = cpg.call.name("path", "re_path", "url").l.flatMap { call =>
      val route      = ModelSupport.literalArg(call).getOrElse("")
      val direct     = ModelSupport.handlers(cpg, call, 2).map(h => (h, s"django:$route"))
      val classBased = call.argument.isCall.filter(_.code.endsWith(".as_view()")).l.flatMap { asView =>
        val className = asView.code.stripSuffix(".as_view()").split('.').last
        // pysrc2cpg nests class methods under the class body, so match on the full name instead of AST edges
        cpg.method
          .filter(m => ClassViewMethods.contains(m.name) && m.fullName.endsWith(s".$className.${m.name}"))
          .map(m => (m, s"django:$route $className.${m.name}"))
          .l
      }
      direct ++ classBased
    }
    // Django REST framework routers: `router.register("users", UserViewSet)` exposes the viewset actions
    val viewSets =
      cpg.call
        .nameExact("register")
        .filter(c => ModelSupport.receiverCode(c).toLowerCase.contains("router"))
        .l
        .flatMap { call =>
          val prefix = ModelSupport.literalArg(call).getOrElse("")
          call.argument.isIdentifier.filter(_.argumentIndex == 2).name.l.flatMap { className =>
            cpg.method
              .filter(m => ViewSetActions.contains(m.name) && m.fullName.endsWith(s".$className.${m.name}"))
              .map(m => (m, s"drf:$prefix $className.${m.name}"))
              .l
          }
        }
    (decorated ++ urlPatterns ++ viewSets).iterator
  }
}

/** Java: Spring MVC / WebFlux mappings, JAX-RS resources and servlets. */
object JavaWebModel extends FrameworkModel {
  override val name = "java-web"

  private val SpringMapping = """^(Get|Post|Put|Delete|Patch|Request)Mapping$""".r
  private val JaxRsVerbs    = Set("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS")
  private val ServletDo     = Set("doGet", "doPost", "doPut", "doDelete", "doHead", "doOptions", "service")
  private val PathPattern   = """["']([^"']*)["']""".r

  // Spring, JAX-RS and the servlet API are JVM-wide, so this covers Kotlin too
  override def appliesTo(cpg: Cpg): Boolean =
    Set("JAVASRC", "JAVA", "KOTLIN").contains(ModelSupport.language(cpg))

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val annotated = cpg.method.filterNot(_.isExternal).l.flatMap { method =>
      method.annotation.l.collectFirst {
        case a if SpringMapping.matches(a.name) =>
          val verb = a.name.stripSuffix("Mapping").toUpperCase match { case "REQUEST" => "ANY"; case v => v }
          val path = PathPattern.findFirstMatchIn(a.code).map(_.group(1)).getOrElse("")
          (method, s"spring:$verb $path".trim)
        case a if JaxRsVerbs.contains(a.name) && a.fullName.contains("ws.rs") =>
          (method, s"jaxrs:${a.name}")
      }
    }
    val servlets = ModelSupport.typeDeclsInheriting(cpg, Set("HttpServlet", "GenericServlet")).flatMap { servlet =>
      servlet.method.filter(m => ServletDo.contains(m.name)).map(m => (m, s"servlet:${m.name}"))
    }
    (annotated ++ servlets).iterator
  }
}

/** JavaScript / TypeScript: Express, Fastify and Koa style `app.get(path, handler...)` registrations. */
object ExpressModel extends FrameworkModel {
  override val name = "express"

  private val Verbs     = Set("get", "post", "put", "delete", "patch", "all", "head", "options", "use")
  private val Receivers = Set("app", "router", "server", "api", "fastify", "koa", "r")

  override def appliesTo(cpg: Cpg): Boolean = Set("JSSRC", "JAVASCRIPT").contains(ModelSupport.language(cpg))

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    cpg.call.filter(c => Verbs.contains(c.name)).iterator.flatMap { call =>
      val receiver   = ModelSupport.receiverCode(call)
      val frameworky = call.methodFullName.matches(".*(express|fastify|koa|router).*") || Receivers.contains(receiver)
      ModelSupport.literalArg(call) match {
        case Some(path) if frameworky =>
          ModelSupport.handlers(cpg, call, 2).map(h => (h, s"$name:${call.name.toUpperCase} $path"))
        case _ => Nil
      }
    }
  }
}

/** Go: net/http `HandleFunc`/`Handle`, and gin / echo / chi style verb registrations. */
object GoWebModel extends FrameworkModel {
  override val name = "go-web"

  private val Registrations = Set(
    "HandleFunc",
    "Handle",
    "GET",
    "POST",
    "PUT",
    "DELETE",
    "PATCH",
    "HEAD",
    "OPTIONS",
    "Any",
    "Get",
    "Post",
    "Put",
    "Delete",
    "Patch"
  )

  override def appliesTo(cpg: Cpg): Boolean = ModelSupport.language(cpg) == "GOLANG"

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    cpg.call.filter(c => Registrations.contains(c.name)).iterator.flatMap { call =>
      ModelSupport.literalArg(call) match {
        case Some(path) => ModelSupport.handlers(cpg, call, 1).map(h => (h, s"$name:${call.name} $path"))
        case None       => Nil
      }
    }
  }
}

/** C#: ASP.NET Core controllers (`[HttpGet]` actions and public actions of `ControllerBase` subclasses) and minimal
  * APIs (`app.MapGet(path, handler)`).
  */
object AspNetModel extends FrameworkModel {
  override val name = "aspnet"

  private val HttpAttribute    = """^Http(Get|Post|Put|Delete|Patch|Head|Options)$""".r
  private val MapCalls         = Set("MapGet", "MapPost", "MapPut", "MapDelete", "MapPatch", "Map", "MapMethods")
  private val PathPattern      = """["']([^"']*)["']""".r
  private val WebFormsHandlers = Set("Page_Load", "Page_Init", "Page_PreRender", "Application_Start", "Session_Start")

  override def appliesTo(cpg: Cpg): Boolean = Set("CSHARPSRC", "CSHARP").contains(ModelSupport.language(cpg))

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val controllers = (ModelSupport.typeDeclsInheriting(cpg, Set("ControllerBase", "Controller", "ApiController")) ++
      cpg.typeDecl.filterNot(_.isExternal).name(".*Controller").l).distinct
    val actions = controllers.flatMap { controller =>
      ModelSupport.publicMethodsOf(controller).map { action =>
        val http = action.annotation.l.collectFirst {
          case a if HttpAttribute.matches(a.name) =>
            val path = PathPattern.findFirstMatchIn(a.code).map(_.group(1)).getOrElse("")
            s"$name:${a.name.stripPrefix("Http").toUpperCase} $path".trim
        }
        (action, http.getOrElse(s"$name:public ${controller.name}.${action.name}"))
      }
    }
    // ASP.NET WebForms: code-behind pages react to lifecycle and control events
    val webForms =
      ModelSupport.typeDeclsInheriting(cpg, Set("Page", "System.Web.UI.Page", "MasterPage")).flatMap { page =>
        page.method
          .filter(m => WebFormsHandlers.contains(m.name) || m.name.matches(".*_(Click|Command|Changed|Load|Init)$"))
          .map(m => (m, s"$name:webforms ${page.name}.${m.name}"))
      }
    val minimal = cpg.call.filter(c => MapCalls.contains(c.name)).l.flatMap { call =>
      ModelSupport.literalArg(call).toList.flatMap { path =>
        ModelSupport.handlers(cpg, call, 2).map(h => (h, s"$name:${call.name.stripPrefix("Map").toUpperCase} $path"))
      }
    }
    (actions ++ webForms ++ minimal).iterator
  }
}
