package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, ModifierTypes}
import io.shiftleft.codepropertygraph.generated.nodes.{Block, Call, Literal, Method, MethodRef, TypeRef}
import io.shiftleft.semanticcpg.language.*

/** PHP: Laravel routes (`Route::get($path, handler)`), Symfony `#[Route]` attributes, public actions of controllers,
  * and plain scripts that read the request superglobals (`$_GET`, `$_POST`, ...), which the web server exposes
  * directly.
  */
object PhpWebModel extends FrameworkModel {
  override val name = "php-web"

  private val LaravelVerbs     = Set("get", "post", "put", "patch", "delete", "options", "any", "match")
  private val LaravelResources = Set("resource", "apiResource")
  private val ResourceActions  = List("index", "create", "store", "show", "edit", "update", "destroy")
  private val Superglobals     = Set("_GET", "_POST", "_REQUEST", "_COOKIE", "_FILES", "_SERVER")
  private val PathPattern      = """["']([^"']*)["']""".r

  override def appliesTo(cpg: Cpg): Boolean = ModelSupport.language(cpg) == "PHP"

  private def isRouteFacade(call: Call): Boolean =
    call.methodFullName.endsWith("Facades\\Route." + call.name) || call.code.startsWith("Route::")

  /** `[Ctrl::class, 'show']` (a BLOCK), `'Ctrl@show'` or a closure */
  private def laravelHandlers(cpg: Cpg, arg: io.shiftleft.codepropertygraph.generated.nodes.Expression): List[Method] =
    arg match {
      case ref: MethodRef                         => cpg.method.fullNameExact(ref.methodFullName).l
      case lit: Literal if lit.code.contains("@") =>
        val Array(ctrl, action) = ModelSupport.stripQuotes(lit.code).split("@", 2)
        controllerMethods(cpg, ctrl.split("\\\\").last, Set(action))
      case block: Block =>
        val classes = block.ast.isTypeRef.l.map(t => t.typeFullName.stripSuffix(".class").split("\\\\").last)
        val names   = block.ast.isLiteral.l.map(l => ModelSupport.stripQuotes(l.code)).filter(_.matches("\\w+"))
        classes.flatMap(cls => controllerMethods(cpg, cls, names.toSet))
      case _ => Nil
    }

  private def controllerMethods(cpg: Cpg, className: String, actions: Set[String]): List[Method] =
    cpg.typeDecl.nameExact(className).method.filter(m => actions.contains(m.name)).l

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    val laravel =
      cpg.call.filter(c => (LaravelVerbs ++ LaravelResources).contains(c.name) && isRouteFacade(c)).l.flatMap { call =>
        val path = ModelSupport.literalArg(call).getOrElse("")
        if (LaravelResources.contains(call.name)) {
          call.argument.isTypeRef.l.flatMap { t =>
            val cls = t.typeFullName.stripSuffix(".class").split("\\\\").last
            controllerMethods(cpg, cls, ResourceActions.toSet).map(m => (m, s"laravel:${call.name} $path#${m.name}"))
          }
        } else {
          call.argument.filter(_.argumentIndex >= 2).l.flatMap(laravelHandlers(cpg, _)).map { m =>
            (m, s"laravel:${call.name.toUpperCase} $path")
          }
        }
      }
    val symfony = cpg.method.filterNot(_.isExternal).l.flatMap { method =>
      method.annotation.l.collectFirst {
        case a if a.name == "Route" && a.fullName.contains("Routing") =>
          val path = PathPattern.findFirstMatchIn(a.ast.isLiteral.code.l.mkString(" ")).map(_.group(1)).getOrElse("")
          (method, s"symfony:Route $path".trim)
      }
    }
    val controllers =
      (ModelSupport.typeDeclsInheriting(cpg, Set("Controller", "AbstractController", "BaseController")) ++
        cpg.typeDecl.filterNot(_.isExternal).name(".*Controller").l).distinct
    val actions = controllers.flatMap { controller =>
      ModelSupport.publicMethodsOf(controller).filterNot(_.name.startsWith("__")).map { m =>
        (m, s"php:public ${controller.name}.${m.name}")
      }
    }
    // one entry point per file and superglobal: a script that reads `$_GET` twice is still one entry point
    val globalsByFile = cpg.method.nameExact("<global>").l.groupBy(_.filename)
    val scripts       = cpg.identifier
      .filter(i => Superglobals.contains(i.name))
      .l
      .flatMap(ident => ident.file.name.headOption.map(_ -> ident.name))
      .distinct
      .flatMap { case (file, superglobal) =>
        globalsByFile.getOrElse(file, Nil).map(method => (method, s"php:script $$$superglobal"))
      }
    (laravel ++ symfony ++ actions ++ scripts).iterator
  }
}

/** Rust: axum / actix-web / rocket. Attribute macros (`#[actix_web::get("/x")]`, `#[rocket::get("/x")]`) become
  * annotations; builder-style registrations (`Router::new().route("/x", get(h))`, `.route("/x", web::get().to(h))`) are
  * calls named `route` whose handler arguments contain method references.
  */
object RustWebModel extends FrameworkModel {
  override val name = "rust-web"

  private val Verbs           = Set("get", "post", "put", "delete", "patch", "head", "options", "any", "route")
  private val PathPattern     = """["']([^"']*)["']""".r
  private val ResourcePattern = """(?:resource|scope)\(\s*&?\*?"([^"]*)"\)""".r

  override def appliesTo(cpg: Cpg): Boolean = ModelSupport.language(cpg) == "RUST"

  override def entryPoints(cpg: Cpg): Iterator[(Method, String)] = {
    // `#[get("/x")]`: the macro is often imported unqualified, so accept any verb attribute that carries a path
    val attributed = cpg.method.filterNot(_.isExternal).l.flatMap { method =>
      method.annotation.l.collectFirst {
        case a
            if Verbs.contains(a.name) && (a.fullName
              .matches("(actix_web|rocket|axum.*|poem.*)::.*") || PathPattern.findFirstIn(a.code).isDefined) =>
          val path = PathPattern.findFirstMatchIn(a.code).map(_.group(1)).getOrElse("")
          (method, s"$name:${a.name.toUpperCase} $path".trim)
      }
    }
    // axum `.route("/x", get(h))`, actix `.route("/x", web::get().to(h))` and `web::resource("/x").route(web::get().to(h))`
    val registered = cpg.call.nameExact("route").l.flatMap { call =>
      val path = ModelSupport.literalArg(call).orElse {
        ResourcePattern.findFirstMatchIn(ModelSupport.receiverCode(call)).map(_.group(1))
      }
      path.toList.flatMap { p =>
        call.argument.filter(_.argumentIndex >= 1).ast.isMethodRef.l.flatMap { ref =>
          val verb = ref.astParent match {
            case parent: Call if Verbs.contains(parent.name) && parent.name != "route" => parent.name.toUpperCase
            case parent: Call                                                          =>
              """web::(get|post|put|delete|patch)\(""".r
                .findFirstMatchIn(parent.code)
                .map(_.group(1).toUpperCase)
                .getOrElse("ANY")
            case _ => "ANY"
          }
          cpg.method.fullNameExact(ref.methodFullName).l.map(m => (m, s"$name:$verb $p"))
        }
      }
    }
    // actix `.service(handler)` registers a handler whose path comes from its attribute; tag it anyway when the
    // attribute was not recognised
    val serviced = cpg.call.nameExact("service").argument.isMethodRef.l.flatMap { ref =>
      cpg.method.fullNameExact(ref.methodFullName).filter(_.annotation.isEmpty).l.map(m => (m, s"$name:service"))
    }
    (attributed ++ registered ++ serviced).iterator
  }
}
