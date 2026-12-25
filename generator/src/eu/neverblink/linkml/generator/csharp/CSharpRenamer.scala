package eu.neverblink.linkml.generator.csharp

import eu.neverblink.linkml.generator.util.GeneratedTypes.isDesignatedUnion
import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.*

/** Names in the generated C#. An enum member is named after the value in the JSON data. */
final class CSharpRenamer(using SchemaView) extends Renamer {
  import CSharpRenamer.*

  /** The name of the type that holds a value of the class: its record or, for an abstract class
    * with a type designator, its interface, as it has no record.
    */
  override def className(el: ClassView): TargetName =
    if !el.isConcrete && isDesignatedUnion(el) then interfaceName(el)
    else identifier(el.baseName)

  /** The name of the interface of a class, such as `IPerson`. */
  def interfaceName(el: ClassView): TargetName = unused(TargetName("I".concat(pascal(el.baseName))))

  /** The name of the JSON converter of a class or enum: `ShiftConverter`, or with a number if that
    * name is `taken`.
    */
  def converterName(typeName: TargetName, taken: String => Boolean): TargetName =
    numbered(typeName.concat("Converter"), taken)

  /** The name of a JSON converter of a dict of a class: `PersonDict`, or with a number if that name
    * is `taken`.
    */
  def dictName(el: ClassView, taken: String => Boolean): TargetName =
    numbered(pascal(el.baseName).concat("Dict"), taken)

  private lazy val attributesBySlot: Map[SlotName, Seq[SlotView]] =
    sv.classes.values.toSeq.filterNot(_.isAny).flatMap(_.derivedAttributes.values).groupBy(_.name)

  /** The names of the types that have each slot. */
  private lazy val ownersBySlot: Map[SlotName, Set[String]] =
    sv.classes.values.toSeq.filterNot(_.isAny)
      .flatMap(c =>
        c.derivedAttributes.values.flatMap(a =>
          Seq[(SlotName, String)](a.name -> className(c), a.name -> interfaceName(c)),
        ),
      )
      .groupMap(_._1)(_._2).view.mapValues(_.toSet).toMap

  /** The name of a property. It comes from the slot's JSON key. If an `alias` gives the slot
    * different keys in different classes, it comes from the slot's name in the schema instead.
    *
    * If a class that has the slot has the same name, the property gets an underscore at the end. In
    * C#, a type can't have a property with its own name.
    */
  override def slotName(el: SlotView): TargetName = {
    val keys = attributesBySlot.getOrElse(el.name, Seq(el)).map(slotDataName).distinct
    val name = keys match {
      case Seq(key) => member(Case.base(key))
      case _ => member(el.baseName)
    }
    if ownersBySlot.get(el.name).exists(_(name)) then TargetName(name.concat("_")) else name
  }

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    Renamer.validStart(Case.baseToPascal(Case.base(permissibleValueDataName(el, pv))), "Empty")

  override def typeName(el: TypeView): TargetName = identifier(el.baseName)

  override def enumName(el: EnumView): TargetName = identifier(el.baseName)

  override def functionName(el: FunctionView): TargetName = member(el.baseName)

  /** The name of the type of a whole document, such as `ZooDocument` for a schema named `zoo`. */
  def documentTypeName: TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))

  /** The namespace if the options have none: the schema's name, with `Model` at the end if a type
    * has that name.
    */
  def namespaceName: TargetName = {
    val name = identifier(Case.base(sv.root.name))
    val taken = sv.classes.values.exists(className(_) == name) ||
      sv.enums.values.exists(enumName(_) == name)
    if taken then TargetName(name.concat("Model")) else name
  }
}

object CSharpRenamer {

  /** The reserved keywords of C#, which can't be identifiers without an `@`. */
  val keywords: Set[String] = Set(
    "abstract",
    "as",
    "base",
    "bool",
    "break",
    "byte",
    "case",
    "catch",
    "char",
    "checked",
    "class",
    "const",
    "continue",
    "decimal",
    "default",
    "delegate",
    "do",
    "double",
    "else",
    "enum",
    "event",
    "explicit",
    "extern",
    "false",
    "finally",
    "fixed",
    "float",
    "for",
    "foreach",
    "goto",
    "if",
    "implicit",
    "in",
    "int",
    "interface",
    "internal",
    "is",
    "lock",
    "long",
    "namespace",
    "new",
    "null",
    "object",
    "operator",
    "out",
    "override",
    "params",
    "private",
    "protected",
    "public",
    "readonly",
    "ref",
    "return",
    "sbyte",
    "sealed",
    "short",
    "sizeof",
    "stackalloc",
    "static",
    "string",
    "struct",
    "switch",
    "this",
    "throw",
    "true",
    "try",
    "typeof",
    "uint",
    "ulong",
    "unchecked",
    "unsafe",
    "ushort",
    "using",
    "virtual",
    "void",
    "volatile",
    "while",
  )

  /** Type names that the generated file uses without a namespace: the .NET types and the helpers in
    * the file. A class or enum of the schema with one of these names would hide it.
    */
  val typeNames: Set[String] = Set(
    "DateOnly",
    "DateTimeOffset",
    "Dictionary",
    "IJsonOnDeserialized",
    "EqualityComparer",
    "ICollection",
    "IEnumerable",
    "IReadOnlyDictionary",
    "IReadOnlyList",
    "JsonArray",
    "JsonConverter",
    "JsonConverterAttribute",
    "JsonElement",
    "JsonException",
    "JsonExtensionData",
    "JsonExtensionDataAttribute",
    "JsonIgnore",
    "JsonIgnoreAttribute",
    "JsonIgnoreCondition",
    "JsonNode",
    "JsonNumberHandling",
    "JsonNumberHandlingAttribute",
    "JsonObject",
    "JsonPropertyName",
    "JsonPropertyNameAttribute",
    "JsonRequired",
    "JsonRequiredAttribute",
    "JsonSerializer",
    "JsonSerializerOptions",
    "JsonTokenType",
    "JsonUnmappedMemberHandling",
    "JsonUnmappedMemberHandlingAttribute",
    "JsonValue",
    "JsonValueKind",
    "List",
    "Regex",
    "RegexOptions",
    "Utf8JsonReader",
    "Utf8JsonWriter",
    // the helpers in the generated file
    "LinkMLCheck",
    "LinkMLDateTime",
    "LinkMLDecimal",
    "LinkMLDict",
    "LinkMLEnum",
    "LinkMLList",
    "LinkMLPatterns",
    "LinkMLSingle",
    "LinkMLUnion",
  )

  /** Classes of `System.IO` that code around the generated types often uses, and that every new
    * .NET project imports. A class or enum of the schema with one of these names would clash with
    * it.
    */
  private val fileTypeNames: Set[String] = Set("Directory", "File", "Path")

  /** Names that a property can't have: the members of every record, the property for keys that are
    * not in the schema, and the types that the code of a record uses in expressions.
    */
  val memberNames: Set[String] = Set(
    "Clone",
    "Deconstruct",
    "EqualityContract",
    "Equals",
    "ExtraProperties",
    "Finalize",
    "GetHashCode",
    "GetType",
    "JsonIgnoreCondition",
    "JsonValueKind",
    "LinkMLCheck",
    "LinkMLPatterns",
    "MemberwiseClone",
    "PrintMembers",
    "ReferenceEquals",
    "ToString",
  )

  /** Turns a base name into a type name in `PascalCase`. A leading digit gets an underscore in
    * front, and a name in [[typeNames]] or [[fileTypeNames]] gets one at the end.
    */
  def identifier(baseName: BaseName): TargetName = unused(pascal(baseName))

  private def unused(name: TargetName): TargetName =
    if typeNames(name) || fileTypeNames(name) then TargetName(name.concat("_")) else name

  /** Turns a base name into a property name in `PascalCase`. A leading digit gets an underscore in
    * front, and a name in [[memberNames]] gets one at the end.
    */
  def member(baseName: BaseName): TargetName = {
    val name = Renamer.validStart(Case.baseToPascal(baseName), "Value")
    if memberNames(name) then TargetName(name.concat("_")) else name
  }

  private def pascal(baseName: BaseName): TargetName =
    Renamer.validStart(Case.baseToPascal(baseName), "__")

  private def numbered(name: String, taken: String => Boolean): TargetName =
    TargetName((Iterator.single(name) ++ Iterator.from(2).map(name + _)).find(!taken(_)).get)
}
