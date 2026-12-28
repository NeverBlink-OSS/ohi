package eu.neverblink.linkml.generator.frictionless

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.runtime.FastUtils.getOrElseFast
import eu.neverblink.linkml.schemaview.{
  ClassView,
  EnumView,
  FunctionView,
  SchemaView,
  SlotView,
  TypeView,
}

/** Names in a Frictionless data package. Fields and permissible values are as in the data. */
final class FrictionlessRenamer(using SchemaView) extends Renamer {
  override def className(el: ClassView): TargetName = {
    // Make classes snake_case instead, as frictionless lowercases resource names
    TargetName(el.cls.alias.getOrElseFast(el.baseName))
  }

  override def slotName(el: SlotView): TargetName = slotDataName(el)

  override def typeName(el: TypeView): TargetName = TargetName(el.aliasedName)

  override def enumName(el: EnumView): TargetName = TargetName(el.aliasedName)

  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    permissibleValueDataName(el, pv)

  override protected def valuesAreData: Boolean = true
}
