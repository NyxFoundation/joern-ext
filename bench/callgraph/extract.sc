// Dump a CPG's call graph as `callerFullName <TAB> calleeMethodFullName`, one edge per line, plus a
// sidecar `<out>.types` of `typeFullName <TAB> directSupertypeFullName`.
//
// The callee is the RESOLVED target, not the call's name: the question this benchmark asks is
// whether the heuristic frontend resolved a call to the same definition the compiler did, and a
// name-only comparison cannot tell a correct resolution from a lucky one.
//
// The inheritance sidecar is what lets the comparison tell a real disagreement from the two sides
// naming different points of the same hierarchy -- see bench/callgraph/compare.py.
@main def extract(path: String, out: String) = {
  importCpg(path)

  val edges = cpg.method
    .filterNot(_.isExternal)
    .flatMap { m =>
      val caller = m.fullName
      m.call.filterNot(_.name.startsWith("<operator>")).map(c => s"$caller\t${c.methodFullName}")
    }
    .l
    .distinct
    .sorted
  java.nio.file.Files.write(java.nio.file.Paths.get(out), edges.mkString("\n").getBytes("UTF-8"))

  val types = cpg.typeDecl
    .flatMap(t => t.inheritsFromTypeFullName.map(parent => s"${t.fullName}\t$parent"))
    .l
    .distinct
    .sorted
  java.nio.file.Files.write(java.nio.file.Paths.get(s"$out.types"), types.mkString("\n").getBytes("UTF-8"))

  println(s"EDGES=${edges.size} TYPES=${types.size}")
}
