package eu.neverblink.linkml.javabridge

import eu.neverblink.linkml.runtime.*

import java.time.format.DateTimeFormatter
import java.time.{LocalDate, OffsetDateTime, OffsetTime}
import java.util
import java.util.Optional
import scala.collection.immutable.{AbstractMap, AbstractSeq, ArraySeq, SeqMap}
import scala.jdk.CollectionConverters.*

/** The helpers that the generated builders call. Experimental.
  *
  * Several helpers take a value of any type and return it as a `T`. The JVM has the same class for
  * both types, such as `Int` and `Integer` as type arguments, and the generator only uses them for
  * such types.
  */
object JavaBridge {

  // --- Java to Scala ---

  // A null is an empty value here. `field` is the name of the field, for error messages.

  def option[T](value: Optional[?] | Null): Option[T] =
    if ((value ne null) && value.isPresent) Some(value.get.asInstanceOf[T]) else None

  /** Returns a boxed number. */
  def nullable[T](value: Any): Option[T] =
    if (isNull(value)) None else Some(value.asInstanceOf[T])

  /** Returns a copy of `values`. */
  def seq[T](values: util.Collection[?] | Null, field: String): Seq[T] =
    if ((values eq null) || values.isEmpty) Nil
    else {
      val array = values.toArray
      array.foreach(element(_, field))
      ArraySeq.unsafeWrapArray(array).asInstanceOf[Seq[T]]
    }

  /** Returns `values`, which is null if Java code passes a null array. */
  def varargs[T](values: Seq[T] | Null, field: String): Seq[T] =
    if (values eq null) Nil
    else {
      values.foreach(element(_, field))
      values
    }

  /** Returns the entries of `values`, in the same order. */
  def dict[T](values: util.Map[String, ? <: T] | Null, field: String): Map[String, T] =
    if ((values eq null) || values.isEmpty) Map.empty
    else {
      val entries = util.LinkedHashMap[String, T](values)
      entries.forEach { (k, v) =>
        element(k, field)
        element(v, field)
      }
      LinkedMap[T](entries)
    }

  /** Returns a map with an entry per element of `values`, in the same order. */
  def dictBy[T](values: util.Collection[? <: T] | Null, field: String)(
      key: T => String,
  ): Map[String, T] =
    if ((values eq null) || values.isEmpty) Map.empty
    else {
      val entries = util.LinkedHashMap[String, T](capacity(values.size))
      values.forEach(v => entries.put(key(element(v, field)), v))
      new LinkedMap(entries)
    }

  // --- The lists and maps of a builder ---

  /** Adds `value` to `values`, which may be null, and returns the result. Changes `values` if an
    * earlier call returned it, and copies it otherwise.
    */
  def add[T](values: Seq[T], value: T): Seq[T] = {
    val buffer = values match {
      case buffer: (SeqBuffer[T] @unchecked) => buffer
      case _ => new SeqBuffer(values)
    }
    buffer.add(value)
    buffer
  }

  /** Adds an entry to `values`, in the same way as [[add]]. */
  def put[T](values: Map[String, T], key: String, value: T): Map[String, T] = {
    val buffer = values match {
      case buffer: (LinkedMap[T] @unchecked) if buffer.isOpen => buffer
      case _ =>
        val entries = util.LinkedHashMap[String, T]()
        if (values ne null) values.foreachEntry((k, v) => entries.put(k, v))
        val copy = new LinkedMap(entries)
        copy.isOpen = true
        copy
    }
    buffer.entries.put(key, value)
    buffer
  }

  /** Returns the values of a builder's list. Later calls to [[add]] don't change the result. */
  def toSeq[T](values: Seq[T]): Seq[T] = values match {
    case buffer: (SeqBuffer[T] @unchecked) => buffer.result()
    case _ => values
  }

  /** Returns the entries of a builder's map. Later calls to [[put]] don't change the result. */
  def toMap[T](values: Map[String, T]): Map[String, T] = values match {
    case buffer: (LinkedMap[T] @unchecked) if buffer.isOpen =>
      // The next `put` copies the entries, so the new map can share them
      buffer.isOpen = false
      new LinkedMap(buffer.entries)
    case _ => values
  }

  /** The capacity of a hash map that holds `size` entries without growing. */
  private def capacity(size: Int): Int = (size / 0.75f).toInt + 1

  // --- Values ---

  def isNull(value: Any): Boolean = value.asInstanceOf[AnyRef] eq null

  def nonNull[T](value: T, field: String): T = {
    if (isNull(value)) throw new NullPointerException(s"'$field' can't be null")
    value
  }

  /** Returns `value`, an element of a list or map. */
  def element[T](value: T, field: String): T = {
    if (isNull(value)) throw new NullPointerException(s"'$field' can't contain null")
    value
  }

  /** Whether a field that has to be set has no value. */
  def isMissing(value: Any): Boolean = isNull(value) || value == None

  def missing(className: String, field: String): IllegalStateException =
    IllegalStateException(s"$className needs a value for '$field'")

  /** Returns a [[Uri]] if `text` is a full URI, such as `https://example.org/a`, and a [[Curie]]
    * otherwise.
    */
  def uriOrCurie(text: String): UriOrCurie =
    if (UriOrCurie.isFullUri(text)) Uri(text) else Curie(text)

  def date(value: LocalDate): LinkmlDate = LinkmlDate(value.toString)

  def time(value: OffsetTime): LinkmlTime =
    LinkmlTime(DateTimeFormatter.ISO_OFFSET_TIME.format(value))

  def dateTime(value: OffsetDateTime): LinkmlDateTime =
    LinkmlDateTime(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(value))

  /** Returns the key in a map for a value with the identifier `id`. */
  def keyText(id: Any): String = id match {
    case Some(value) => keyText(value)
    case None => throw IllegalArgumentException("a value without an identifier needs a key")
    case value: UriOrCurie => value.original
    case LinkmlDate(value) => value
    case LinkmlTime(value) => value
    case LinkmlDateTime(value) => value
    case Reference(value) => value
    case value => String.valueOf(value)
  }
}

/** A growing list in a builder, which starts with `initial` unless that is null.
  *
  * It is mutable, although it extends the immutable `Seq`, so it must not leave the builder. This
  * way the builder can hold it in a field of type `Seq`, and return all other lists as they are,
  * without a cast. That matters for classes with many lists.
  */
private final class SeqBuffer[T](initial: Seq[T] | Null) extends AbstractSeq[T] {
  private var elements: Array[AnyRef] = new Array[AnyRef](8)
  private var count = 0
  if (initial ne null) initial.foreach(add)

  def add(value: T): Unit = {
    if (count == elements.length) elements = util.Arrays.copyOf(elements, count * 2)
    elements(count) = value.asInstanceOf[AnyRef]
    count += 1
  }

  /** Returns a copy of the elements. */
  def result(): Seq[T] =
    ArraySeq.unsafeWrapArray(util.Arrays.copyOf(elements, count)).asInstanceOf[Seq[T]]

  override def length: Int = count

  override def apply(index: Int): T = elements(index).asInstanceOf[T]

  override def iterator: Iterator[T] = elements.iterator.take(count).asInstanceOf[Iterator[T]]
}

/** A map in the order of `entries`. Much faster to build than Scala's `VectorMap`.
  *
  * It is immutable once it leaves the builder. Only [[JavaBridge.put]] changes `entries`, and only
  * while [[isOpen]].
  */
private final class LinkedMap[T](val entries: util.LinkedHashMap[String, T])
    extends AbstractMap[String, T] {

  /** Whether this is a map in a builder that [[JavaBridge.put]] can change. */
  var isOpen = false

  override def get(key: String): Option[T] = Option(entries.get(key))

  override def contains(key: String): Boolean = entries.containsKey(key)

  override def size: Int = entries.size

  override def knownSize: Int = entries.size

  override def isEmpty: Boolean = entries.isEmpty

  override def iterator: Iterator[(String, T)] =
    entries.entrySet.iterator.asScala.map(e => (e.getKey, e.getValue))

  override def foreachEntry[U](f: (String, T) => U): Unit = entries.forEach((k, v) => f(k, v))

  // `SeqMap` makes a series of changes without copying every entry each time
  override def removed(key: String): Map[String, T] = SeqMap.from(this).removed(key)

  override def updated[V >: T](key: String, value: V): Map[String, V] =
    SeqMap.from[String, V](this).updated(key, value)
}
