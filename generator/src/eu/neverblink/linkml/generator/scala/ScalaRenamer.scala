package eu.neverblink.linkml.generator.scala

import java.util.Locale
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

final class ScalaRenamer(using SchemaView) extends Renamer {

  /** Get the scala `PascalCase` name, dodge leading digits with an underscore. No need to check for
    * keywords and reserved words - all start with lowercase.
    */
  private def scalaPascal(baseName: BaseName): TargetName =
    Renamer.validStart(Case.baseToPascal(baseName), "__")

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

  override def slotName(el: SlotView): TargetName = {
    val name = scalaCamel(el.baseName)
    if (ScalaWords.caseClassMembers.contains(name)) TargetName("_".concat(name)) else name
  }

  override def typeName(el: TypeView): TargetName = scalaPascal(el.baseName)

  override def enumName(el: EnumView): TargetName = scalaPascal(el.baseName)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    scalaPascal(Case.base(pv.text))

  /** The name of the case class of a class that also has an interface, such as `PersonImpl`. */
  def implName(el: ClassView): TargetName = TargetName(className(el).concat("Impl"))

  override def functionName(el: FunctionView): TargetName = scalaCamel(el.baseName)

  /** The name of the trait that contains the functions of a schema, such as `SearchFunctions` for a
    * schema named `search`.
    */
  def functionsTraitName: TargetName =
    TargetName(scalaPascal(Case.base(sv.root.name)).concat("Functions"))

  /** The object with the prefixes from `emit_prefixes`. */
  val prefixesName: TargetName = TargetName("Prefixes")

  /** The whole-document type, such as `ZooDocument` for a schema named `zoo`.
    *
    * A name that another file can have gets underscores at the end until it is free. Case is
    * ignored, as macOS and Windows ignore it in file names.
    */
  lazy val documentTypeName: TargetName = {
    val files = (sv.classes.values.map(className) ++ sv.enums.values.map(enumName) ++
      sv.types.values.map(typeName) ++ Seq(functionsTraitName, prefixesName))
      .map(_.toLowerCase(Locale.ROOT)).toSet
    Renamer.free(
      scalaPascal(Case.base(sv.root.name.concat("_document"))),
      n => files(n.toLowerCase(Locale.ROOT)),
    )
  }

  /** The name of the exception class for an error class, such as `NotFoundException`. */
  def exceptionName(el: ClassView): TargetName =
    TargetName(className(el).concat("Exception"))
}
