package eu.neverblink.linkml.generator.translation

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.*

/** The names of the elements in strict snake_case, which other names are made from. */
final class BaseRenamer(using SchemaView) extends Renamer {
  override protected def valuesAreData: Boolean = true

  override def className(el: ClassView): TargetName = TargetName(el.baseName)

  override def slotName(el: SlotView): TargetName = TargetName(el.baseName)

  override def typeName(el: TypeView): TargetName = TargetName(el.baseName)

  override def enumName(el: EnumView): TargetName = TargetName(el.baseName)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    TargetName(Case.base(pv.text))

  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)
}
