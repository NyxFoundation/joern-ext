package io.nyxfoundation.joernext.overlays

import io.joern.x2cpg.Defines
import io.shiftleft.codepropertygraph.generated.{Cpg, EdgeTypes, Properties, PropertyNames}
import io.shiftleft.codepropertygraph.generated.nodes.{Call, Identifier, Method, NewTag}
import io.shiftleft.passes.CpgPass
import io.shiftleft.semanticcpg.language.*
import io.shiftleft.semanticcpg.layers.{LayerCreator, LayerCreatorContext, LayerCreatorOptions}

/** Links calls the frontend could not resolve (`<unknownFullName>`, `<unresolvedNamespace>`, ...) to the one method of
  * the project that has the same name and a compatible parameter count, when there is exactly one.
  *
  * Dynamic languages leave most calls on values unresolved; in a single project a name such as `getUserById` is almost
  * always unique and the link is right. Generic names are not safe to link, so a name is skipped when the project
  * declares it more than once, when a built-in or library stub also declares it, or when it is one of the well-known
  * framework verbs. Every link is tagged `CALL_LINKED_BY_NAME`, so consumers can tell it apart from a frontend
  * resolution and queries can exclude it.
  */
object NameBasedCallLinker {
  val Tag = "CALL_LINKED_BY_NAME"

  /** Links made from the declared type of the receiver (`x.f()` with `x: T` and `T.f` in the project). */
  val ReceiverTag = "CALL_LINKED_BY_RECEIVER_TYPE"

  /** Names that occur in every framework and would link to arbitrary project methods. */
  val GenericNames: Set[String] = Set(
    "get",
    "post",
    "put",
    "delete",
    "patch",
    "render",
    "redirect",
    "send",
    "json",
    "write",
    "read",
    "run",
    "call",
    "apply",
    "init",
    "initialize",
    "new",
    "create",
    "update",
    "destroy",
    "index",
    "show",
    "save",
    "find",
    "each",
    "map",
    "filter",
    "then",
    "catch",
    "next",
    "add",
    "remove",
    "set",
    "toString",
    "equals",
    "hashCode",
    "length",
    "size",
    "push",
    "pop",
    "format",
    "parse",
    "load",
    "open",
    "close",
    "start",
    "stop",
    "execute",
    "query",
    "emit",
    "on",
    "off",
    "use",
    "listen",
    "connect",
    "handle",
    "process",
    "main",
    "test",
    "setup",
    "teardown",
    "configure",
    "require",
    "import",
    "print",
    "log",
    "debug",
    "info",
    "warn",
    "error"
  )

  def isUnresolved(call: Call): Boolean =
    !call.name.startsWith("<operator>") && (
      call.methodFullName == Defines.DynamicCallUnknownFullName ||
        call.methodFullName.contains(Defines.UnresolvedNamespace) ||
        call.methodFullName.contains(Defines.UnresolvedSignature)
    )

  /** A marker a frontend writes where a type should be.
    *
    * Every frontend has its own spelling -- `<unresolvedNamespace>.println`, `ANY.<init>`,
    * `<operator>.alloc.<init>.setPath`, `time.Now.<ReturnType>.<unknown>.Add` -- and new ones appear with every
    * frontend, so the test is on the shape rather than on a list: a type name does not contain angle brackets, and one
    * that does is the receiver EXPRESSION spliced in where the frontend could not name a type.
    */
  private val TypeMarker = "<[A-Za-z]".r

  /** The type that declares the called method, when the frontend resolved it and only failed to choose an overload.
    *
    * `javax.servlet.http.HttpServletRequest.getSession:<unresolvedSignature>(0)` is not an unresolved call. The
    * frontend named the declaring type exactly and gave up only on which `getSession` overload is meant. Linking it by
    * name replaces a correct answer with a project method that happens to share the name -- measured on the OWASP
    * Benchmark, that was 619 calls moved off `HttpServletRequest.getSession` onto a project `HibernateUtil.getSession`.
    * A call that names its type may therefore only be linked within that type, never by name.
    */
  /** The owner in `<owner><separator><name>`, with any signature cut off first.
    *
    * The separator is the language's: `.` for the JVM and Go, `::` for Rust, `:` for JavaScript, whose names use it
    * between every segment too. So the signature is found by its parentheses and the owner is whatever precedes the
    * name, rather than by assuming one shape -- `types.ts::program:ZodDate:_addCheck` has no signature at all, and
    * reading one off the first colon leaves `types.ts`.
    */
  /** `AboutSerializer.new(..)` -- the constant a constructor call names, when the source text still says so.
    *
    * `rubysrc2cpg` lowers `X.new(..)` to a temporary plus an `initialize` call, and the `<operator>.alloc` it writes in
    * between has no children and no type: the class survives only in the call's `code`. The frontend then resolves
    * every such call to `__core.Array.initialize`, which is right for an array literal and wrong for 305 constructor
    * calls in one subtree of discourse alone.
    *
    * Reading the constant back out of the source text is a syntactic recovery of what the lowering dropped, not a
    * guess: what it finds is then checked against the declarations, and used only if exactly one project type of that
    * name declares the constructor.
    */
  private val ConstructorCall = """^\s*([A-Z][A-Za-z0-9_]*(?:::[A-Z][A-Za-z0-9_]*)*)\.new\b""".r

  def constructedTypeName(call: Call): Option[String] =
    Option.when(call.name == "initialize")(call.code).flatMap(ConstructorCall.findFirstMatchIn).map { found =>
      found.group(1).split("::").last
    }

  def ownerOf(fullName: String, name: String): Option[String] = {
    val qualified =
      if (fullName.endsWith(")") && fullName.contains(':')) fullName.substring(0, fullName.lastIndexOf(':'))
      else fullName
    Option
      .when(name.nonEmpty && qualified.endsWith(name))(
        qualified.dropRight(name.length).reverse.dropWhile(c => c == '.' || c == ':').reverse
      )
      .filter(owner => owner.nonEmpty && owner != Defines.Any && TypeMarker.findFirstIn(owner).isEmpty)
  }

  def declaringType(call: Call): Option[String] = {
    ownerOf(call.methodFullName, call.name)
  }

  /** Calls whose callee the frontend invented: a method named on a type the project declares, which that type does not
    * have, left as a body-less external stub.
    *
    * Go reaches this constantly. A method promoted from an embedded struct is written `p.Data()`, and gosrc2cpg names
    * it after the receiver's own type -- `BitbucketProvider.Data` -- while the body lives on the embedded
    * `ProviderData`. The call links to the stub, so the body is never reached and data flowing through a promoted
    * method is invisible. The same happens to a dot-imported package: `. "github.com/onsi/gomega"` makes `Expect(x)`
    * read as a function of the importing package.
    *
    * Nothing in the CPG says these are unresolved: there is no marker, the name looks ordinary, and a resolution ratio
    * counts them as resolved. On oauth2-proxy it is 4984 calls -- 473 method calls and 4511 dot-imported functions --
    * against a reported `callsUnresolved` of 0. `bench/callgraph` is what made them visible.
    */
  def invented(cpg: Cpg): Iterator[Call] = {
    val projectTypes = cpg.typeDecl.filterNot(_.isExternal).fullName.toSet
    val bodiesByName = cpg.method.filterNot(_.isExternal).name.toSet
    cpg.call.filterNot(_.name.startsWith("<")).filter { call =>
      // A body of that name exists somewhere in the project: the call could have reached real code and did not.
      // Without this the count would include `BenchmarkTest00003.getClass`, where the real target is a JDK method
      // that has no body either -- named badly, but nothing lost.
      bodiesByName.contains(call.name) &&
      declaringType(call).exists(projectTypes.contains) &&
      cpg.method.fullNameExact(call.methodFullName).forall(_.isExternal)
    }
  }
}

class NameBasedCallLinkerPass(cpg: Cpg) extends CpgPass(cpg) {
  import NameBasedCallLinker.*

  override def run(diffGraph: DiffGraphBuilder): Unit = {
    val internal = cpg.method.filterNot(_.isExternal).filterNot(m => m.name.startsWith("<") || m.name.isEmpty).l
    // functions assigned to properties (`this.getUserById = (req, res) => ...`) are known by the property name
    val assigned = ModelSupport.functionsAssignedToProperties(cpg).view.mapValues(_.distinct).toMap
    val byName   = (internal.groupBy(_.name).toSeq ++ assigned.toSeq).groupMapReduce(_._1)(_._2)(_ ++ _)

    def compatible(call: Call, method: Method): Boolean = {
      val args   = call.argument.count(_.argumentIndex > 0)
      val params = method.parameter.size
      // `self`/`this` may or may not be an explicit parameter; variadic or defaulted parameters allow fewer args
      args == params || args + 1 == params || method.parameter.exists(_.isVariadic) ||
      (params > args && method.parameter.filter(_.index > args).forall(_.code.contains("=")))
    }

    // methods by declaring type (AST parent), with the inheritance chain by short name for the lookup
    // `jssrc2cpg` leaves AST_PARENT_FULL_NAME empty on every method, so a table keyed on it is empty for
    // JavaScript and TypeScript and the receiver's type can never decide anything. The method's own full name
    // names its owner just as well.
    val methodsByType = internal
      .flatMap { method =>
        val owner =
          if (method.astParentType == "TYPE_DECL" && !method.astParentFullName.startsWith("<"))
            Some(method.astParentFullName)
          else ownerOf(method.fullName, method.name)
        owner.map(_ -> method)
      }
      .groupMap(_._1)(_._2)
    val typeDecls  = cpg.typeDecl.filterNot(_.isExternal).l
    val typeByFull = typeDecls.map(t => t.fullName -> t).toMap
    val typeByName = typeDecls.groupBy(_.name)
    // The inheritance closure of a type does not change while the pass runs, and the same receiver types recur on
    // thousands of calls. Without this cache the closure is walked once per call site, which dominates the pass on a
    // CPG that contains a project's dependencies.
    val chainCache = scala.collection.mutable.HashMap.empty[String, List[String]]
    def chainUncached(fullName: String, seen: Set[String]): List[String] =
      if (seen.contains(fullName)) Nil
      else
        fullName :: typeByFull.get(fullName).toList.flatMap(_.inheritsFromTypeFullName.l).flatMap { parent =>
          val resolved =
            if (typeByFull.contains(parent)) List(parent)
            else typeByName.getOrElse(parent.split("[.:]").last.stripSuffix("<class>"), Nil).map(_.fullName)
          resolved.flatMap(chainUncached(_, seen + fullName))
        }
    def chain(fullName: String): List[String] =
      chainCache.getOrElseUpdate(fullName, chainUncached(fullName, Set.empty))
    def receiverTypes(call: Call): List[String] = call.argument.find(_.argumentIndex == 0).toList.flatMap { r =>
      val declared = Option(r.property(Properties.TypeFullName)).filter(t => t.nonEmpty && t != Defines.Any)
      val hints    = Option(r.property(Properties.DynamicTypeHintFullName)).toList.flatten
      // `ZodOptional.create(..)`: the receiver is not a value of a type, it is the type. The frontend gives the
      // identifier no type of its own -- there is none to give -- so the name identifies it. Every project type of
      // that name is a candidate, and declaring the method being called is what narrows them, which also tells a
      // class apart from an enum member sharing its name.
      val asType = Option
        .when(declared.isEmpty && hints.isEmpty)(r)
        .collect { case identifier: Identifier => identifier.name }
        .toList
        .flatMap(name => typeByName.getOrElse(name, Nil).map(_.fullName))
      (declared.toList ++ hints ++ asType).map(_.stripSuffix("<class>")).distinct
    }
    // methods of a type, and of everything it inherits from, indexed by name: the same receiver type is asked about
    // once per call site, so the per-type index is built once and reused
    // A frontend can leave a declaration with no body at all: `static create = (..) => {}` gives
    // `ZodOptional:create` as a stub. Naming a call after one beats leaving it `<unknownFullName>`, but only where
    // nothing with a body fits, and only where the frontend had no answer of its own.
    val stubsByType = cpg.method
      .filter(_.isExternal)
      .filterNot(m => m.name.startsWith("<") || m.name.isEmpty)
      .l
      .flatMap(method => ownerOf(method.fullName, method.name).map(_ -> method))
      .groupMap(_._1)(_._2)

    val methodsByTypeAndName = scala.collection.mutable.HashMap.empty[String, Map[String, List[Method]]]
    def methodsOf(typeFullName: String): Map[String, List[Method]] =
      methodsByTypeAndName.getOrElseUpdate(
        typeFullName,
        chain(typeFullName).flatMap(methodsByType.getOrElse(_, Nil)).groupBy(_.name)
      )
    def byReceiverType(call: Call): List[Method] = {
      val types = receiverTypes(call)
      types.flatMap(methodsOf(_).getOrElse(call.name, Nil)).distinct match {
        case Nil =>
          types.flatMap(t => chain(t).flatMap(stubsByType.getOrElse(_, Nil))).filter(_.name == call.name).distinct
        case resolved => resolved
      }
    }

    // Several methods of a type can share a name, and the declared types of the arguments are what tell them
    // apart. A library written over a generic container -- `EnumerableSet.add(AddressSet, address)` beside
    // `add(Bytes32Set, bytes32)` -- overloads on nothing else, and taking the first candidate is a coin toss the
    // graph then reports as a resolution. Only a single best match is used; anything less decisive leaves the
    // order to decide, as it did before.
    def sameType(declared: String, actual: String): Boolean =
      declared == actual || declared.endsWith(s".$actual") || actual.endsWith(s".$declared")

    def bestByArgumentTypes(call: Call, candidates: List[Method]): Option[Method] = {
      val argTypes = call.argument
        .filter(_.argumentIndex > 0)
        .l
        .sortBy(_.argumentIndex)
        .map(argument => Option(argument.property(Properties.TypeFullName)).getOrElse(""))
      def known(t: String): Boolean             = t.nonEmpty && t != Defines.Any
      def score(method: Method): (Boolean, Int) = {
        val params = method.parameter.filter(_.index > 0).l.sortBy(_.index).map(_.typeFullName)
        val pairs  = params.zip(argTypes).filter { case (_, actual) => known(actual) }
        (
          pairs.exists { case (declared, actual) => !sameType(declared, actual) },
          pairs.count { case (declared, actual) => sameType(declared, actual) }
        )
      }
      val applicable = candidates.map(method => method -> score(method)).filterNot(_._2._1)
      val best       = applicable.map(_._2._2).maxOption.getOrElse(0)
      Option.when(best > 0)(applicable.filter(_._2._2 == best).map(_._1)).collect { case only :: Nil => only }
    }

    /** An argument type the chosen overload cannot take. The frontend recorded both, and they disagree. */
    def ruledOutByArguments(call: Call, method: Method): Boolean = {
      val argTypes = call.argument
        .filter(_.argumentIndex > 0)
        .l
        .sortBy(_.argumentIndex)
        .map(argument => Option(argument.property(Properties.TypeFullName)).getOrElse(""))
      method.parameter
        .filter(_.index > 0)
        .l
        .sortBy(_.index)
        .map(_.typeFullName)
        .zip(argTypes)
        .exists { case (declared, actual) => actual.nonEmpty && actual != Defines.Any && !sameType(declared, actual) }
    }

    // `CalculateSize(token)` resolved to the `int` overload while the argument is a `BsonToken`, and the frontend
    // wrote both of those down itself. Only another overload of the same name on the same type is considered, and
    // only when the argument types pick out exactly one.
    def contradictsArguments(call: Call): Option[Method] =
      declaringType(call).flatMap { owner =>
        val candidates = methodsOf(owner).getOrElse(call.name, Nil)
        Option
          .when(candidates.sizeIs > 1)(candidates.find(_.fullName == call.methodFullName))
          .flatten
          .filter(ruledOutByArguments(call, _))
          .flatMap(_ => bestByArgumentTypes(call, candidates.filter(compatible(call, _))))
          .filter(_.fullName != call.methodFullName)
      }

    def link(call: Call, method: Method, tagName: String): Unit = {
      diffGraph.setNodeProperty(call, PropertyNames.MethodFullName, method.fullName)
      call.outE(EdgeTypes.CALL).foreach(edge => diffGraph.removeEdge(edge))
      diffGraph.addEdge(call, method, EdgeTypes.CALL)
      val tag = NewTag().name(tagName).value(method.fullName)
      diffGraph.addNode(tag)
      diffGraph.addEdge(call, tag, EdgeTypes.TAGGED_BY)
    }

    // A resolution that contradicts the frontend's own record of the receiver's type is not a resolution to
    // respect. `jssrc2cpg` resolves `this._addCheck(..)` inside `ZodString` to `ZodDate._addCheck` -- by name,
    // across the file, while `this` is typed `ZodString` on the very same call. The receiver's type declares the
    // method; a name match on an unrelated type does not.
    // The source text names a type whose constructor the project declares, and the frontend chose another. The
    // name must pick out one type -- two classes of the same name is an ambiguity to leave alone -- but that type's
    // constructor may be inherited, and there the closest declaration in the chain is the answer, as everywhere else.
    def constructorOf(call: Call): Option[Method] =
      constructedTypeName(call).flatMap { name =>
        typeByName.getOrElse(name, Nil) match {
          case declared :: Nil =>
            methodsOf(declared.fullName)
              .getOrElse("initialize", Nil)
              .headOption
              .filterNot(_.fullName == call.methodFullName)
          case _ => None
        }
      }

    val declaredInSources = internal.map(_.fullName).toSet

    // The frontend named the method after the type the call was made on, where it is declared further up the
    // hierarchy: the name it wrote has no body behind it, while an ancestor's does. `csharpsrc2cpg` does this to
    // 2896 of Newtonsoft.Json's 7780 calls -- `this.WriteTokenInternal(t)` inside `BsonBinaryWriter` points at
    // `BsonBinaryWriter.WriteTokenInternal`, a method no type has, while `JsonWriter` holds the body.
    //
    // This is method lookup through the hierarchy, read from the CPG's own inheritance edges, which is why it needs
    // no table of declarations the way Go's promoted methods did.
    def namesAStub(call: Call): Boolean =
      declaringType(call).exists { owner =>
        typeByFull.contains(owner) && !declaredInSources.contains(call.methodFullName) &&
        methodsOf(owner).contains(call.name)
      }

    def contradictsReceiver(call: Call): Boolean =
      declaringType(call).exists { chosen =>
        receiverTypes(call).exists { receiver =>
          receiver != chosen && !chain(receiver).contains(chosen) && methodsOf(receiver).contains(call.name)
        }
      }

    cpg.call
      .filter(c => isUnresolved(c) || contradictsReceiver(c) || namesAStub(c))
      .filterNot(_.name.isEmpty)
      .foreach { call =>
        // A call that already names its declaring type is only looking for the right overload within it. The name index
        // is for calls with no type at all.
        // when the chosen callee contradicts the receiver, the receiver is what to go by
        val named      = if (contradictsReceiver(call)) None else declaringType(call)
        val byDeclared = named.toList.flatMap(methodsOf(_).getOrElse(call.name, Nil))
        (if (named.isDefined) byDeclared else byReceiverType(call)).filter(compatible(call, _)) match {
          case candidates @ (method :: _) =>
            // the argument types decide when they can; otherwise the closest declaration in the chain, as before
            link(call, bestByArgumentTypes(call, candidates).getOrElse(method), ReceiverTag)
          case Nil if named.isDefined                  => // the frontend's type stands; do not guess past it
          case Nil if GenericNames.contains(call.name) => // generic names are only linked through the receiver type
          case Nil                                     =>
            byName.get(call.name) match {
              case Some(single :: Nil) if compatible(call, single) => link(call, single, Tag)
              case _                                               =>
            }
        }
      }

    // Last, so that nothing above can write over it: the source text is a better witness for which constructor was
    // meant than a lowering that dropped the class on the floor.
    cpg.call
      .filterNot(_.name.startsWith("<"))
      .foreach(call => contradictsArguments(call).foreach(link(call, _, ReceiverTag)))

    cpg.call.nameExact("initialize").foreach(call => constructorOf(call).foreach(link(call, _, ReceiverTag)))
  }
}
