package eu.neverblink.linkml.generator.kotlin

import eu.neverblink.linkml.generator.javagen.JavaRenamer
import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SchemaView,
  SlotName,
  SlotView,
  TypeView,
}

/** Names in the generated Kotlin. An enum entry is named after the value in the JSON data. */
final class KotlinRenamer(using SchemaView) extends Renamer {
  import KotlinRenamer.*

  override def className(el: ClassView): TargetName = identifier(el.baseName)

  /** The name of the data class of a class that is an interface, such as `PersonImpl`. */
  def implName(el: ClassView): TargetName = TargetName(className(el).concat("Impl"))

  /** The name of a serializer of a dict of a class: `PersonDict`, or with a number if that name is
    * `taken`.
    */
  def dictName(el: ClassView, taken: String => Boolean): TargetName = {
    val name = className(el).concat("Dict")
    TargetName((Iterator.single(name) ++ Iterator.from(2).map(name + _)).find(!taken(_)).get)
  }

  /** The JSON keys that the classes give each slot. */
  private lazy val keysBySlot: Map[SlotName, Set[DataName]] =
    sv.classes.values.filterNot(_.isAny).flatMap(_.derivedAttributes.values)
      .groupMap(_.name)(slotDataName).view.mapValues(_.toSet).toMap

  /** The name of a property: the slot's JSON key if all classes give it the same one, otherwise its
    * name in the schema, so that an override keeps the parent's name after an `alias`.
    */
  override def slotName(el: SlotView): TargetName =
    keysBySlot.getOrElse(el.name, Set(slotDataName(el))).toSeq match {
      case Seq(key) => property(key)
      case _ => member(el.baseName)
    }

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    constant(permissibleValueDataName(el, pv))

  override def typeName(el: TypeView): TargetName = identifier(el.baseName)

  override def enumName(el: EnumView): TargetName = identifier(el.baseName)

  override def functionName(el: FunctionView): TargetName = member(el.baseName)

  /** The name of the serializer of a whole document, such as `ZooDocument` for a schema named
    * `zoo`.
    */
  def documentTypeName: TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))

  /** Names of all types generated from the schema. */
  private[kotlin] lazy val definedNames: Set[String] =
    (sv.classes.values.filterNot(_.isAny).flatMap(c => Seq(className(c), implName(c))) ++
      sv.enums.values.filter(KotlinGenerator.definesEnum).map(enumName) ++
      Seq(documentTypeName)).toSet

  /** The serializer object inside an interface. Its name must differ from all schema classes. */
  lazy val serializerName: TargetName = Renamer.helper("Serializer", definedNames)
}

object KotlinRenamer {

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

  /** Kotlin types that need no import, with their full names. */
  val defaultTypes: Map[String, String] = Map(
    "Any" -> "kotlin.Any",
    "Boolean" -> "kotlin.Boolean",
    "Double" -> "kotlin.Double",
    "Int" -> "kotlin.Int",
    "List" -> "kotlin.collections.List",
    "Long" -> "kotlin.Long",
    "Map" -> "kotlin.collections.Map",
    "OptIn" -> "kotlin.OptIn",
    "Regex" -> "kotlin.text.Regex",
    "String" -> "kotlin.String",
  )

  /** Turn a base name into a `PascalCase` Kotlin identifier. A leading digit gets an underscore in
    * front.
    */
  def identifier(baseName: BaseName): TargetName =
    Renamer.validStart(Case.baseToPascal(baseName), "__")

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
