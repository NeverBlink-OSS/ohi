package eu.neverblink.linkml.generator.frictionless

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.runtime.FastUtils.getOrElseFast
import eu.neverblink.linkml.schemaview.{
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SlotName,
  SlotView,
  TypeView,
}

trait FrictionlessRenamer extends Renamer {
  override def className(el: ClassView): TargetName = {
    // Make classes snake_case instead, as frictionless lowercases resource names
    TargetName(el.cls.alias.getOrElseFast(el.baseName))
  }

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName =
    slotName(el.derivedAttributes(SlotName(attr.name)))

  override def slotName(el: SlotView): TargetName = TargetName(el.aliasedName)

  override def typeName(el: TypeView): TargetName = TargetName(el.aliasedName)

  override def enumName(el: EnumView): TargetName = TargetName(el.aliasedName)

  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)

  override def permissibleValueName(el: EnumView, pv: PermissibleValue): TargetName =
    TargetName(Case.baseToScreamingSnake(Case.base(pv.text)))
}

object FrictionlessRenamer extends FrictionlessRenamer
