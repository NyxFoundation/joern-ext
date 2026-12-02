package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class FrameworkModelTests extends AnyWordSpec with Matchers {

  private def entryPoints(cpg: Cpg): List[(String, String)] = {
    new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))
    cpg.tag
      .nameExact(FrameworkModels.TagEntryPoint)
      .l
      .flatMap { tag =>
        cpg.method.where(_.tag.nameExact(tag.name).valueExact(tag.value)).name.l.map(_ -> tag.value)
      }
      .distinct
      .sorted
  }

  "the Rails model" should {
    "tag controller actions with their routes" in {
      FrontendFixtures.rubyCpg(
        Map(
          "app/controllers/users_controller.rb" -> """class UsersController < ApplicationController
            |  def index; end
            |  def show; end
            |  def orphan; end
            |  private
            |  def auth; end
            |end
            |""".stripMargin,
          "app/controllers/status_controller.rb" -> """class StatusController < ApplicationController
            |  def health; end
            |end
            |""".stripMargin,
          "config/routes.rb" -> """Rails.application.routes.draw do
            |  resources :users, only: [:index, :show]
            |  get "/health", to: "status#health"
            |end
            |""".stripMargin
        )
      ) { cpg =>
        FrameworkModels.applicable(cpg).map(_.name) shouldBe List("rails")
        entryPoints(cpg) shouldBe List(
          ("health", "rails:GET /health"),
          ("index", "rails:resources users#index"),
          ("orphan", "rails:public UsersController#orphan"),
          ("show", "rails:resources users#show")
        )
      }
    }
  }

  "the Python web model" should {
    "tag Flask routes and Django url patterns" in {
      FrontendFixtures.pythonCpg(
        Map(
          "app.py" -> """from flask import Flask
            |app = Flask(__name__)
            |@app.route("/")
            |def index():
            |    return "hi"
            |@app.post("/x")
            |def postx():
            |    return "x"
            |@app.route("/upload", methods=["POST", "PUT"])
            |def upload():
            |    return "up"
            |def helper():
            |    pass
            |""".stripMargin,
          "urls.py" -> """from django.urls import path
            |from . import views
            |urlpatterns = [path("a/", views.a_view), path("b/", views.BView.as_view())]
            |""".stripMargin,
          "views.py" -> """from django.views import View
            |def a_view(request):
            |    return None
            |class BView(View):
            |    def get(self, request):
            |        return None
            |    def helper(self):
            |        pass
            |""".stripMargin
        )
      ) { cpg =>
        FrameworkModels.applicable(cpg).map(_.name) shouldBe List("python-web")
        entryPoints(cpg) shouldBe List(
          ("a_view", "django:a/"),
          ("get", "django:b/ BView.get"),
          ("index", "flask:ANY /"),
          ("postx", "flask:POST /x"),
          // `route` says nothing about the verb; `methods=` does, and a route that only answers POST is not
          // reachable by a GET
          ("upload", "flask:POST|PUT /upload")
        )
      }
    }
  }

  "the Java web model" should {
    "tag Spring mappings and servlets" in {
      FrontendFixtures.javaCpg(
        Map(
          "UserController.java" -> """package demo;
            |import org.springframework.web.bind.annotation.*;
            |@RestController
            |public class UserController {
            |  @GetMapping("/users/{id}")
            |  public String get(@PathVariable String id) { return id; }
            |  @RequestMapping(value = "/all", method = RequestMethod.POST)
            |  public String all() { return "all"; }
            |  private String helper() { return ""; }
            |}
            |""".stripMargin,
          "Hello.java" -> """package demo;
            |import javax.servlet.http.*;
            |public class Hello extends HttpServlet {
            |  protected void doGet(HttpServletRequest req, HttpServletResponse res) {}
            |  private void other() {}
            |}
            |""".stripMargin
        )
      ) { cpg =>
        FrameworkModels.applicable(cpg).map(_.name) shouldBe List("java-web")
        entryPoints(cpg) shouldBe List(
          ("all", "spring:ANY /all"),
          ("doGet", "servlet:doGet"),
          ("get", "spring:GET /users/{id}")
        )
      }
    }
  }

  "the Express model (needs JOERN_HOME)" should {
    "tag route handlers" in {
      val ran = FrontendFixtures.viaJoernParse(
        "JSSRC",
        Map("app.js" -> """const express = require("express");
            |const app = express();
            |function listUsers(req, res) { res.send("u"); }
            |app.get("/users", listUsers);
            |app.post("/login", (req, res) => { res.send("ok"); });
            |app.listen(3000);
            |""".stripMargin)
      ) { cpg =>
        entryPoints(cpg) shouldBe List(("<lambda>0", "express:POST /login"), ("listUsers", "express:GET /users"))
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }

  "the Go model (needs JOERN_HOME)" should {
    "tag net/http and gin registrations" in {
      val ran = FrontendFixtures.viaJoernParse(
        "GOLANG",
        Map(
          "go.mod"  -> "module example.com/app\n\ngo 1.21\n",
          "main.go" -> """package main
            |import ("net/http"; "github.com/gin-gonic/gin")
            |func hello(w http.ResponseWriter, r *http.Request) {}
            |func main() {
            |  http.HandleFunc("/hello", hello)
            |  r := gin.Default()
            |  r.GET("/ping", func(c *gin.Context) {})
            |}
            |""".stripMargin
        )
      ) { cpg =>
        entryPoints(cpg) shouldBe List(("<lambda>0", "go-web:GET /ping"), ("hello", "go-web:HandleFunc /hello"))
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }

  "the ASP.NET model (needs JOERN_HOME)" should {
    "tag controller actions and minimal API handlers" in {
      val ran = FrontendFixtures.viaJoernParse(
        "CSHARPSRC",
        Map(
          "Program.csproj" -> """<Project Sdk="Microsoft.NET.Sdk.Web"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup></Project>""",
          "UsersController.cs" -> """using Microsoft.AspNetCore.Mvc;
            |namespace Demo {
            |  public class UsersController : ControllerBase {
            |    [HttpGet("{id}")]
            |    public string Get(int id) { return "x"; }
            |    public string Helper() { return ""; }
            |    private string Hidden() { return ""; }
            |  }
            |}
            |""".stripMargin,
          "Program.cs" -> """var builder = WebApplication.CreateBuilder(args);
            |var app = builder.Build();
            |app.MapGet("/ping", () => "pong");
            |app.Run();
            |""".stripMargin
        )
      ) { cpg =>
        entryPoints(cpg) shouldBe List(
          ("<lambda>0", "aspnet:GET /ping"),
          ("Get", "aspnet:GET {id}"),
          ("Helper", "aspnet:public UsersController.Helper")
        )
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }
}

class PhpRustModelTests extends AnyWordSpec with Matchers {

  private def entryPoints(cpg: Cpg): List[(String, String)] = {
    new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))
    cpg.tag
      .nameExact(FrameworkModels.TagEntryPoint)
      .l
      .flatMap { tag =>
        cpg.method.where(_.tag.nameExact(tag.name).valueExact(tag.value)).name.l.map(_ -> tag.value)
      }
      .distinct
      .sorted
  }

  "the PHP model (needs JOERN_HOME and php)" should {
    "tag Laravel routes, Symfony attributes, controller actions and scripts reading superglobals" in {
      val ran = FrontendFixtures.viaJoernParse(
        "PHP",
        Map(
          "routes/web.php" -> """<?php
            |use Illuminate\Support\Facades\Route;
            |use App\Http\Controllers\UserController;
            |Route::get('/users/{id}', [UserController::class, 'show']);
            |Route::post('/login', 'AuthController@login');
            |Route::get('/ping', function () { return 'pong'; });
            |Route::resource('photos', PhotoController::class);
            |""".stripMargin,
          "app/Http/Controllers/UserController.php" -> """<?php
            |namespace App\Http\Controllers;
            |use Symfony\Component\Routing\Attribute\Route;
            |class UserController extends Controller {
            |  public function show($id) { return $id; }
            |  #[Route('/sym/{id}', methods: ['GET'])]
            |  public function sym($id) { return $id; }
            |  private function helper() {}
            |}
            |""".stripMargin,
          "app/Http/Controllers/PhotoController.php" -> """<?php
            |namespace App\Http\Controllers;
            |class PhotoController extends Controller {
            |  public function index() {}
            |  public function show($id) {}
            |}
            |""".stripMargin,
          "legacy/login.php" -> """<?php
            |$user = $_POST['user'];
            |echo $user;
            |""".stripMargin
        )
      ) { cpg =>
        val eps = entryPoints(cpg)
        eps should contain allOf (
          ("show", "laravel:GET /users/{id}"),
          ("routes/web.php:<global>.<lambda>0", "laravel:GET /ping"),
          ("index", "laravel:resource photos#index"),
          ("show", "laravel:resource photos#show"),
          ("sym", "symfony:Route /sym/{id}"),
          ("sym", "php:public UserController.sym"),
          ("<global>", "php:script $_POST")
        )
        eps.map(_._1) should not contain "helper"
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }

  "the Rust model (needs JOERN_HOME)" should {
    "tag attribute routes and builder registrations" in {
      val ran = FrontendFixtures.viaJoernParse(
        "RUST",
        Map(
          "Cargo.toml"  -> "[package]\nname = \"app\"\nversion = \"0.1.0\"\nedition = \"2021\"\n",
          "src/main.rs" -> """use axum::{routing::{get, post}, Router};
            |use actix_web::{web, App, HttpServer, Responder};
            |async fn list_users() -> &'static str { "users" }
            |async fn create_user() -> &'static str { "created" }
            |#[actix_web::get("/hello")]
            |async fn hello() -> impl Responder { "hi" }
            |async fn actix_handler() -> impl Responder { "a" }
            |fn helper() {}
            |fn main() {
            |    let app = Router::new().route("/users", get(list_users).post(create_user));
            |    let srv = HttpServer::new(|| App::new().service(hello).route("/actix", web::get().to(actix_handler)));
            |}
            |""".stripMargin
        )
      ) { cpg =>
        entryPoints(cpg) shouldBe List(
          ("actix_handler", "rust-web:GET /actix"),
          ("create_user", "rust-web:POST /users"),
          ("hello", "rust-web:GET /hello"),
          ("list_users", "rust-web:GET /users")
        )
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }

  "the Python model" should {
    "tag DRF viewset actions registered on a router" in {
      FrontendFixtures.pythonCpg(Map("api.py" -> """from rest_framework import routers, viewsets
            |class UserViewSet(viewsets.ModelViewSet):
            |    def list(self, request):
            |        return None
            |    def helper(self):
            |        pass
            |router = routers.DefaultRouter()
            |router.register(r'users', UserViewSet, basename='user')
            |""".stripMargin)) { cpg =>
        entryPoints(cpg) shouldBe List(("list", "drf:users UserViewSet.list"))
      }
    }
  }
}

class KotlinModelTests extends AnyWordSpec with Matchers {

  private def entryPoints(cpg: Cpg): List[(String, String)] = {
    new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))
    cpg.tag
      .nameExact(FrameworkModels.TagEntryPoint)
      .l
      .flatMap { tag =>
        cpg.method.where(_.tag.nameExact(tag.name).valueExact(tag.value)).name.l.map(_ -> tag.value)
      }
      .distinct
      .sorted
  }

  "the Kotlin models (needs JOERN_HOME)" should {
    "tag Ktor routes with their nested path, and Spring controllers on Kotlin" in {
      val ran = FrontendFixtures.viaJoernParse(
        "KOTLIN",
        Map("Main.kt" -> """import io.ktor.server.application.*
            |import io.ktor.server.routing.*
            |import org.springframework.web.bind.annotation.*
            |
            |fun Application.module() {
            |    routing {
            |        get("/users") { call.respondText("users") }
            |        route("/api") {
            |            post("/items") { call.respondText("items") }
            |        }
            |    }
            |}
            |
            |@RestController
            |class UserController {
            |    @GetMapping("/spring/{id}")
            |    fun get(@PathVariable id: String): String { return id }
            |    private fun helper() {}
            |}
            |""".stripMargin)
      ) { cpg =>
        FrameworkModels.applicable(cpg).map(_.name).sorted shouldBe List("java-web", "ktor")
        val tagged = entryPoints(cpg)
        tagged.map(_._2) should contain allOf ("ktor:GET /users", "ktor:POST /api/items", "spring:GET /spring/{id}")
        tagged.map(_._1) should not contain "helper"
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }

    "tag Ktor request accessors as sources and the response side as a sink" in {
      val ran = FrontendFixtures.viaJoernParse(
        "KOTLIN",
        Map("Api.kt" -> """import io.ktor.server.application.*
            |import io.ktor.server.routing.*
            |fun Application.module() {
            |    routing {
            |        post("/echo") {
            |            val body = call.receiveText()
            |            call.respondText(body)
            |        }
            |    }
            |}
            |""".stripMargin)
      ) { cpg =>
        new io.joern.joernext.FrameworkModels().run(new LayerCreatorContext(cpg))
        cpg.tag.nameExact(SourcesAndSinks.SourceTag).value.l.distinct shouldBe List("java:request:ktor")
        cpg.tag.nameExact(SourcesAndSinks.SinkTag).value.l.distinct shouldBe List("java:xss:ktor")
      }
      if (ran.isEmpty) info("skipped: JOERN_HOME not set")
    }
  }
}
