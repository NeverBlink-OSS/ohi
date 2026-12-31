package eu.neverblink.linkml.generator.scala

/** Scala 3.9 LTS keywords and reserved words. Keywords may be escaped with backticks (`). Soft
  * keywords are listed but commented - they can be used in standard identifiers like class, trait,
  * method, or fields. Reserved words, the members of `Object`, must be escaped with an underscore
  * instead.
  */
object ScalaWords {
  val keywords: Set[String] = Set(
    "abstract",
    // "as", soft keyword, example: import scala.collection.mutable.{Map as MutableMap}
    "case",
    "catch",
    "class",
    "def",
    // "derives", soft keyword, example: enum Tree[T] derives CanEqual
    "do",
    "else",
    // "end", soft keyword, example: end MyClass
    "enum",
    // "erased", soft keyword, experimental
    "export",
    "extends",
    // "extension", soft keyword, example: extension (s: String) def reformat: String = ...
    "false",
    "final",
    "finally",
    "for",
    "given",
    "if",
    "implicit",
    "import",
    // "infix", soft keyword, example: infix def add(other: Int): Int
    // "inline", soft keyword, example: inline def assert(condition: => Boolean): Unit = ...
    // "into", soft keyword, example: into trait IntoIterable[A] extends Iterable[A]
    "lazy",
    "match",
    "new",
    "null",
    "object",
    // "opaque", soft keyword, example: opaque type Logarithm = Double
    // "open", soft keyword, example: open class BaseComponent
    "override",
    "package",
    "private",
    "protected",
    "return",
    "sealed",
    "super",
    "then",
    "this",
    "throw",
    "trait",
    // "transparent", soft keyword, example: transparent inline def choose(b: Boolean) = ...
    "true",
    "try",
    "type",
    // "using", soft keyword, example: def sort[A](list: List[A])(using ord: Ord[A]) = ...
    "val",
    "var",
    "while",
    "with",
    "yield",
  )
  val maxKeywordLength = keywords.foldLeft(0)(_ max _.length)
  val reserved: Set[String] = Set(
    // java.lang.Object
    "hashCode",
    "notify",
    "toString",
    "getClass",
    "notifyAll",
    "synchronized",
    "wait",
  )
  val maxReservedLength = reserved.foldLeft(0)(_ max _.length)

  /** Members of generated case classes. Fields can't have these names. */
  val caseClassMembers: Set[String] = Set(
    "clone",
    "finalize",
    "infer",
    "productArity",
    "productElementNames",
    "productIterator",
    "productPrefix",
  )

  /** Scala and runtime types, with their full names. Includes all runtime types, because generated
    * files have `import eu.neverblink.linkml.runtime.*`.
    */
  val outsideTypes: Map[String, String] = Map(
    "BigDecimal" -> "_root_.scala.math.BigDecimal",
    "Boolean" -> "_root_.scala.Boolean",
    "Double" -> "_root_.scala.Double",
    "Either" -> "_root_.scala.util.Either",
    "Float" -> "_root_.scala.Float",
    "Int" -> "_root_.scala.Int",
    "Map" -> "_root_.scala.collection.immutable.Map",
    "None" -> "_root_.scala.None",
    "Option" -> "_root_.scala.Option",
    "RuntimeException" -> "_root_.java.lang.RuntimeException",
    "Seq" -> "_root_.scala.collection.immutable.Seq",
    "Some" -> "_root_.scala.Some",
    "String" -> "_root_.java.lang.String",
    "Unit" -> "_root_.scala.Unit",
  ) ++ runtimeTypes.map(t => t -> s"_root_.eu.neverblink.linkml.runtime.$t")

  /** All types in `eu.neverblink.linkml.runtime`. */
  lazy val runtimeTypes: Set[String] = Set(
    "Curie",
    "FastUtils",
    "FullIri",
    "InferenceException",
    "LanguageTag",
    "LinkmlAny",
    "LinkmlDate",
    "LinkmlDateTime",
    "LinkmlTime",
    "LocalizedText",
    "MacroUtils",
    "MetadataLanguage",
    "MultilingualText",
    "NcName",
    "PlainText",
    "PrefixMap",
    "Reference",
    "ReferenceResolver",
    "SchemaConversionException",
    "Stringify",
    "StringUtils",
    "Unknown",
    "Uri",
    "UriCurieValidator",
    "UriOrCurie",
  )
}
