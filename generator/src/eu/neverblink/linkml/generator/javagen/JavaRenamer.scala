package eu.neverblink.linkml.generator.javagen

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
  override def slotName(el: SlotView): TargetName = {
    val name = field(slotDataName(el))
    if rootPackages(name) && usesFullNames then TargetName(name.concat("_")) else name
  }

  /** Names of all generated types. */
  private[generator] lazy val definedNames: Set[String] =
    (sv.classes.values.filterNot(_.isAny).map(className) ++
      sv.enums.values.filter(JavaGenerator.definesEnum).map(enumName) ++
      sv.functions.values.flatMap(_.errors).map(errorName) ++
      Seq(functionsInterfaceName, documentTypeName)).toSet

  /** Whether the generated code uses full names, such as `java.util.List`. A field named `java`
    * would break them.
    */
  private lazy val usesFullNames: Boolean = definedNames.exists(outsideTypes.contains)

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
    TargetName(identifier(Case.base(sv.root.name)).concat("Functions"))

  /** The whole-document type, such as `ZooDocument` for a schema named `zoo`. */
  def documentTypeName: TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))

  /** The name of the exception class for an error class. */
  def errorName(el: ClassView): TargetName = TargetName(className(el).concat("Error"))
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

  /** Java types used in generated code, with their full names. */
  val outsideTypes: Map[String, String] = (Seq(
    "ArithmeticException",
    "Boolean",
    "Byte",
    "Double",
    "Exception",
    "IllegalArgumentException",
    "Integer",
    "Long",
    "Number",
    "Object",
    "Override",
    "SafeVarargs",
    "Short",
    "String",
    "SuppressWarnings",
  ).map(t => t -> s"java.lang.$t") ++ JavaGenerator.imports).toMap

  /** Top-level packages of [[outsideTypes]], such as `java`. */
  private val rootPackages: Set[String] = Set("com", "java")

  /** Names of fields and methods that the generated classes declare themselves. */
  val memberNames: Set[String] = Set("extraProperties")

  /** Turn a base name into a `PascalCase` Java identifier. A leading digit gets an underscore in
    * front.
    */
  def identifier(baseName: BaseName): TargetName =
    Renamer.validStart(Case.baseToPascal(baseName), "__")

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
