package eu.neverblink.linkml.generator.kotlin

import eu.neverblink.linkml.generator.javagen.JavaRenamer
import eu.neverblink.linkml.generator.jsonschema.JsonRenamer
import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SchemaView,
  TypeView,
}

/** Names in the generated Kotlin. Slot names and permissible values stay the JSON ones from
  * [[JsonRenamer]], since the classes describe the JSON data. [[KotlinRenamer.property]] and
  * [[KotlinRenamer.constant]] give the Kotlin names of properties and enum entries.
  */
trait KotlinRenamer extends JsonRenamer {
  import KotlinRenamer.*

  override def className(el: ClassView): TargetName = identifier(el.baseName)

  override def typeName(el: TypeView): TargetName = identifier(el.baseName)

  override def enumName(el: EnumView): TargetName = identifier(el.baseName)

  override def functionName(el: FunctionView): TargetName = member(el.baseName)

  /** The name of the serializer of a whole document, such as `ZooDocument` for a schema named
    * `zoo`.
    */
  def documentTypeName(sv: SchemaView): TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))
}

object KotlinRenamer extends KotlinRenamer {

  /** Kotlin's hard keywords, which can't be identifiers without backticks. */
  val keywords: Set[String] = Set(
    "as",
    "break",
    "class",
    "continue",
    "do",
    "else",
    "false",
    "for",
    "fun",
    "if",
    "in",
    "interface",
    "is",
    "null",
    "object",
    "package",
    "return",
    "super",
    "this",
    "throw",
    "true",
    "try",
    "typealias",
    "typeof",
    "val",
    "var",
    "when",
    "while",
  )

  /** Type names that the generated file uses without a package: the default imports, the imports
    * and the helpers in the file. A class or enum of the schema with one of these names would hide
    * it.
    */
  val typeNames: Set[String] = Set(
    // kotlin and kotlin.collections
    "Any",
    "Boolean",
    "Double",
    "IllegalArgumentException",
    "Int",
    "List",
    "Long",
    "Map",
    "Nothing",
    "OptIn",
    "Regex",
    "String",
    "Unit",
    // imports
    "DeserializationStrategy",
    "Decoder",
    "EncodeDefault",
    "Encoder",
    "ExperimentalSerializationApi",
    "Instant",
    "JsonContentPolymorphicSerializer",
    "JsonDecoder",
    "JsonElement",
    "JsonEncoder",
    "JsonNull",
    "JsonObject",
    "JsonPrimitive",
    "JsonUnquotedLiteral",
    "KSerializer",
    "ListSerializer",
    "LocalDate",
    "MapSerializer",
    "PrimitiveKind",
    "PrimitiveSerialDescriptor",
    "SerialDescriptor",
    "SerialName",
    "Serializable",
    "SerializationException",
    "UseSerializers",
    // the helpers in the generated file
    "Decimal",
    "LinkMLBoolean",
    "LinkMLDict",
    "LinkMLDouble",
    "LinkMLLong",
    "LinkMLString",
  )

  /** Turn a base name into a `PascalCase` Kotlin identifier. A leading digit gets an underscore in
    * front, and a name that the generated file already uses gets one at the end.
    */
  def identifier(baseName: BaseName): TargetName =
    unreserved(Renamer.validStart(Case.baseToPascal(baseName), "__"))

  /** A type name that the generated file already uses gets an underscore at the end. */
  def unreserved(name: String): TargetName =
    TargetName(if typeNames(name) then name.concat("_") else name)

  /** The Kotlin name of a property with the given JSON key: the key in `camelCase`. A leading digit
    * gets an underscore in front, and a keyword gets one at the end.
    */
  def property(key: DataName): TargetName = member(Case.base(key))

  /** As [[property]], for a base name. */
  def member(baseName: BaseName): TargetName = {
    val valid = Renamer.validStart(Case.baseToCamel(baseName), "value")
    if keywords(valid) then TargetName(valid.concat("_")) else valid
  }

  /** The Kotlin name of an enum entry with the given value, in `SCREAMING_SNAKE_CASE`. */
  def constant(value: DataName): TargetName = JavaRenamer.constant(value)
}
