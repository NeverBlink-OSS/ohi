package eu.neverblink.linkml.generator.scala

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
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

trait ScalaRenamer extends Renamer {

  /** Get the scala `PascalCase` name, dodge leading digits/reserved words with an underscore. No
    * need to check for keywords - all start with lowercase.
    */
  private def scalaPascal(baseName: BaseName): TargetName = {
    val name = Renamer.validStart(Case.baseToPascal(baseName), "__")
    if ScalaWords.reserved.contains(name) then TargetName("_" + name) else name
  }

  /** Get the scala `camelCase` name, dodge leading digits/reserved words with an underscore, and
    * quote Scala keywords in backticks.
    */
  private def scalaCamel(baseName: BaseName): TargetName = {
    val name = Renamer.validStart(Case.baseToCamel(baseName), "__")
    val len = name.length
    if (len <= ScalaWords.maxReservedLength && ScalaWords.reserved.contains(name))
      TargetName("_".concat(name))
    else if (len <= ScalaWords.maxKeywordLength && ScalaWords.keywords.contains(name))
      TargetName(s"`$name`")
    else name
  }

  override def className(el: ClassView): TargetName = scalaPascal(el.baseName)

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName = slotName(
    el.derivedAttributes(SlotName(attr.name)),
  )

  override def slotName(el: SlotView): TargetName = scalaCamel(el.baseName)

  override def typeName(el: TypeView): TargetName = scalaPascal(el.baseName)

  override def enumName(el: EnumView): TargetName = scalaPascal(el.baseName)

  override def permissibleValueName(el: EnumView, pv: PermissibleValue): TargetName = scalaPascal(
    Case.base(pv.text),
  )

  override def functionName(el: FunctionView): TargetName = scalaCamel(el.baseName)

  /** The name of the trait that contains the functions of a schema, such as `SearchFunctions` for a
    * schema named `search`.
    */
  def functionsTraitName(sv: SchemaView): TargetName =
    TargetName(scalaPascal(Case.base(sv.root.name)).concat("Functions"))

  /** The name of the type of a whole document, such as `ZooDocument` for a schema named `zoo`. Only
    * the whole name is checked for reserved words, so a schema named `string` gives
    * `StringDocument`.
    */
  def documentTypeName(sv: SchemaView): TargetName =
    scalaPascal(Case.base(sv.root.name.concat("_document")))

  /** The name of the exception class for an error class, such as `NotFoundException`. */
  def exceptionName(el: ClassView): TargetName =
    TargetName(className(el).concat("Exception"))
}

object ScalaRenamer extends ScalaRenamer
