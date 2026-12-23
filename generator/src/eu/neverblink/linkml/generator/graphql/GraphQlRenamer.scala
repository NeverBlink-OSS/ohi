package eu.neverblink.linkml.generator.graphql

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

final class GraphQlRenamer(using SchemaView) extends Renamer {

  /** Name fixes for GraphQL: no leading digits, no empty names
    * @note
    *   Empty base names are a LinkML error, but this prevents a generator throw
    */
  private def fix(value: String): TargetName = Renamer.validStart(value, "_")

  private def graphQlPascal(baseName: BaseName): TargetName = fix(Case.baseToPascal(baseName))

  override def className(el: ClassView): TargetName = graphQlPascal(el.baseName)

  override def slotName(el: SlotView): TargetName = fix(el.baseName)

  override def typeName(el: TypeView): TargetName = graphQlPascal(el.baseName)

  override def enumName(el: EnumView): TargetName = graphQlPascal(el.baseName)

  override def functionName(el: FunctionView): TargetName = fix(el.baseName)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    fix(Case.baseToScreamingSnake(Case.base(pv.text)))

  /** The name of the interface of a class that also has an object type. */
  def interfaceName(cls: ClassView): TargetName = TargetName(className(cls).concat("Interface"))
}
