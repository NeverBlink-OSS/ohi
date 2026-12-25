package eu.neverblink.linkml.javabridge

import java.time.DateTimeException
import java.util

/** The fields of a generated Java class, by number.
  *
  * @param className
  *   the name of the Java class
  */
final class Fields(val className: String, fields: Field*) {
  private val all = fields.toArray

  def size: Int = all.length

  def name(field: Int): String = all(field).name

  def isMutable(field: Int): Boolean = all(field).convert.isMutable

  /** Returns the value of a field of the Scala value `source`. */
  def read(field: Int, source: Any): Any = all(field).read(source)

  /** Whether `value` is a list or another value that can change, but still has what the Scala value
    * `original` has. Text such as `03:00:00.000Z` would come out differently if it was converted
    * back. Always false for generated objects, which check their own fields.
    */
  def isUnchanged(field: Int, original: Any, value: Any): Boolean = {
    val convert = all(field).convert
    convert.isMutable && !convert.hasObjects && value != null &&
    (try convert.toJava(original) == value
    catch { case _: (DateTimeException | NumberFormatException) => false })
  }

  def toJava(field: Int, value: Any): Any = all(field).convert.toJava(value)

  /** Converts a value to Scala. A null becomes an empty `Option` or collection.
    *
    * @throws IllegalStateException
    *   if the value is null and the field needs one
    * @throws IllegalArgumentException
    *   if the Scala class can't hold the value
    */
  def toScala(field: Int, value: Any): Any = {
    val f = all(field)
    if (value == null)
      f.convert.whenNull.getOrElse(
        throw IllegalStateException(s"$className needs a value for '${f.name}'"),
      )
    else
      try f.convert.toScala(value)
      catch {
        case e @ (_: IllegalArgumentException | _: ClassCastException) =>
          throw IllegalArgumentException(s"$className.${f.name}: ${e.getMessage}", e)
        case e: IllegalStateException =>
          throw IllegalStateException(s"$className.${f.name}: ${e.getMessage}", e)
      }
  }
}

/** A field of a generated Java class: its Java name, how to read it from a value of the Scala
  * class, and how to convert it.
  */
final class Field private (val name: String, val read: Any => Any, val convert: Convert[Nothing])

object Field {
  def apply[S, V](name: String, read: S => V, convert: Convert[V]): Field =
    new Field(name, read.asInstanceOf[Any => Any], convert)
}

object Fields {
  def nonNull[T](value: T): T = if (value == null) throw cannotWrap(value) else value

  def cannotWrap(value: Any): RuntimeException =
    if (value == null) NullPointerException("can't wrap null")
    else IllegalArgumentException(s"there is no Java class for a ${value.getClass.getName}")
}

/** Finds the constants of a generated Java enum. */
final class Constants[S, J] private (
    name: String,
    byScala: util.HashMap[S, J],
    byValue: util.HashMap[String, J],
) {

  /** Returns the constant for a Scala value. */
  def of(value: S): J = {
    val constant = byScala.get(value)
    if (constant == null) throw Fields.cannotWrap(value) else constant
  }

  /** Returns the constant with the given value in the data. */
  def fromValue(value: Any): J = {
    val constant = byValue.get(value)
    if (constant == null) throw IllegalArgumentException(s"not a value of $name: $value")
    else constant
  }
}

object Constants {

  /** @param name
    *   the name of the enum, for error messages
    */
  def apply[S, J](constants: Array[J])(
      name: String,
      value: J => String,
      toScala: J => S,
  ): Constants[S, J] = {
    val byScala = util.HashMap[S, J]()
    val byValue = util.HashMap[String, J]()
    constants.foreach { c =>
      byScala.put(toScala(c), c)
      byValue.put(value(c), c)
    }
    new Constants(name, byScala, byValue)
  }
}
