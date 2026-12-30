package eu.neverblink.linkml.generator.typescript

import eu.neverblink.linkml.generator.jsonschema.JsonRenamer
import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SchemaView,
  TypeView,
}

/** Names in the generated TypeScript. The types describe the JSON data, so slot names and
  * permissible values are the inherited JSON ones from [[JsonRenamer]]. Only the names of the types
  * themselves are TypeScript identifiers.
  */
final class TypeScriptRenamer(using SchemaView) extends JsonRenamer {
  import TypeScriptRenamer.*

  override def className(el: ClassView): TargetName = identifier(el.baseName)

  override def typeName(el: TypeView): TargetName = identifier(el.baseName)

  override def enumName(el: EnumView): TargetName = identifier(el.baseName)

  override def functionName(el: FunctionView): TargetName = member(el.baseName)

  /** The name of the union type standing for a class and its subclasses, if the class needs one. */
  def unionName(cls: ClassView): Option[TargetName] =
    Option.when(cls.isTypeDesignatorUnion)(
      if cls.isConcrete then TargetName("Any".concat(className(cls))) else className(cls),
    )

  /** The name of the interface that contains the functions of a schema, such as `SearchFunctions`
    * for a schema named `search`.
    */
  def functionsInterfaceName: TargetName =
    TargetName(identifier(Case.base(sv.root.name)).concat("Functions"))

  /** The whole-document type, such as `ZooDocument` for a schema named `zoo`. */
  def documentTypeName: TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))
}

object TypeScriptRenamer {

  /** TypeScript reserved words and predefined types. Generated types can't have these names. */
  val reserved: Set[String] = Set(
    // reserved words
    "break",
    "case",
    "catch",
    "class",
    "const",
    "continue",
    "debugger",
    "default",
    "delete",
    "do",
    "else",
    "enum",
    "export",
    "extends",
    "false",
    "finally",
    "for",
    "function",
    "if",
    "import",
    "in",
    "instanceof",
    "new",
    "null",
    "return",
    "super",
    "switch",
    "this",
    "throw",
    "true",
    "try",
    "typeof",
    "var",
    "void",
    "while",
    "with",
    // strict mode reserved words
    "implements",
    "interface",
    "let",
    "package",
    "private",
    "protected",
    "public",
    "static",
    "yield",
    // predefined types
    "any",
    "bigint",
    "boolean",
    "never",
    "number",
    "object",
    "string",
    "symbol",
    "undefined",
    "unknown",
  )

  /** Global types used in generated code, with their full names. */
  val outsideTypes: Map[String, String] =
    Seq("Omit", "Partial", "Pick", "Record").map(t => t -> s"globalThis.$t").toMap

  /** Helper types defined in the generated code. */
  val helpers: Set[String] = Set("KeyOptional", "Result", "Failure")

  /** Turn a base name into a `PascalCase` TypeScript identifier. A leading digit or a reserved name
    * gets an underscore in front.
    */
  def identifier(baseName: BaseName): TargetName = usable(Case.baseToPascal(baseName))

  /** Turn a base name into a `camelCase` TypeScript identifier. */
  def member(baseName: BaseName): TargetName = usable(Case.baseToCamel(baseName))

  /** Make a cased name a usable identifier: anything that is not a letter, a digit, `_` or `$`
    * becomes `_`, and a leading digit or a reserved name gets an underscore in front.
    */
  private def usable(cased: String): TargetName = {
    val name = Renamer.validStart(
      cased.map(c => if Character.isLetterOrDigit(c) || c == '_' || c == '$' then c else '_'),
      "__",
    )
    if reserved.contains(name) then TargetName("_".concat(name)) else name
  }
}
