package eu.neverblink.linkml.generator.typescript

import eu.neverblink.linkml.generator.jsonschema.JsonRenamer
import eu.neverblink.linkml.generator.util.Renamer
import eu.neverblink.linkml.schemaview.{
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
trait TypeScriptRenamer extends JsonRenamer {
  import TypeScriptRenamer.*

  override def className(el: ClassView): String = identifier(el.baseName)

  override def typeName(el: TypeView): String = identifier(el.baseName)

  override def enumName(el: EnumView): String = identifier(el.baseName)

  override def functionName(el: FunctionView): String = member(el.baseName)

  /** The name of the interface that contains the functions of a schema, such as `SearchFunctions`
    * for a schema named `search`.
    */
  def functionsInterfaceName(sv: SchemaView): String =
    identifier(Case.base(sv.root.name)).concat("Functions")

  /** The name of the type of a whole document, such as `ZooDocument` for a schema named `zoo`. Only
    * the whole name is checked for reserved words, so a schema named `record` gives
    * `RecordDocument`.
    */
  def documentTypeName(sv: SchemaView): String =
    identifier(Case.base(sv.root.name.concat("_document")))
}

object TypeScriptRenamer extends TypeScriptRenamer {

  /** Names that a generated type must not take: TypeScript reserved words and predefined types, and
    * the global utility types the generated code uses.
    */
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
    // global types used in the generated code
    "Omit",
    "Partial",
    "Pick",
    "Record",
  )

  /** Turn a base name into a `PascalCase` TypeScript identifier. A leading digit or a reserved name
    * gets an underscore in front.
    */
  def identifier(baseName: String): String = usable(Case.baseToPascal(baseName))

  /** Turn a base name into a `camelCase` TypeScript identifier. */
  def member(baseName: String): String = usable(Case.baseToCamel(baseName))

  /** Turn a base name into the `camelCase` name of a property. Unlike a [[member]], it may be a
    * reserved word.
    */
  def property(baseName: String): String = valid(Case.baseToCamel(baseName))

  /** Make a cased name an identifier that is not reserved: [[valid]], and then an underscore in
    * front of a reserved name.
    */
  private def usable(cased: String): String = {
    val name = valid(cased)
    if reserved.contains(name) then "_".concat(name) else name
  }

  /** Make a cased name a valid identifier: anything that is not a letter, a digit, `_` or `$`
    * becomes `_`, and a leading digit gets an underscore in front.
    */
  private def valid(cased: String): String =
    Renamer.validStart(
      cased.map(c => if Character.isLetterOrDigit(c) || c == '_' || c == '$' then c else '_'),
      "__",
    )
}
