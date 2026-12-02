package io.nyxfoundation.joernext.overlays

import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes}
import io.shiftleft.codepropertygraph.generated.nodes.{Call, CfgNode, Identifier, MethodParameterIn, NewTag}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*

import scala.util.matching.Regex

/** Where attacker-controlled data enters (`SOURCE`) and where it must not arrive unchecked (`SINK`), per language and
  * framework. These are the two ends of every taint question; tagging them in the CPG means a query can start from
  * `cpg.tag.nameExact("SOURCE")` instead of guessing names per project.
  *
  * Matching is by name and code pattern, so it works on CPGs built without dependencies. Tag values are
  * `<language>:<category>:<what>`, e.g. `php:request:$_GET`, `python:command:subprocess.Popen`.
  */
object SourcesAndSinks {
  val SourceTag = "SOURCE"
  val SinkTag   = "SINK"

  /** Parameters of an entry point that carry framework plumbing rather than attacker input.
    *
    * Every parameter of an externally reachable method is treated as a possible flow start, which is right for a
    * handler's request arguments and wrong for the object itself (`this`, `self`) or for the response and continuation
    * a web framework passes alongside it (`res`, `next`). A flow from `res` into `res.render(...)` says nothing.
    * Measured across the bench corpus, 139 of 594 findings started from one of these.
    *
    * A parameter is only skipped when nothing else marks it as a source: a Spring `@RequestParam String response`
    * carries its own SOURCE tag from a ParameterRule and is kept, so the exclusion cannot hide a real input.
    */
  val PlumbingParameterNames: Set[String] =
    Set("this", "self", "res", "response", "next", "callback", "done")

  /** Whether a parameter of an entry point should be skipped as a flow start.
    *
    * `hasOwnSourceTag` is the escape hatch that keeps this safe: a parameter a rule already recognised as input is
    * never skipped, however it is named.
    */
  def isPlumbingParameter(name: String, hasOwnSourceTag: Boolean): Boolean =
    !hasOwnSourceTag && PlumbingParameterNames.contains(name.toLowerCase)

  /** A rule matches calls by name (and optionally by a regex on the receiver/code) or identifiers by name. */
  sealed trait Rule { def category: String; def what: String }

  /** @param codePattern
    *   when set, the call matches only if the receiver, the method full name or the call's own text matches it
    * @param excludePattern
    *   when set, the call is skipped if any of those matches it. A name alone is often ambiguous across a language's
    *   idioms — Ruby's `params.require(:field)` is Strong Parameters, not a file include — and a positive pattern
    *   cannot express "every `require` except that one".
    */
  final case class CallRule(
    category: String,
    what: String,
    names: Set[String],
    codePattern: Option[Regex] = None,
    excludePattern: Option[Regex] = None,
    args: Option[Int] = None
  ) extends Rule
  final case class IdentifierRule(category: String, what: String, names: Set[String]) extends Rule

  /** field accesses such as `msg.sender`, `request.GET`, `req.body` */
  final case class MemberRule(category: String, what: String, receivers: Set[String], members: Set[String]) extends Rule

  /** parameters of entry points whose type matches (axum `Query<..>`, Spring `@RequestParam`) */
  final case class ParameterRule(category: String, what: String, typePattern: Regex) extends Rule

  /** calls whose source text matches, for reads such as `$_GET["id"]` that are an index access rather than a name. The
    * read expression, not the bare identifier, is what carries the value onward, so it is the usable source.
    */
  final case class CodeRule(category: String, what: String, pattern: Regex) extends Rule

  /** An argument that the call writes into, rather than a value it returns.
    *
    * C reads through out-parameters: `recv(sock, buf, len, 0)` returns a count and puts the data in `buf`. Tagging the
    * call marks the count, which is not where the input is, so the flow starts nowhere. This tags the argument. `index`
    * is 1-based, 0 being the receiver, the same convention as everywhere else here.
    */
  final case class ArgumentRule(category: String, what: String, names: Set[String], index: Int) extends Rule

  final case class LanguageRules(languages: Set[String], prefix: String, sources: List[Rule], sinks: List[Rule])

  private def r(p: String): Regex = p.r

  val php: LanguageRules = LanguageRules(
    Set("PHP"),
    "php",
    sources = List(
      IdentifierRule("request", "superglobal", Set("_GET", "_POST", "_REQUEST", "_COOKIE", "_FILES", "_SERVER")),
      // `$_GET["id"]`: the index access is the node the value flows out of
      CodeRule("request", "superglobal", r("""^\$_(GET|POST|REQUEST|COOKIE|FILES|SERVER)\[""")),
      MemberRule(
        "request",
        "laravel-request",
        Set("request", "$request"),
        Set("input", "get", "post", "query", "all", "json", "cookie", "header", "file")
      ),
      CallRule("request", "filter_input", Set("filter_input", "getenv"))
    ),
    sinks = List(
      CallRule(
        "sql",
        "query",
        Set(
          "mysqli_query",
          "mysql_query",
          "pg_query",
          "sqlite_query",
          "mysqli_multi_query",
          "mysqli_real_query",
          "pg_send_query",
          "query",
          "exec",
          "execute",
          "prepare",
          "select",
          "whereRaw",
          "selectRaw",
          "orderByRaw",
          "statement",
          "raw"
        )
      ),
      CallRule(
        "command",
        "shell",
        Set("system", "shell_exec", "passthru", "popen", "proc_open", "pcntl_exec", "escapeshellcmd")
      ),
      CallRule(
        "code",
        "eval",
        Set("eval", "assert", "create_function", "call_user_func", "call_user_func_array", "preg_replace")
      ),
      CallRule(
        "file",
        "filesystem",
        Set(
          "file_get_contents",
          "file_put_contents",
          "fopen",
          "readfile",
          "include",
          "require",
          "include_once",
          "require_once",
          "unlink",
          "move_uploaded_file"
        )
      ),
      CallRule("deserialize", "unserialize", Set("unserialize")),
      CallRule("ssrf", "curl", Set("curl_setopt", "curl_exec", "fsockopen")),
      CallRule("xss", "output", Set("echo", "print", "printf", "header"))
    )
  )

  val python: LanguageRules = LanguageRules(
    Set("PYTHONSRC", "PYTHON"),
    "python",
    sources = List(
      // An archive's own member names are attacker-controlled when the archive is: `../../etc/cron.d`
      // as a tar entry is Zip Slip, and the path it builds is the bug. Narrow on purpose -- these are
      // the tarfile/zipfile APIs and nothing else, so it cannot flood the way "any file read" would.
      CallRule("input", "archive", Set("namelist", "infolist", "getmembers", "getnames", "entries")),
      MemberRule("input", "archive-member", Set("member", "entry", "info", "zi", "ti"), Set("name", "filename")),
      MemberRule(
        "request",
        "request",
        Set("request", "self.request"),
        Set(
          "GET",
          "POST",
          "FILES",
          "COOKIES",
          "META",
          "body",
          "data",
          "args",
          "form",
          "json",
          "values",
          "cookies",
          "headers",
          "files",
          "query_params",
          "path"
        )
      ),
      CallRule("request", "input", Set("input", "raw_input", "getenv"))
    ),
    sinks = List(
      CallRule("sql", "execute", Set("execute", "executemany", "executescript", "raw", "extra", "RawSQL", "text")),
      CallRule(
        "command",
        "subprocess",
        Set(
          "system",
          "popen",
          "spawn",
          "spawnl",
          "execl",
          "execv",
          "execvp",
          "Popen",
          "call",
          "check_call",
          "check_output",
          "run",
          "getoutput",
          "getstatusoutput"
        ),
        Some(r("(?s)^(os|subprocess|commands)\\."))
      ),
      CallRule("code", "eval", Set("eval", "exec", "compile", "__import__", "import_module")),
      CallRule("file", "open", Set("open", "remove", "unlink", "rmtree", "send_file", "send_from_directory")),
      // The write side of a path, which is what Zip Slip actually reaches: an archive member name
      // decides where a file lands. Without these the source was tagged and had nowhere to flow to.
      CallRule(
        "file",
        "write-path",
        Set(
          "copyfile",
          "copy",
          "copy2",
          "copytree",
          "move",
          "rename",
          "replace",
          "makedirs",
          "mkdir",
          "extract",
          "extractall",
          "write_bytes",
          "write_text"
        )
      ),
      CallRule(
        "deserialize",
        "pickle",
        Set("loads", "load", "unsafe_load", "full_load"),
        Some(r("(?s)^(pickle|cPickle|yaml|marshal|dill|jsonpickle)\\."))
      ),
      CallRule(
        "ssrf",
        "requests",
        Set("get", "post", "put", "delete", "head", "request", "urlopen"),
        Some(r("(?s)^(requests|urllib|urllib2|httpx|http\\.client|urllib\\.request)\\."))
      ),
      CallRule("xss", "template", Set("render_template_string", "mark_safe", "HttpResponse", "format_html", "Markup")),
      CallRule("redirect", "redirect", Set("redirect", "HttpResponseRedirect"))
    )
  )

  val ruby: LanguageRules = LanguageRules(
    Set("RUBYSRC", "RUBY"),
    "ruby",
    sources = List(
      IdentifierRule("request", "params", Set("params", "cookies", "request", "session")),
      // rubysrc2cpg lowers the implicit receiver: `params[:id]` is `self.params[:id]`
      MemberRule(
        "request",
        "params",
        Set("self"),
        Set("params", "cookies", "request", "session", "query_parameters", "request_parameters")
      ),
      CallRule(
        "request",
        "params",
        Set("params", "cookies", "request", "query_parameters", "request_parameters", "path_parameters")
      )
    ),
    sinks = List(
      CallRule(
        "sql",
        "query",
        Set(
          "find_by_sql",
          "execute",
          "exec_query",
          "select_all",
          "where",
          "order",
          "pluck",
          "group",
          "having",
          "joins",
          "update_all",
          "delete_all",
          "connection"
        )
      ),
      CallRule(
        "command",
        "shell",
        Set("system", "spawn", "exec", "popen", "popen3", "capture2", "capture3", "`", "<operator>.backtick")
      ),
      CallRule(
        "code",
        "eval",
        Set(
          "eval",
          "instance_eval",
          "class_eval",
          "module_eval",
          "send",
          "public_send",
          "__send__",
          "constantize",
          "safe_constantize",
          "const_get",
          "instance_variable_set"
        )
      ),
      CallRule(
        "file",
        "filesystem",
        Set("open", "read", "write", "readlines", "send_file", "render_to_string", "load", "require"),
        // `params.require(:field)` is Rails Strong Parameters and `Marshal.load`/`YAML.load` are covered by the
        // deserialize rule below. Neither is a file read, and `params.require` alone accounted for every false
        // positive this rule produced on railsgoat.
        excludePattern = Some(r("(?s)(params|parameters|Marshal|YAML|Psych|Oj|JSON)[.)]"))
      ),
      CallRule(
        "deserialize",
        "marshal",
        Set("load", "unsafe_load", "restore"),
        Some(r("(?s)^(Marshal|YAML|Psych|Oj|JSON)\\."))
      ),
      CallRule("redirect", "redirect_to", Set("redirect_to")),
      CallRule("xss", "render", Set("raw", "html_safe", "render_to_string"), Some(r("(?s)(inline|html_safe|raw)")))
    )
  )

  val javascript: LanguageRules = LanguageRules(
    Set("JSSRC", "JAVASCRIPT"),
    "javascript",
    sources = List(
      MemberRule(
        "request",
        "req",
        Set("req", "request", "ctx.request", "event"),
        Set(
          "body",
          "query",
          "params",
          "headers",
          "cookies",
          "url",
          "path",
          "files",
          "queryStringParameters",
          "pathParameters"
        )
      ),
      MemberRule(
        "request",
        "location",
        Set("window.location", "location", "document"),
        Set("search", "hash", "href", "cookie", "referrer")
      ),
      // Browser-side JavaScript has no `req`. Its untrusted input is whatever the DOM already holds,
      // which the page got from the server or from another origin. These are the canonical DOM XSS
      // sources, and without them a single-page app has no flow start at all: measured on zulip, the
      // whole frontend produced 103 sources, 1069 sinks and zero findings.
      CallRule("dom", "read", Set("getAttribute", "getAttributeNS", "getNamedItem")),
      // jQuery's accessors are getters only when called without a value: `.val()` reads, `.val("")`
      // writes. Tagging the setters as sources was worth 179 of 451 findings on zulip's frontend and
      // not one of them was input, which is why `args` exists on CallRule at all.
      CallRule("dom", "jquery-get", Set("text", "val", "html"), Some(r("(?s)(\\$\\(|jQuery\\()")), args = Some(0)),
      CallRule("dom", "jquery-get", Set("attr", "data", "prop"), Some(r("(?s)(\\$\\(|jQuery\\()")), args = Some(1)),
      MemberRule(
        "dom",
        "property",
        Set("element", "el", "node", "target", "this"),
        Set("value", "textContent", "innerHTML", "innerText", "dataset")
      ),
      MemberRule("dom", "message", Set("event", "e", "msg"), Set("data", "origin")),
      CallRule("dom", "storage", Set("getItem"), Some(r("(?s)(localStorage|sessionStorage)")))
    ),
    sinks = List(
      CallRule(
        "command",
        "child_process",
        Set("exec", "execSync", "spawn", "spawnSync", "execFile", "execFileSync", "fork")
      ),
      CallRule(
        "code",
        "eval",
        Set(
          "eval",
          "Function",
          "setTimeout",
          "setInterval",
          "vm.runInNewContext",
          "runInThisContext",
          "runInNewContext"
        )
      ),
      CallRule(
        "sql",
        "query",
        Set(
          "query",
          "execute",
          "raw",
          "find",
          "findOne",
          "findOneAndUpdate",
          "updateOne",
          "updateMany",
          "deleteOne",
          "deleteMany",
          "aggregate",
          "$where"
        )
      ),
      CallRule(
        "file",
        "fs",
        Set(
          "readFile",
          "readFileSync",
          "writeFile",
          "writeFileSync",
          "createReadStream",
          "createWriteStream",
          "unlink",
          "unlinkSync",
          "readdir",
          "sendFile",
          "download"
        )
      ),
      CallRule(
        "xss",
        "html",
        Set("send", "write", "end", "innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "html", "render")
      ),
      CallRule(
        "ssrf",
        "http",
        Set("fetch", "get", "post", "request", "axios"),
        Some(r("(?s)^(http|https|axios|fetch|request|got|superagent)\\b"))
      ),
      CallRule("redirect", "redirect", Set("redirect")),
      CallRule(
        "deserialize",
        "deserialize",
        Set("unserialize", "deserialize", "parse"),
        Some(r("(?s)^(node-serialize|serialize|js-yaml|yaml)\\b"))
      )
    )
  )

  // Spring, JAX-RS, the servlet API and the JDK sinks are JVM-wide, so these cover Kotlin too
  val java: LanguageRules = LanguageRules(
    Set("JAVASRC", "JAVA", "KOTLIN"),
    "java",
    sources = List(
      CallRule(
        "request",
        "servlet",
        Set(
          "getParameter",
          "getParameterValues",
          "getParameterMap",
          // the names are attacker-chosen too, and a handler that looks a parameter up by iterating
          // them carries the taint in the name rather than the value
          "getParameterNames",
          "getHeaderNames",
          "getAttributeNames",
          "getHeader",
          "getHeaders",
          "getCookies",
          "getQueryString",
          "getInputStream",
          "getReader",
          "getRequestURI",
          "getRequestURL",
          "getPathInfo",
          "getAttribute",
          "getPart",
          "getParts"
        )
      ),
      ParameterRule(
        "request",
        "spring-binding",
        r("(?s).*(RequestParam|PathVariable|RequestBody|RequestHeader|CookieValue|ModelAttribute|MatrixVariable).*")
      ),
      // Ktor: `call.receive<T>()`, `call.parameters["id"]`, `call.request.headers`
      CallRule(
        "request",
        "ktor",
        Set("receive", "receiveText", "receiveParameters", "receiveMultipart", "receiveStream", "receiveNullable")
      ),
      MemberRule(
        "request",
        "ktor",
        Set("call", "call.request"),
        Set("parameters", "queryParameters", "headers", "cookies", "request")
      )
    ),
    sinks = List(
      CallRule(
        "sql",
        "jdbc",
        Set(
          "executeQuery",
          "executeUpdate",
          "execute",
          "addBatch",
          "prepareStatement",
          "createQuery",
          "createNativeQuery",
          "createSQLQuery",
          "nativeQuery",
          "query",
          "queryForObject",
          "queryForList",
          "queryForRowSet",
          "queryForMap",
          "queryForStream",
          "batchUpdate",
          "update"
        )
      ),
      // A trust-boundary violation: user input written into the session, where later code reads it
      // back believing it to be server-controlled.
      CallRule("trust", "session", Set("setAttribute", "putValue"), Some(r("(?s)(ession|equest)"))),
      CallRule(
        "xpath",
        "evaluate",
        Set("evaluate", "compile", "selectNodes", "selectSingleNode"),
        Some(r("(?s)(XPath|xpath|Node)"))
      ),
      CallRule("command", "runtime", Set("exec", "start"), Some(r("(?s)(Runtime|ProcessBuilder|getRuntime)"))),
      CallRule("code", "reflection", Set("forName", "loadClass", "invoke", "eval", "newInstance", "defineClass")),
      CallRule(
        "file",
        "file",
        Set(
          "<init>",
          "newInputStream",
          "newOutputStream",
          "readAllBytes",
          "readString",
          "write",
          "delete",
          "createTempFile",
          "transferTo",
          "getResourceAsStream"
        ),
        // anchored on the declaring class, so that a `FileTemplateResolver` is not mistaken for a file write
        Some(
          r(
            """(?s)(^|\.)(File|Files|Paths|Path|FileInputStream|FileOutputStream|FileReader|FileWriter|RandomAccessFile)\."""
          )
        )
      ),
      CallRule(
        "deserialize",
        "readObject",
        Set("readObject", "readUnshared", "fromXML", "readValue", "unmarshal", "deserialize")
      ),
      CallRule(
        "xss",
        "response",
        Set("println", "print", "write", "append", "sendError"),
        Some(r("(?s)(getWriter|getOutputStream|response|out\\.)"))
      ),
      CallRule(
        "ssrf",
        "url",
        Set(
          "openConnection",
          "openStream",
          "connect",
          "execute",
          "exchange",
          "getForObject",
          "getForEntity",
          "postForObject",
          "newCall"
        ),
        Some(r("(?s)(URL|HttpClient|RestTemplate|WebClient|OkHttp|HttpURLConnection)"))
      ),
      CallRule(
        "xxe",
        "xml",
        Set("parse", "newDocumentBuilder", "newSAXParser", "createXMLStreamReader", "unmarshal"),
        Some(
          r("(?s)(DocumentBuilder|SAXParser|XMLInputFactory|XMLReader|Unmarshaller|TransformerFactory|SchemaFactory)")
        )
      ),
      CallRule("redirect", "sendRedirect", Set("sendRedirect", "setHeader", "addHeader")),
      CallRule("ldap", "search", Set("search"), Some(r("(?s)(DirContext|LdapTemplate|InitialDirContext)"))),
      // Kotlin: Exposed and the Ktor response side
      CallRule(
        "sql",
        "exposed",
        Set("exec", "selectAll", "select", "insert", "update", "deleteWhere"),
        Some(r("(?s)(exposed|Transaction|Database)"))
      ),
      CallRule("xss", "ktor", Set("respondText", "respondBytes", "respond", "respondRedirect"))
    )
  )

  val csharp: LanguageRules = LanguageRules(
    Set("CSHARPSRC", "CSHARP"),
    "csharp",
    sources = List(
      MemberRule(
        "request",
        "Request",
        Set("Request", "HttpContext.Request", "context.Request"),
        Set(
          "QueryString",
          "Form",
          "Params",
          "Cookies",
          "Headers",
          "Body",
          "Query",
          "RouteValues",
          "Files",
          "InputStream",
          "RawUrl",
          "Url"
        )
      ),
      ParameterRule("request", "binding", r("(?s).*(FromBody|FromQuery|FromRoute|FromForm|FromHeader).*"))
    ),
    sinks = List(
      CallRule(
        "sql",
        "ado",
        Set(
          "ExecuteNonQuery",
          "ExecuteReader",
          "ExecuteScalar",
          "ExecuteReaderAsync",
          "ExecuteNonQueryAsync",
          "SqlQuery",
          "FromSqlRaw",
          "ExecuteSqlRaw",
          "ExecuteSqlCommand",
          "Fill",
          "<init>"
        ),
        Some(
          r(
            "(?s)(SqlCommand|SqliteCommand|MySqlCommand|OleDbCommand|OracleCommand|NpgsqlCommand|DataAdapter|ExecuteSql|FromSql)"
          )
        )
      ),
      CallRule("command", "process", Set("Start"), Some(r("(?s)Process"))),
      CallRule(
        "code",
        "reflection",
        Set("Invoke", "InvokeMember", "CompileAssemblyFromSource", "Eval", "Load", "LoadFrom"),
        Some(r("(?s)(Assembly|Type|CodeDom|DataBinder|Activator)"))
      ),
      CallRule(
        "file",
        "file",
        Set(
          "ReadAllText",
          "ReadAllBytes",
          "WriteAllText",
          "WriteAllBytes",
          "Open",
          "OpenRead",
          "OpenWrite",
          "Delete",
          "Exists",
          "SaveAs",
          "MapPath",
          "TransmitFile",
          "WriteFile"
        ),
        Some(r("(?s)(File|Directory|Path|Server|Response|PostedFile)"))
      ),
      CallRule(
        "deserialize",
        "deserialize",
        Set("Deserialize", "DeserializeObject", "ReadObject", "Unserialize"),
        Some(
          r(
            "(?s)(BinaryFormatter|JavaScriptSerializer|JsonConvert|XmlSerializer|DataContract|SoapFormatter|LosFormatter|ObjectStateFormatter|NetDataContract)"
          )
        )
      ),
      CallRule(
        "xss",
        "response",
        Set("Write", "WriteAsync", "Raw", "Html"),
        Some(r("(?s)(Response|Html|Literal|InnerHtml)"))
      ),
      CallRule(
        "ssrf",
        "http",
        Set(
          "GetAsync",
          "PostAsync",
          "SendAsync",
          "DownloadString",
          "DownloadFile",
          "GetStringAsync",
          "Create",
          "GetResponse"
        ),
        Some(r("(?s)(HttpClient|WebClient|WebRequest|HttpWebRequest|RestClient)"))
      ),
      CallRule("redirect", "Redirect", Set("Redirect", "RedirectPermanent", "LocalRedirect")),
      CallRule("ldap", "ldap", Set("FindAll", "FindOne"), Some(r("(?s)DirectorySearcher")))
    )
  )

  val go: LanguageRules = LanguageRules(
    Set("GOLANG"),
    "go",
    sources = List(
      CallRule(
        "request",
        "net/http",
        Set(
          "FormValue",
          "PostFormValue",
          "Query",
          "Param",
          "PostForm",
          "GetQuery",
          "GetPostForm",
          "DefaultQuery",
          "ShouldBind",
          "ShouldBindJSON",
          "BindJSON",
          "Bind",
          "Cookie",
          "FormFile",
          "ParseForm",
          "ParseMultipartForm",
          "Vars"
        )
      ),
      MemberRule(
        "request",
        "request",
        Set("r", "req", "request", "c.Request", "ctx.Request"),
        Set("Body", "URL", "Header", "Form", "PostForm", "RequestURI", "MultipartForm")
      )
    ),
    sinks = List(
      CallRule(
        "sql",
        "database/sql",
        Set(
          "Query",
          "QueryRow",
          "Exec",
          "QueryContext",
          "ExecContext",
          "QueryRowContext",
          "Raw",
          "Where",
          "Order",
          "Select",
          "Prepare"
        ),
        // `r.URL.Query()` reads request parameters and `r.Form`/`r.PostForm` are the parsed body: all of them are
        // sources, and none is a database call. `Query` is the collision that matters, since every Go web handler
        // has one.
        excludePattern = Some(r("(?s)(\\.URL|\\.Form|\\.PostForm|url\\.Values|r\\.Header)"))
      ),
      CallRule(
        "command",
        "os/exec",
        Set("Command", "CommandContext", "StartProcess", "Run", "Output", "CombinedOutput")
      ),
      CallRule(
        "file",
        "os",
        Set(
          "Open",
          "OpenFile",
          "ReadFile",
          "WriteFile",
          "Create",
          "Remove",
          "RemoveAll",
          "ReadDir",
          "ServeFile",
          "Mkdir"
        ),
        Some(r("(?s)^(os|ioutil|io|filepath|http)\\."))
      ),
      CallRule(
        "ssrf",
        "net/http",
        Set("Get", "Post", "Head", "Do", "NewRequest", "Dial", "DialContext"),
        Some(r("(?s)^(http|client|net|url)\\."))
      ),
      CallRule(
        "xss",
        "template",
        Set("HTML", "JS", "URL", "Fprintf", "Fprint", "Fprintln", "Write", "WriteString", "Execute"),
        Some(r("(?s)^(template|w|fmt|io)\\."))
      ),
      CallRule("deserialize", "gob", Set("Decode", "Unmarshal"), Some(r("(?s)^(gob|yaml|xml)\\."))),
      CallRule("redirect", "Redirect", Set("Redirect"))
    )
  )

  val rust: LanguageRules = LanguageRules(
    Set("RUST"),
    "rust",
    sources = List(
      // axum / actix extractors: `Query<T>`, `Path<T>`, `Json<T>`, `Form<T>` in any module path
      ParameterRule(
        "request",
        "extractor",
        r("(?s).*\b(Query|Path|Json|Form|Multipart|RawQuery|Payload|Bytes|TypedHeader)<.*")
      ),
      ParameterRule("request", "extractor", r("(?s).*(axum::extract|actix_web::web)::.*"))
    ),
    sinks = List(
      CallRule(
        "command",
        "process",
        Set("new", "arg", "args", "spawn", "output", "status"),
        Some(r("(?s)(Command|process::)"))
      ),
      CallRule(
        "sql",
        "sqlx",
        Set("query", "query_as", "execute", "fetch_one", "fetch_all", "fetch_optional", "raw_sql", "prepare", "sql"),
        Some(r("(?s)(sqlx|diesel|sea_orm|rusqlite|postgres|mysql|conn|pool|client)"))
      ),
      CallRule(
        "file",
        "fs",
        Set(
          "read",
          "read_to_string",
          "write",
          "open",
          "create",
          "remove_file",
          "remove_dir_all",
          "read_dir",
          "File::open",
          "File::create"
        ),
        Some(r("(?s)(fs::|File::|tokio::fs|std::fs)"))
      ),
      CallRule(
        "ssrf",
        "reqwest",
        Set("get", "post", "send", "request", "connect"),
        Some(r("(?s)(reqwest|hyper|ureq|Client|TcpStream)"))
      ),
      CallRule(
        "code",
        "unsafe",
        Set("from_raw_parts", "from_raw_parts_mut", "transmute", "from_utf8_unchecked", "get_unchecked", "set_len")
      ),
      CallRule(
        "deserialize",
        "serde",
        Set("from_str", "from_slice", "from_reader", "deserialize"),
        Some(r("(?s)(serde_json|serde_yaml|bincode|rmp_serde|toml|ron)"))
      )
    )
  )

  /** C and C++, as c2cpg names them. Joern calls this its most mature frontend, and the memory-safety sinks are the
    * oldest and best-understood set in the business, so they are matched by plain name rather than by pattern.
    *
    * There is no framework to model: a C program's attacker input arrives through `argv`, the environment, a file
    * descriptor or a socket, and those are library calls. `main` is the entry point, and so is a libFuzzer harness,
    * which is how most modern C fuzzing targets are reached.
    */
  val c: LanguageRules = LanguageRules(
    Set("NEWC", "C"),
    "c",
    sources = List(
      // argv and envp of main, and of a libFuzzer harness's data buffer
      ParameterRule("input", "argv", r("(?s).*char\\s*\\*\\s*\\*.*|.*char\\s*\\*.*\\[\\].*")),
      CallRule("input", "environment", Set("getenv", "secure_getenv", "getenv_s")),
      CallRule("input", "stdin", Set("gets", "fgets", "getline", "getdelim", "scanf", "fscanf", "sscanf", "vscanf")),
      CallRule("input", "file", Set("fread", "read", "pread", "readv", "readlink", "fgetc", "getc")),
      CallRule("input", "network", Set("recv", "recvfrom", "recvmsg", "accept", "accept4")),
      // the same calls again, this time tagging the buffer they fill. `recv` returns a byte count; the bytes
      // themselves land in argument 2, and tagging only the call marks the count.
      ArgumentRule("input", "out-parameter", Set("recv", "recvfrom", "read", "pread", "fread"), 2),
      ArgumentRule("input", "out-parameter", Set("gets", "fgets", "getline", "readlink"), 1),
      ArgumentRule("input", "out-parameter", Set("scanf"), 2),
      ArgumentRule("input", "out-parameter", Set("fscanf", "sscanf"), 3)
    ),
    sinks = List(
      // the classic unbounded copies: the destination has no length, so the source's length decides
      CallRule(
        "buffer",
        "unbounded-copy",
        Set("strcpy", "stpcpy", "strcat", "wcscpy", "wcscat", "sprintf", "vsprintf", "gets")
      ),
      // bounded copies are still sinks: the bound is an argument, and a tainted bound is the bug
      CallRule(
        "buffer",
        "bounded-copy",
        Set("memcpy", "memmove", "strncpy", "strncat", "snprintf", "vsnprintf", "bcopy", "wmemcpy")
      ),
      CallRule("buffer", "stack-allocation", Set("alloca", "_alloca")),
      CallRule("memory", "allocation", Set("malloc", "calloc", "realloc", "reallocarray", "valloc")),
      CallRule(
        "command",
        "exec",
        Set("system", "popen", "execl", "execlp", "execle", "execv", "execvp", "execvpe", "execve", "posix_spawn")
      ),
      // a tainted format string is a write primitive, not only an information leak
      CallRule("format", "format-string", Set("printf", "fprintf", "dprintf", "vprintf", "vfprintf", "syslog")),
      CallRule("file", "path", Set("fopen", "freopen", "open", "openat", "unlink", "remove", "rename", "chmod")),
      CallRule("code", "dynamic-load", Set("dlopen", "dlsym", "LoadLibrary", "LoadLibraryA", "LoadLibraryW")),
      CallRule("sql", "query", Set("sqlite3_exec", "sqlite3_prepare", "sqlite3_prepare_v2", "mysql_query", "PQexec"))
    )
  )

  /** Swift, as swiftsrc2cpg names it. Two very different programs are written in this language, and the rules cover
    * both: a server built on Vapor, where the input is an HTTP request, and an app, where it arrives through a URL the
    * system hands over, a deep link, or data read off disk or the network.
    */
  val swift: LanguageRules = LanguageRules(
    Set("SWIFTSRC", "SWIFT"),
    "swift",
    sources = List(
      // Vapor: `req.query`, `req.content`, `req.parameters`, `req.headers`, `req.body`
      MemberRule(
        "request",
        "vapor",
        Set("req", "request"),
        Set("query", "content", "parameters", "headers", "body", "url", "cookies")
      ),
      CallRule("request", "vapor-decode", Set("decode", "get"), Some(r("(?s)(req|request)\\.(content|query)"))),
      // app side: a URL handed to the app, and anything read from outside the process
      CallRule("input", "url", Set("URLComponents", "queryItems", "absoluteString", "pathComponents")),
      CallRule("input", "io", Set("contentsOf", "contentsOfFile", "dataTaskWithURL", "data")),
      MemberRule("input", "user-defaults", Set("UserDefaults", "defaults"), Set("standard", "string", "object"))
    ),
    sinks = List(
      CallRule("sql", "query", Set("raw", "sql", "query", "execute"), Some(r("(?s)(SQL|Database|db|conn)"))),
      CallRule("command", "process", Set("launch", "run", "launchedProcess"), Some(r("(?s)Process"))),
      CallRule("code", "eval", Set("NSExpression", "expressionWithFormat", "evaluateJavaScript")),
      CallRule(
        "file",
        "filesystem",
        Set("write", "removeItem", "contentsOfFile", "createFile", "copyItem", "moveItem")
      ),
      CallRule("ssrf", "url-request", Set("URLRequest", "dataTask", "downloadTask", "uploadTask")),
      CallRule("xss", "webview", Set("loadHTMLString", "evaluateJavaScript", "load")),
      // a format string built from input is the Swift spelling of the same old bug
      CallRule("format", "format-string", Set("String", "NSString"), Some(r("(?s)format:"))),
      CallRule(
        "deserialize",
        "unarchive",
        Set("unarchiveObject", "unarchiveTopLevelObjectWithData", "NSKeyedUnarchiver")
      )
    )
  )

  val solidity: LanguageRules = LanguageRules(
    Set("SOLIDITY"),
    "solidity",
    sources = List(
      MemberRule("transaction", "msg", Set("msg"), Set("sender", "value", "data", "sig")),
      MemberRule("transaction", "tx", Set("tx"), Set("origin", "gasprice")),
      MemberRule(
        "block",
        "block",
        Set("block"),
        Set("timestamp", "number", "coinbase", "difficulty", "prevrandao", "basefee", "blockhash")
      ),
      CallRule("input", "calldata", Set("decode"), Some(r("(?s)<builtin>\\.abi\\.decode"))),
      CallRule("input", "calldata", Set("calldataload"), Some(r("(?s)<yul>\\.")))
    ),
    sinks = List(
      // value transfer and arbitrary external calls, as solidity2cpg lowers them
      CallRule(
        "call",
        "external-call",
        Set("call", "delegatecall", "staticcall", "send", "transfer"),
        Some(r("(?s)<builtin>\\.address\\."))
      ),
      // the same instructions written in assembly; `<yul>.` keeps this from re-tagging the calls above
      CallRule(
        "call",
        "yul",
        Set("call", "delegatecall", "callcode", "staticcall", "create", "create2"),
        Some(r("(?s)<yul>\\."))
      ),
      // a raw storage write bypasses every check the compiler would have emitted
      CallRule("storage", "yul-sstore", Set("sstore"), Some(r("(?s)<yul>\\."))),
      CallRule("selfdestruct", "selfdestruct", Set("selfdestruct", "suicide")),
      CallRule("ether", "value", Set("<init>"), Some(r("(?s)new .*\\{value")))
    )
  )

  val all: List[LanguageRules] =
    List(php, python, ruby, javascript, java, csharp, go, rust, c, swift, solidity)

  def rulesFor(cpg: Cpg): Option[LanguageRules] = {
    val language = ModelSupport.language(cpg)
    all.find(_.languages.contains(language))
  }
}

class SourceSinkTagPass(cpg: Cpg) extends CpgPass(cpg) {
  import SourcesAndSinks.*

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    rulesFor(cpg).foreach { rules =>
      def tag(node: CfgNode, name: String, rule: Rule): Unit = {
        val t = NewTag().name(name).value(s"${rules.prefix}:${rule.category}:${rule.what}")
        diffGraph.addNode(t)
        diffGraph.addEdge(node, t, EdgeTypes.TAGGED_BY)
      }
      val calls       = cpg.call.l
      val identifiers = cpg.identifier.l
      val fieldAccess = calls.filter(_.name == "<operator>.fieldAccess")
      val parameters  = cpg.method.filterNot(_.isExternal).parameter.l

      def applyRule(rule: Rule, tagName: String): Unit = rule match {
        case CallRule(_, _, names, pattern, exclude, args) =>
          calls
            .filter { c =>
              names.contains(c.name) &&
              pattern.forall(p => matchCandidates(c).exists(p.findFirstIn(_).isDefined)) &&
              !exclude.exists(p => matchCandidates(c).exists(p.findFirstIn(_).isDefined)) &&
              args.forall(_ == c.argument.count(_.argumentIndex > 0))
            }
            .foreach(tag(_, tagName, rule))
        case IdentifierRule(_, _, names) =>
          identifiers.filter(i => names.contains(i.name)).foreach(tag(_, tagName, rule))
        case MemberRule(_, _, receivers, members) =>
          fieldAccess
            .filter { access =>
              val parts = access.code.split("\\.")
              parts.length >= 2 && members.contains(parts.last) && receivers.contains(parts.dropRight(1).mkString("."))
            }
            .foreach(tag(_, tagName, rule))
        case CodeRule(_, _, pattern) =>
          calls.filter(c => pattern.findFirstIn(c.code).isDefined).foreach(tag(_, tagName, rule))
        case ArgumentRule(_, _, names, index) =>
          calls
            .filter(c => names.contains(c.name))
            .flatMap(_.argument.find(_.argumentIndex == index))
            .foreach(tag(_, tagName, rule))
        case ParameterRule(_, _, typePattern) =>
          parameters
            .filter(p => typePattern.matches(p.typeFullName) || typePattern.matches(p.code))
            .foreach(tag(_, tagName, rule))
      }
      rules.sources.foreach(applyRule(_, SourceTag))
      rules.sinks.foreach(applyRule(_, SinkTag))
    }
  }

  /** What a code pattern is matched against: the receiver's code (with a trailing dot, so `^os\\.` works), the method
    * full name and the call's own code.
    */
  private def matchCandidates(call: Call): List[String] = {
    val receiver = call.argument.find(_.argumentIndex == 0).map(_.code + ".").toList
    // `<builtin>.address.call` and `<yul>.sstore` are how solidity2cpg names its lowerings, so keep them
    val owner = Option(call.methodFullName).toList
    receiver ++ owner ++ List(call.code)
  }
}
