package eu.neverblink.linkml.jsbridge

import scala.collection.immutable.VectorMap
import scala.collection.mutable
import scala.scalajs.js
import scala.scalajs.js.annotation.JSGlobal

/** The JS `Map`, as a class that [[Dict]] can extend. */
@js.native
@JSGlobal("Map")
private[jsbridge] class NativeMap extends js.Object {
  def get(key: Any): Any = js.native
  def set(key: Any, value: Any): Unit = js.native
  def delete(key: Any): Boolean = js.native
  def clear(): Unit = js.native
}

@js.native
@JSGlobal("WeakMap")
private[jsbridge] class NativeWeakMap extends js.Object {
  def get(key: Any): Any = js.native
  def set(key: Any, value: Any): Unit = js.native
}

/** A JS `Map` that JS code cannot change. */
private[jsbridge] final class Dict extends NativeMap {
  override def set(key: Any, value: Any): Unit = readOnly()
  override def delete(key: Any): Boolean = readOnly()
  override def clear(): Unit = readOnly()

  private def readOnly(): Nothing =
    Errors.typeError("This Map is read-only. Copy it first: new Map(map)")
}

/** Keeps the JS form of a Scala value for as long as the value exists, so that reading a field
  * twice returns the same JS object.
  */
private[jsbridge] object Cached {
  private val values = NativeWeakMap()

  def apply(value: Any)(make: => Any): Any = {
    val known = values.get(value)
    if !js.isUndefined(known) then known
    else {
      val made = make
      values.set(value, made)
      made
    }
  }
}

/** Converts between Scala collections, and JS arrays and Maps.
  *
  * Scala collections cannot change, so their JS form is made on the first read and then reused. An
  * array or Map that came from Scala goes back as the collection it was made from.
  */
private[jsbridge] object Collections {
  private final class Source(val collection: Any, val element: Convert[?])

  /** From each array or Map made here to its [[Source]]. */
  private val sources = NativeWeakMap()

  private val emptyArray: js.Array[Any] = {
    val array = js.Array[Any]()
    Plain.freeze(array)
    array
  }

  // The name that Node prints
  JsClass.hidden(js.constructorOf[Dict], "name", "Dict")

  private val emptyDict = new Dict

  /** Returns the collection that `value` was made from, if its elements are of the right type. */
  private def sourceOf(value: Any, element: Convert[?]): Any =
    sources.get(value) match {
      case s: Source if s.element eq element => s.collection
      case _ => null
    }

  def array[A](values: Seq[A], element: Convert[A]): Any =
    if values.isEmpty then emptyArray
    else
      Cached(values) {
        val array = js.Array[Any]()
        values.foreach(v => array.push(element.toJs(v)))
        Plain.freeze(array)
        sources.set(array, Source(values, element))
        array
      }

  def dict[A](values: Map[String, A], element: Convert[A]): Any =
    if values.isEmpty then emptyDict
    else
      Cached(values) {
        val dict = new Dict
        val set = js.Dynamic.global.Map.prototype.set
        values.foreachEntry((k, v) => set.call(dict, k, element.toJs(v).asInstanceOf[js.Any]))
        sources.set(dict, Source(values, element))
        dict
      }

  /** Returns the values of a JS iterable, such as an array or `map.values()`. */
  def seq[A](value: Any, element: Convert[A], where: String, json: Boolean): Seq[A] = {
    if !isIterable(value) then Errors.expected(where, "an array", value)
    val source = sourceOf(value, element)
    if source != null then source.asInstanceOf[Seq[A]]
    else {
      val out = Vector.newBuilder[A]
      js.Array.from(value.asInstanceOf[js.Iterable[Any]])
        .foreach(v => out += element.fromJs(v, where, json))
      out.result()
    }
  }

  /** Returns the entries of a JS `Map` or a plain object, or the values of an iterable by their
    * identifiers.
    */
  def map[A](
      value: Any,
      element: ObjectConvert[A],
      where: String,
      json: Boolean,
  ): Map[String, A] = {
    val source = if Plain.isReference(value) then sourceOf(value, element) else null
    if source != null then source.asInstanceOf[Map[String, A]]
    else {
      val out = VectorMap.newBuilder[String, A]
      val seen = mutable.HashSet.empty[String]
      if js.special.instanceof(value, js.constructorOf[NativeMap]) then
        js.Array.from(value.asInstanceOf[js.Iterable[js.Array[Any]]]).foreach { entry =>
          val key = Convert.string.fromJs(entry(0), where, json)
          out += key -> element.fromEntry(key, entry(1), where, json)
        }
      else if isIterable(value) then
        js.Array.from(value.asInstanceOf[js.Iterable[Any]]).foreach { v =>
          val a = element.fromJs(v, where, json)
          val key = element.keyOf(a, where)
          if !seen.add(key) then Errors.typeError(s"$where: two objects have the identifier '$key'")
          out += key -> a
        }
      else if Plain.isObject(value) then
        Plain.entries(value).foreach { (key, v) =>
          out += key -> element.fromEntry(key, v, where, json)
        }
      else Errors.expected(where, "a Map, an object or an array", value)
      out.result()
    }
  }

  private def isIterable(value: Any): Boolean =
    Plain.isReference(value) && Plain.has(value, js.Symbol.iterator)
}
