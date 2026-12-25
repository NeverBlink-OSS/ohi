package eu.neverblink.linkml.runtime.walk

/** A kind of value in the classes of a schema, such as a URI, a reference to a class, or an object
  * of a class. The generated code has one for each kind in the schema.
  *
  * It tells apart types that are the same at run time, such as `Reference[ClassDefinition]` and
  * `Reference[SlotDefinition]`.
  *
  * @param name
  *   the Scala type of the values, for messages
  * @param index
  *   the position of this kind among the kinds of the schema, from 0
  * @tparam T
  *   the type of the values
  */
final class ValueKind[T](val name: String, val index: Int) {

  /** The bit of this kind in a set of kinds. The kinds from the 64th on share the last bit. That is
    * safe because the bits only decide which parts of a value to skip.
    */
  def bit: Long = ValueKind.bit(index)

  override def toString: String = name
}

object ValueKind {

  /** Returns the [[ValueKind.bit]] of the kind at `index`. */
  def bit(index: Int): Long = 1L << math.min(index, 63)
}
