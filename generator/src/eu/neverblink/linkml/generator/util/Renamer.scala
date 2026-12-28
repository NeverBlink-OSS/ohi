package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.*

/** Mixin to provide renaming mappings to a generator. These mappings should be bijective with the
  * [[Case.base]] form of names. Used by [[TranslationGenerator]] to generate mappings from a LinkML
  * name to the respective frameworks naming convention.
  */
trait Renamer {
  def className(el: ClassView): TargetName
  def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName
  def slotName(el: SlotView): TargetName
  def typeName(el: TypeView): TargetName
  def enumName(el: EnumView): TargetName
  def permissibleValueName(el: EnumView, pv: PermissibleValue): TargetName
  def functionName(el: FunctionView): TargetName
  def subsetName(el: SubsetView): TargetName = TargetName(el.baseName)
}

object Renamer {

  /** The name, or `ifEmpty` if it is empty, with `_` in front of a leading digit, which no target
    * language allows.
    */
  def validStart(name: String, ifEmpty: String): TargetName = TargetName(
    if name.isEmpty then ifEmpty
    else if Case.isNumeric(name.head) then "_".concat(name)
    else name,
  )
}
