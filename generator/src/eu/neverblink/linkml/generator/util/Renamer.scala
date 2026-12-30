package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** The names of the elements of one schema in the output of a generator. A generator takes all
  * names from its renamer and doesn't change them, so that the dictionary of
  * [[TranslationGenerator]] has the same names as the output.
  *
  * A slot and a permissible value have two names: the one in the output, and the one in the data
  * that the output describes ([[slotDataName]], [[permissibleValueDataName]]). For example, Java
  * has the constant `IN_ACTIVE` for the value `in-active`.
  *
  * The names don't depend on the generator's options, such as pruning.
  */
abstract class Renamer(using protected val sv: SchemaView) {
  def className(el: ClassView): TargetName

  /** The name of a slot in a class. */
  def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName =
    slotName(el.derivedAttributes(SlotName(attr.name)))

  def slotName(el: SlotView): TargetName
  def typeName(el: TypeView): TargetName
  def enumName(el: EnumView): TargetName
  def functionName(el: FunctionView): TargetName
  def subsetName(el: SubsetView): TargetName = TargetName(el.baseName)

  /** The name of a permissible value. Values of one enum with the same [[valueName]], such as `g`
    * and `[g]`, get underscores at the end until they differ, unless [[valuesAreData]].
    */
  final def permissibleValueName(el: EnumView, pv: PermissibleValue): TargetName =
    if valuesAreData then valueName(el, pv)
    else
      valueNames.getOrElseUpdate(
        el.name, {
          val names = Renamer.distinct(el._enum.permissibleValues.values)(valueName(el, _))
          names.map((v, name) => ValueText(v.text) -> name).toMap
        },
      ).getOrElse(ValueText(pv.text), valueName(el, pv))

  private val valueNames = mutable.HashMap.empty[EnumName, Map[ValueText, TargetName]]

  /** The name of a permissible value from the value alone. */
  protected def valueName(el: EnumView, pv: PermissibleValue): TargetName

  /** Whether the output has the values as they are in data, so that their names can't change. */
  protected def valuesAreData: Boolean = false

  /** The key of a slot in serialized data. */
  final def slotDataName(el: SlotView): DataName = DataName(el.aliasedName)

  /** A permissible value in serialized data. */
  final def permissibleValueDataName(el: EnumView, pv: PermissibleValue): DataName =
    DataName(PermissibleValueView(pv, el).aliasedName)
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

  /** Each item with its name. A name that an earlier item has gets underscores at the end until it
    * is free.
    */
  def distinct[A](items: Iterable[A])(nameOf: A => TargetName): Seq[(A, TargetName)] = {
    val taken = mutable.HashSet.empty[String]
    items.iterator.map(item => item -> free(nameOf(item), n => !taken.add(n))).toSeq
  }

  /** The name, with underscores at the end until it isn't `taken`. */
  def free(name: TargetName, taken: String => Boolean): TargetName =
    if taken(name) then free(TargetName(name.concat("_")), taken) else name

  /** The name of a helper, with underscores at the end until it isn't `taken`. */
  def helper(name: String, taken: String => Boolean): TargetName = free(TargetName(name), taken)
}
