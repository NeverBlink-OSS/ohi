package eu.neverblink.linkml.generator.translation

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.*

/** The URIs of the elements. */
final class UriRenamer(using SchemaView) extends Renamer {
  override protected def valuesAreData: Boolean = true

  def className(el: ClassView): TargetName = TargetName(el.uriStr)

  def enumName(el: EnumView): TargetName = TargetName(el.uriStr)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    TargetName(PermissibleValueView(pv, el).uriStr)

  def slotName(el: SlotView): TargetName = TargetName(el.uriStr)

  def typeName(el: TypeView): TargetName = TargetName(el.uriStr)

  def functionName(el: FunctionView): TargetName = TargetName(el.uriStr)
}
