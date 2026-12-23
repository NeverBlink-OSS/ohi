package eu.neverblink.linkml.generator.jsonschema

import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.*

/** Names in the JSON form of LinkML data, and in the JSON Schema that describes it. */
trait JsonRenamer extends Renamer {

  /** The class's key in the JSON Schema `$defs`. Not part of the data. */
  override def className(el: ClassView): TargetName = TargetName(Case.baseToPascal(el.baseName))

  override def classAttributeName(el: ClassView, attr: SlotDefinition): DataName =
    slotName(el.derivedAttributes(SlotName(attr.name)))

  /** The slot's key in JSON objects. */
  override def slotName(el: SlotView): DataName = DataName(el.aliasedName)

  /** Types are inlined in the JSON Schema, so this name appears nowhere. */
  override def typeName(el: TypeView): TargetName = TargetName(el.name)

  /** The enum's key in the JSON Schema `$defs`. Not part of the data. */
  override def enumName(el: EnumView): TargetName = TargetName(Case.baseToPascal(el.baseName))

  // JSON has no functions, so this is only the name a function is written with in the schema
  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)

  /** The value as it appears in the data. */
  override def permissibleValueName(el: EnumView, pv: PermissibleValue): DataName =
    DataName(PermissibleValueView(pv, el).aliasedName)
}

object JsonRenamer extends JsonRenamer
