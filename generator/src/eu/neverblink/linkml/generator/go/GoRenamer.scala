package eu.neverblink.linkml.generator.go

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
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

/** Names in the generated Go. All of them start with a capital letter, because Go only exports such
  * names, and `encoding/json` only reads and writes exported fields.
  */
final class GoRenamer(using SchemaView) extends Renamer {
  import GoRenamer.*

  override def className(el: ClassView): TargetName = exported(el.baseName)

  /** Returns the name of the interface for a class and its subclasses. A concrete class has a
    * struct with the class name, so its interface is called `AnyPerson`.
    */
  def unionName(el: ClassView): TargetName =
    if el.isConcrete then TargetName("Any".concat(className(el))) else className(el)

  /** Returns the name of the function that loads a value of the interface of a class. */
  def unmarshalName(el: ClassView): TargetName = TargetName("Unmarshal".concat(unionName(el)))

  /** Returns the name of the type of a dict of a class: `PersonDict`, or with a number if that name
    * is `taken`.
    */
  def dictName(el: ClassView, taken: String => Boolean): TargetName = {
    val name = className(el).concat("Dict")
    TargetName((Iterator.single(name) ++ Iterator.from(2).map(name + _)).find(!taken(_)).get)
  }

  /** Returns the name of a struct field: the JSON key in `PascalCase`. */
  override def slotName(el: SlotView): TargetName = exported(Case.base(slotDataName(el)))

  /** Returns the name of the method that returns the value of a slot. */
  def getterName(field: TargetName): TargetName = TargetName("Get".concat(field))

  /** Returns the name of the constant of a value, such as `ShiftNight`. Constants and types are in
    * one namespace in Go, so a constant with the name of a type gets an underscore at the end.
    */
  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName = {
    val value = Case.baseToPascal(Case.base(permissibleValueDataName(el, pv)))
    Renamer.free(
      TargetName(enumName(el).concat(if value.isEmpty then "Empty" else value)),
      typeNames,
    )
  }

  private lazy val typeNames: Set[String] =
    sv.classes.values.flatMap(c => Seq(className(c), unionName(c))).toSet ++
      sv.enums.values.map(enumName)

  override def typeName(el: TypeView): TargetName = exported(el.baseName)

  override def enumName(el: EnumView): TargetName = exported(el.baseName)

  override def functionName(el: FunctionView): TargetName = exported(el.baseName)

  /** Returns the name of the type of a whole document, such as `ZooDocument` for a schema named
    * `zoo`.
    */
  def documentTypeName: TargetName =
    exported(Case.base(sv.root.name.concat("_document")))
}

object GoRenamer {

  /** Go keywords, which can't be package names. */
  val keywords: Set[String] = Set(
    "break",
    "case",
    "chan",
    "const",
    "continue",
    "default",
    "defer",
    "else",
    "fallthrough",
    "for",
    "func",
    "go",
    "goto",
    "if",
    "import",
    "interface",
    "map",
    "package",
    "range",
    "return",
    "select",
    "struct",
    "switch",
    "type",
    "var",
  )

  /** Converts a base name to a `PascalCase` Go identifier. A name that doesn't start with a letter
    * gets an `X` in front, because an underscore would not export it.
    */
  def exported(baseName: BaseName): TargetName = {
    val name = Case.baseToPascal(baseName)
    TargetName(if name.headOption.exists(Case.isAlphaUpper) then name else "X".concat(name))
  }
}
