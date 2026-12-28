package eu.neverblink.linkml.generator.javagen

import java.util.Locale
import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SchemaView,
  SlotView,
  TypeView,
}

/** Names in the generated Java. A field is named after the slot's key in the JSON data, and an enum
  * constant after the value.
  */
final class JavaRenamer(using SchemaView) extends Renamer {
  import JavaRenamer.*

  override def className(el: ClassView): TargetName = identifier(el.baseName)

  /** The name of a field, which its getter and setter are named after. */
  override def slotName(el: SlotView): TargetName = field(slotDataName(el))

  /** The name of a parameter of a function. */
  def parameterName(el: SlotView): TargetName = member(Case.baseToCamel(el.baseName))

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    constant(permissibleValueDataName(el, pv))

  override def typeName(el: TypeView): TargetName = identifier(el.baseName)

  override def enumName(el: EnumView): TargetName = identifier(el.baseName)

  override def functionName(el: FunctionView): TargetName = member(Case.baseToCamel(el.baseName))

  /** The name of the interface that contains the functions of a schema, such as `SearchFunctions`
    * for a schema named `search`.
    */
  def functionsInterfaceName: TargetName =
    unreserved(identifier(Case.base(sv.root.name)).concat("Functions"))

  /** The name of the type of a whole document, such as `ZooDocument` for a schema named `zoo`. Only
    * the whole name is checked for reserved words, so a schema named `list` gives `ListDocument`.
    */
  def documentTypeName: TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))

  /** The name of the exception class for an error class. */
  def errorName(el: ClassView): TargetName = unreserved(className(el).concat("Error"))
}

object JavaRenamer {

  /** Java keywords and literals, which can't be identifiers. */
  val keywords: Set[String] = Set(
    "_",
    "abstract",
    "assert",
    "boolean",
    "break",
    "byte",
    "case",
    "catch",
    "char",
    "class",
    "const",
    "continue",
    "default",
    "do",
    "double",
    "else",
    "enum",
    "extends",
    "false",
    "final",
    "finally",
    "float",
    "for",
    "goto",
    "if",
    "implements",
    "import",
    "instanceof",
    "int",
    "interface",
    "long",
    "native",
    "new",
    "null",
    "package",
    "private",
    "protected",
    "public",
    "return",
    "short",
    "static",
    "strictfp",
    "super",
    "switch",
    "synchronized",
    "this",
    "throw",
    "throws",
    "transient",
    "true",
    "try",
    "void",
    "volatile",
    "while",
  )

  /** Type names that the generated files use without a package: `java.lang`, the imports and the
    * helper class. A class or enum of the schema with one of these names would hide it.
    */
  val typeNames: Set[String] = Set(
    // java.lang
    "Boolean",
    "Byte",
    "Character",
    "Class",
    "Deprecated",
    "Double",
    "Enum",
    "Exception",
    "Float",
    "IllegalArgumentException",
    "Integer",
    "Iterable",
    "Long",
    "Math",
    "Number",
    "Object",
    "Override",
    "Record",
    "Runnable",
    "RuntimeException",
    "SafeVarargs",
    "Short",
    "String",
    "StringBuilder",
    "SuppressWarnings",
    "System",
    "Throwable",
    "Void",
    // imports
    "BigDecimal",
    "BigInteger",
    "BiConsumer",
    "DateTimeFormatter",
    "DateTimeParseException",
    "ArrayList",
    "Function",
    "LinkedHashMap",
    "List",
    "LocalDate",
    "Map",
    "Objects",
    "OffsetDateTime",
    "OffsetTime",
    "Pattern",
    "Supplier",
    "JsonAnyGetter",
    "JsonAnySetter",
    "JsonAutoDetect",
    "JsonCreator",
    "JsonGetter",
    "JsonIgnoreProperties",
    "JsonInclude",
    "JsonProperty",
    "JsonPropertyOrder",
    "JsonSetter",
    "JsonSubTypes",
    "JsonTypeInfo",
    "JsonValue",
    "Visibility",
    // the helper class in the generated package
    "LinkMLJson",
  )

  /** Names of fields and methods that the generated classes declare themselves. */
  val memberNames: Set[String] = Set("extraProperties")

  /** Turn a base name into a `PascalCase` Java identifier. A leading digit gets an underscore in
    * front, and a name that the generated files already use gets one at the end.
    */
  def identifier(baseName: BaseName): TargetName =
    unreserved(Renamer.validStart(Case.baseToPascal(baseName), "__"))

  private lazy val lowerTypeNames = typeNames.map(_.toLowerCase(Locale.ROOT))

  /** A type name that the generated files already use gets an underscore at the end. Names are
    * compared ignoring case, as macOS and Windows compare file names.
    */
  def unreserved(name: String): TargetName =
    TargetName(if lowerTypeNames(name.toLowerCase(Locale.ROOT)) then name.concat("_") else name)

  /** The Java name of a field with the given JSON key: the key in `camelCase`. A leading digit gets
    * an underscore in front, and a keyword or a name that the classes already use gets one at the
    * end.
    */
  def field(key: DataName): TargetName = member(Case.baseToCamel(Case.base(key)))

  /** A `camelCase` name, made usable as the name of a field, parameter or method. */
  def member(name: String): TargetName = {
    val valid = Renamer.validStart(name, "value")
    if keywords(valid) || memberNames(valid) then TargetName(valid.concat("_")) else valid
  }

  def accessor(prefix: String, field: TargetName): TargetName =
    TargetName(prefix.concat(field.head.toUpper.toString).concat(field.tail))

  /** The Java name of an enum constant with the given value: the value in `SCREAMING_SNAKE_CASE`,
    * with an underscore in front of a leading digit.
    */
  def constant(value: DataName): TargetName =
    Renamer.validStart(Case.baseToScreamingSnake(Case.base(value)), "EMPTY")
}
