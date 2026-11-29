package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.Cpg
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.LayerCreatorContext
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class FrameworkModelTests extends AnyWordSpec with Matchers {

  private def entryPoints(cpg: Cpg): List[(String, String)] = {
    new FrameworkModelLayer().run(new LayerCreatorContext(cpg))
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
          ("postx", "flask:POST /x")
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
