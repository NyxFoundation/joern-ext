package io.joern.solidity2cpg

object SolidityDefines {

  /** Owner marker of `super.f()` calls until the resolution pass replaces it. */
  val SuperOwner = "<super>"

  /** The LANGUAGE property of the META_DATA node. Not part of `Languages` in codepropertygraph (yet). */
  val Language = "SOLIDITY"

  /** Namespace of the Solidity built-in functions and globals, e.g. `<builtin>.require`. */
  val BuiltinNamespace = "<builtin>"

  /** Namespace of Yul (inline assembly) instructions, e.g. `<yul>.sstore`. */
  val YulNamespace = "<yul>"

  /** Prefix of a function type, followed by a signature: `function:bytes32(bytes32,bytes32)`. */
  val FunctionTypePrefix = "function:"

  /** The signature part of a function type, or `None` when the type is not one. */
  def functionTypeSignature(typeFullName: String): Option[String] =
    Option.when(typeFullName.startsWith(FunctionTypePrefix))(typeFullName.stripPrefix(FunctionTypePrefix))

  /** The return type of a signature `<returnType>(<paramTypes>)`. */
  def returnTypeOfSignature(signature: String): String = {
    val open = if (signature.startsWith("(")) signature.indexOf(")(") + 1 else signature.indexOf('(')
    if (open <= 0) "ANY" else signature.substring(0, open)
  }

  /** The parameter types of a signature `<returnType>(<paramTypes>)`, split at the top level only: a parameter may
    * itself be a tuple, a mapping or a function type, and those commas do not separate parameters.
    */
  def paramTypesOfSignature(signature: String): List[String] = {
    val open = if (signature.startsWith("(")) signature.indexOf(")(") + 1 else signature.indexOf('(')
    if (open < 0 || !signature.endsWith(")")) return Nil
    val inner = signature.substring(open + 1, signature.length - 1)
    if (inner.isEmpty) return Nil
    val out   = List.newBuilder[String]
    var depth = 0
    var start = 0
    inner.zipWithIndex.foreach {
      case ('(' | '[', _)         => depth += 1
      case (')' | ']', _)         => depth -= 1
      case (',', i) if depth == 0 =>
        out += inner.substring(start, i)
        start = i + 1
      case _ =>
    }
    out += inner.substring(start)
    out.result().map(_.trim)
  }

  val Void                = "void"
  val ConstructorName     = "<init>"
  val FallbackName        = "fallback"
  val ReceiveName         = "receive"
  val ModifierPlaceholder = "_"

  val OperatorExponentiation   = "<operator>.exponentiation"
  val OperatorDelete           = "<operator>.delete"
  val OperatorIndexRangeAccess = "<operator>.indexRangeAccess"
  val OperatorTupleLiteral     = "<operator>.tupleLiteral"

  def builtin(name: String): String = s"$BuiltinNamespace.$name"
  def yul(name: String): String     = s"$YulNamespace.$name"

  /** Built-in free functions with the type of their result. */
  val BuiltinFunctions: Map[String, String] = Map(
    "require"      -> Void,
    "assert"       -> Void,
    "revert"       -> Void,
    "keccak256"    -> "bytes32",
    "sha256"       -> "bytes32",
    "ripemd160"    -> "bytes20",
    "ecrecover"    -> "address",
    "addmod"       -> "uint256",
    "mulmod"       -> "uint256",
    "selfdestruct" -> Void,
    "suicide"      -> Void,
    "blockhash"    -> "bytes32",
    "blobhash"     -> "bytes32",
    "gasleft"      -> "uint256",
    "type"         -> "ANY"
  )

  /** Members of `msg`, `block` and `tx` with their types. */
  val GlobalMembers: Map[String, String] = Map(
    "msg.sender"        -> "address",
    "msg.value"         -> "uint256",
    "msg.data"          -> "bytes",
    "msg.sig"           -> "bytes4",
    "msg.gas"           -> "uint256",
    "block.timestamp"   -> "uint256",
    "block.number"      -> "uint256",
    "block.coinbase"    -> "address",
    "block.difficulty"  -> "uint256",
    "block.prevrandao"  -> "uint256",
    "block.gaslimit"    -> "uint256",
    "block.chainid"     -> "uint256",
    "block.basefee"     -> "uint256",
    "block.blobbasefee" -> "uint256",
    "tx.origin"         -> "address",
    "tx.gasprice"       -> "uint256"
  )

  /** Members available on `address` values. Calls to the function-valued ones are lowered to
    * `<builtin>.address.<member>`.
    */
  val AddressFunctions: Map[String, String] = Map(
    "call"         -> "(bool,bytes)",
    "delegatecall" -> "(bool,bytes)",
    "staticcall"   -> "(bool,bytes)",
    "transfer"     -> Void,
    "send"         -> "bool"
  )

  val AddressMembers: Map[String, String] = Map("balance" -> "uint256", "code" -> "bytes", "codehash" -> "bytes32")

  val AbiFunctions: Map[String, String] = Map(
    "encode"              -> "bytes",
    "encodePacked"        -> "bytes",
    "encodeWithSelector"  -> "bytes",
    "encodeWithSignature" -> "bytes",
    "encodeCall"          -> "bytes",
    "decode"              -> "ANY"
  )

  val ArrayFunctions: Set[String] = Set("push", "pop")

  private val ElementaryPrefixes = Seq("uint", "int", "bytes", "fixed", "ufixed")

  def isElementaryTypeName(name: String): Boolean = name match {
    case "address" | "bool" | "string" | "byte" | "payable" => true
    case other => ElementaryPrefixes.exists(p => other.startsWith(p) && other.drop(p.length).forall(_.isDigit))
  }

  /** Canonical spelling of an elementary type: `uint` is `uint256`, `int` is `int256`, `byte` is `bytes1`. */
  def normalizeElementaryType(name: String): String = name match {
    case "uint"    => "uint256"
    case "int"     => "int256"
    case "byte"    => "bytes1"
    case "payable" => "address payable"
    case other     => other
  }
}
