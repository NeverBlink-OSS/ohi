package eu.neverblink.linkml.generator.graphql

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SlotName,
  SlotView,
  TypeView,
}

trait GraphQlRenamer extends Renamer {

  /** Name fixes for GraphQL: no leading digits, no empty names
    * @note
    *   Empty base names are a LinkML error, but this prevents a generator throw
    */
  private def fix(value: String): TargetName = Renamer.validStart(value, "_")

  private def graphQlPascal(baseName: BaseName): TargetName = fix(Case.baseToPascal(baseName))

  override def className(el: ClassView): TargetName = graphQlPascal(el.baseName)

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName =
    slotName(el.derivedAttributes(SlotName(attr.name)))

  override def slotName(el: SlotView): TargetName = fix(el.baseName)

  override def typeName(el: TypeView): TargetName = graphQlPascal(el.baseName)

  override def enumName(el: EnumView): TargetName = graphQlPascal(el.baseName)

  override def functionName(el: FunctionView): TargetName = fix(el.baseName)

  override def permissibleValueName(el: EnumView, pv: PermissibleValue): TargetName =
    permissibleValueName(pv)

  def permissibleValueName(pv: PermissibleValue): TargetName =
    fix(Case.baseToScreamingSnake(Case.base(pv.text)))
}

object GraphQlRenamer extends GraphQlRenamer
