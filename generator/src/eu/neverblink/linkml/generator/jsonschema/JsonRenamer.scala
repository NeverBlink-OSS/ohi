package eu.neverblink.linkml.generator.jsonschema

import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.*

/** Names in the JSON form of LinkML data, and in the JSON Schema that describes it. */
class JsonRenamer(using SchemaView) extends Renamer {

  /** The class's key in the JSON Schema `$defs`. Not part of the data. */
  override def className(el: ClassView): TargetName = TargetName(Case.baseToPascal(el.baseName))

  /** The key in `$defs` of a class whose identifier can be left out, as the dict key has it. */
  final def keylessName(cls: TargetName): TargetName =
    TargetName(cls.concat("__identifier_optional"))

  /** The key in `$defs` of the value in the simple dict form of a class. */
  final def simpleDictValueName(cls: TargetName): TargetName =
    TargetName(cls.concat("__simple_dict_value"))

  /** The slot's key in JSON objects. */
  final override def slotName(el: SlotView): DataName = slotDataName(el)

  /** Types are inlined in the JSON Schema, so this name appears nowhere. */
  override def typeName(el: TypeView): TargetName = TargetName(el.name)

  /** The enum's key in the JSON Schema `$defs`. Not part of the data. */
  override def enumName(el: EnumView): TargetName = TargetName(Case.baseToPascal(el.baseName))

  // JSON has no functions, so this is only the name a function is written with in the schema
  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)

  /** The value as it appears in the data. */
  final override protected def valueName(el: EnumView, pv: PermissibleValue): DataName =
    permissibleValueDataName(el, pv)

  final override protected def valuesAreData: Boolean = true
}
