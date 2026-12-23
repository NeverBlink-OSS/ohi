package eu.neverblink.linkml.pybridge

import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.immutable.ArraySeq
import scala.collection.mutable.ArrayBuffer
import scala.scalanative.libc.{stdlib, string}
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

import eu.neverblink.linkml.runtime.{
  Curie,
  LocalizedText,
  MultilingualText,
  PlainText,
  Uri,
  UriOrCurie,
}

/** The part of the Python bridge that does not depend on the schema: the handle table, strings,
  * sequences, maps and errors. The generated `<Schema>Bridge` objects build on it.
  *
  * Scala values never cross the C ABI. Python gets a handle instead, a positive number that stands
  * for an entry of the table, and gives it back with [[release]] when it no longer needs it. So a
  * value read from Scala, or passed back to it, is not copied.
  *
  * Not thread-safe: the library is single-threaded, and the Python side holds the GIL during every
  * call.
  */
object Bridge {

  // The handle table

  private val table = ArrayBuffer[AnyRef](null) // Handle 0 is "no value"
  private var free = new Array[Int](16)
  private var freeCount = 0

  /** A new handle for [[value]], which keeps it alive until [[release]]. */
  def handle(value: Any): CLongLong = {
    val ref = value.asInstanceOf[AnyRef]
    if freeCount > 0 then {
      freeCount -= 1
      val index = free(freeCount)
      table(index) = ref
      index.toLong
    } else {
      table += ref
      (table.length - 1).toLong
    }
  }

  /** The value of a handle, cast to what the generated code expects. A handle of another class
    * fails with a `ClassCastException`, which reaches Python as an error.
    */
  inline def get[T](h: CLongLong): T = value(h).asInstanceOf[T]

  def value(h: CLongLong): AnyRef = {
    if h <= 0 || h >= table.length then throw new IllegalArgumentException(s"Bad handle $h")
    val v = table(h.toInt)
    if v == null then throw new IllegalArgumentException(s"Released handle $h")
    v
  }

  @exported("pybridge_release")
  def release(h: CLongLong): Unit =
    if h > 0 && h < table.length && table(h.toInt) != null then {
      table(h.toInt) = null
      if freeCount == free.length then free = java.util.Arrays.copyOf(free, free.length * 2)
      free(freeCount) = h.toInt
      freeCount += 1
    }

  /** How many handles are live, for tests that check nothing leaks. */
  @exported("pybridge_live_handles")
  def liveHandles(): CLongLong = (table.length - 1 - freeCount).toLong

  /** Probes for measuring the cost of a call: one that does nothing, one that looks up a handle. */
  @exported("pybridge_probe_noop")
  def probeNoop(h: CLongLong): CLongLong = h

  @exported("pybridge_probe_lookup")
  def probeLookup(h: CLongLong): CLongLong = if value(h) eq null then 0L else 1L

  // Strings

  /** UTF-8 bytes from Python, with their length, so they may hold NUL. */
  def utf8(ptr: Ptr[Byte], len: CSize): String =
    if ptr == null then null
    else {
      val n = len.toInt
      val bytes = new Array[Byte](n)
      if n > 0 then string.memcpy(bytes.at(0), ptr, len)
      new String(bytes, UTF_8)
    }

  // A string goes back to Python through one buffer, valid until the next call. Python copies it
  // at once, so there is nothing to free.
  private var buffer: Ptr[Byte] = null
  private var capacity = 0

  /** [[value]] as UTF-8 in the shared buffer, with its length in `*len`. NULL for a null string. */
  def returnString(value: String, len: Ptr[CSize]): Ptr[Byte] =
    if value == null then {
      !len = 0.toUSize
      null
    } else {
      val bytes = value.getBytes(UTF_8)
      val n = bytes.length
      if n + 1 > capacity then {
        capacity = math.max(n + 1, math.max(64, capacity * 2))
        buffer = stdlib.realloc(buffer, capacity.toUSize)
        if buffer == null then throw new OutOfMemoryError("string buffer")
      }
      if n > 0 then string.memcpy(buffer, bytes.at(0), n.toUSize)
      buffer(n) = 0.toByte
      !len = n.toUSize
      buffer
    }

  // Numbers

  /** A Python int as a Scala `Int`, which the generated classes use for `integer`. */
  def toInt(v: Long): Int =
    if v.toInt.toLong != v then
      throw new ArithmeticException(s"$v does not fit in a 32-bit integer")
    else v.toInt

  def asInt(v: Any): Int = v match {
    case i: Int => i
    case l: Long => toInt(l)
    case other => throw new ClassCastException(s"Expected an integer, got $other")
  }

  def asLong(v: Any): Long = v match {
    case i: Int => i.toLong
    case l: Long => l
    case other => throw new ClassCastException(s"Expected an integer, got $other")
  }

  def asDouble(v: Any): Double = v match {
    case d: Double => d
    case f: Float => floatToDouble(f)
    case i: Int => i.toDouble
    case l: Long => l.toDouble
    case other => throw new ClassCastException(s"Expected a number, got $other")
  }

  /** A `Float`, which the generated classes use for LinkML's `float`, as the double of its shortest
    * decimal text: 1.2f becomes 1.2, not 1.2000000476837158. It goes back as the same `Float`.
    */
  def floatToDouble(f: Float): Double = java.lang.Float.toString(f).toDouble

  def asBoolean(v: Any): Boolean = v match {
    case b: Boolean => b
    case other => throw new ClassCastException(s"Expected a boolean, got $other")
  }

  // Values that cross as text

  /** A URI or a CURIE from its text. Without the prefixes of the schema, a CURIE is text that looks
    * like one and not like a full URI.
    */
  def uriOrCurie(text: String): UriOrCurie =
    if UriOrCurie.isCurie(text) && !UriOrCurie.isFullUri(text) then Curie(text) else Uri(text)

  /** The value of a union of types from its JSON text. [[flags]] says which kinds of value the
    * union takes: `s` strings, `i` integers, `f` floats, `d` doubles, `n` decimals, `b` booleans.
    */
  def union(text: String, flags: String): Any = {
    def no(): Nothing = throw new IllegalArgumentException(s"$text is not a value of this union")
    Json.parse(text) match {
      case s: String if flags.contains('s') => s
      case b: Boolean if flags.contains('b') => b
      case l: Long =>
        if flags.contains('i') && l.toInt.toLong == l then l.toInt
        else if flags.contains('n') then BigDecimal(l)
        else if flags.contains('d') then l.toDouble
        else if flags.contains('f') then l.toFloat
        else no()
      case d: BigDecimal =>
        if flags.contains('n') then d
        else if flags.contains('d') then d.toDouble
        else if flags.contains('f') then d.toFloat
        else no()
      case _ => no()
    }
  }

  /** A string, number or boolean as JSON text. */
  def json(value: Any): String = Json.write(value)

  /** A language string from its JSON text: a string, or an object of language tags to strings. */
  def localizedText(text: String): LocalizedText = Json.parse(text) match {
    case s: String => PlainText(s)
    case m: Map[?, ?] =>
      MultilingualText(m.map {
        case (k: String, v: String) => k -> v
        case (k, v) => throw new IllegalArgumentException(s"$k: $v is not a string")
      })
    case _ => throw new IllegalArgumentException(s"$text is not a language string")
  }

  def localizedJson(value: LocalizedText): String = value match {
    case PlainText(s) => Json.write(s)
    case MultilingualText(m) => Json.write(m)
  }

  // Sequences: a list field, or a list built in Python, is an IndexedSeq behind a handle

  def seq(h: CLongLong): IndexedSeq[Any] = get[IndexedSeq[Any]](h)

  /** A handle for the values of a `Seq` field. Indexing it from Python has to be cheap, so a `List`
    * is copied into a `Vector` first, in Scala.
    */
  def seqHandle(values: Seq[?]): CLongLong = handle(values match {
    case indexed: IndexedSeq[?] => indexed
    case other => other.toVector
  })

  /** The values of the handle as `Seq[Double]`, without copying when they are already doubles. */
  def doubles(h: CLongLong): Seq[Double] = seq(h) match {
    case d: ArraySeq.ofDouble => d
    case other => other.map(asDouble)
  }

  def floats(h: CLongLong): Seq[Float] = seq(h).map(v => asDouble(v).toFloat)
  def ints(h: CLongLong): Seq[Int] = seq(h) match {
    case i: ArraySeq.ofInt => i
    case other => other.map(asInt)
  }
  def longs(h: CLongLong): Seq[Long] = seq(h) match {
    case l: ArraySeq.ofLong => l
    case other => other.map(asLong)
  }
  def booleans(h: CLongLong): Seq[Boolean] = seq(h).map(asBoolean)
  def strings(h: CLongLong): Seq[String] = seq(h).map(_.asInstanceOf[String])
  def objects[T](h: CLongLong): Seq[T] = seq(h).map(_.asInstanceOf[T])

  @exported("pybridge_seq_len")
  def seqLen(h: CLongLong): CLongLong = seq(h).length.toLong

  @exported("pybridge_seq_obj")
  def seqObj(h: CLongLong, i: CLongLong): CLongLong = handle(seq(h)(i.toInt))

  @exported("pybridge_seq_i64")
  def seqI64(h: CLongLong, i: CLongLong): CLongLong = asLong(seq(h)(i.toInt))

  @exported("pybridge_seq_f64")
  def seqF64(h: CLongLong, i: CLongLong): CDouble = asDouble(seq(h)(i.toInt))

  @exported("pybridge_seq_bool")
  def seqBool(h: CLongLong, i: CLongLong): CInt = if asBoolean(seq(h)(i.toInt)) then 1 else 0

  @exported("pybridge_seq_str")
  def seqStr(h: CLongLong, i: CLongLong, len: Ptr[CSize]): Ptr[Byte] =
    returnString(seq(h)(i.toInt).asInstanceOf[String], len)

  /** Copy `n` values from index `start` into `out`, in one call instead of one per value. */
  @exported("pybridge_seq_copy_f64")
  def seqCopyF64(h: CLongLong, start: CLongLong, n: CLongLong, out: Ptr[CDouble]): Unit =
    seq(h) match {
      case d: ArraySeq.ofDouble =>
        if n > 0 then
          string.memcpy(
            out,
            d.unsafeArray.asInstanceOf[Array[Double]].at(start.toInt),
            (n * 8).toUSize,
          )
      case other =>
        var i = 0
        while i < n do {
          out(i) = asDouble(other(start.toInt + i))
          i += 1
        }
    }

  @exported("pybridge_seq_copy_i64")
  def seqCopyI64(h: CLongLong, start: CLongLong, n: CLongLong, out: Ptr[CLongLong]): Unit = {
    val values = seq(h)
    var i = 0
    while i < n do {
      out(i) = asLong(values(start.toInt + i))
      i += 1
    }
  }

  @exported("pybridge_seq_from_f64")
  def seqFromF64(values: Ptr[CDouble], n: CLongLong): CLongLong = {
    val array = new Array[Double](n.toInt)
    if n > 0 then string.memcpy(array.at(0), values, (n * 8).toUSize)
    handle(ArraySeq.unsafeWrapArray(array))
  }

  @exported("pybridge_seq_from_i64")
  def seqFromI64(values: Ptr[CLongLong], n: CLongLong): CLongLong = {
    val array = new Array[Long](n.toInt)
    if n > 0 then string.memcpy(array.at(0), values, (n * 8).toUSize)
    handle(ArraySeq.unsafeWrapArray(array))
  }

  @exported("pybridge_seq_from_bool")
  def seqFromBool(values: Ptr[Byte], n: CLongLong): CLongLong =
    handle(ArraySeq.unsafeWrapArray(Array.tabulate(n.toInt)(i => values(i) != 0)))

  @exported("pybridge_seq_from_handles")
  def seqFromHandles(handles: Ptr[CLongLong], n: CLongLong): CLongLong =
    handle(Vector.tabulate(n.toInt)(i => value(handles(i))))

  @exported("pybridge_seq_from_strs")
  def seqFromStrs(ptrs: Ptr[Ptr[Byte]], lens: Ptr[CSize], n: CLongLong): CLongLong =
    handle(Vector.tabulate(n.toInt)(i => utf8(ptrs(i), lens(i))))

  // Maps: the keys in a fixed order, so Python can go through them by index

  final class MapView(val map: Map[String, Any]) {
    val keys: IndexedSeq[String] = map.keys.toVector
    lazy val values: IndexedSeq[Any] = keys.map(map)
  }

  def mapHandle(map: Map[String, ?]): CLongLong = handle(new MapView(map))

  def map(h: CLongLong): Map[String, Any] = get[MapView](h).map

  /** A map from Python: the keys and the values as two sequences of the same length. */
  @exported("pybridge_map_from")
  def mapFrom(keys: CLongLong, values: CLongLong): CLongLong = {
    val k = seq(keys)
    val v = seq(values)
    if k.length != v.length then throw new IllegalArgumentException("keys and values differ")
    handle(new MapView(k.iterator.map(_.asInstanceOf[String]).zip(v.iterator).toMap))
  }

  @exported("pybridge_map_keys")
  def mapKeys(h: CLongLong): CLongLong = handle(get[MapView](h).keys)

  @exported("pybridge_map_values")
  def mapValues(h: CLongLong): CLongLong = handle(get[MapView](h).values)

  @exported("pybridge_map_index")
  def mapIndex(h: CLongLong, key: Ptr[Byte], len: CSize): CLongLong =
    get[MapView](h).keys.indexOf(utf8(key, len)).toLong

  // Any value

  @exported("pybridge_equals")
  def equals(a: CLongLong, b: CLongLong): CInt = if value(a) == value(b) then 1 else 0

  @exported("pybridge_hash")
  def hash(h: CLongLong): CLongLong = value(h).hashCode.toLong

  @exported("pybridge_to_string")
  def toString(h: CLongLong, len: Ptr[CSize]): Ptr[Byte] = returnString(value(h).toString, len)

  // Errors

  /** Report a failure: `*code` is the position of the error class in the function's `errors`,
    * counted from 1, or -1 for any other exception. `*error` is a handle for the error value or the
    * exception.
    */
  def fail(code: Ptr[CInt], error: Ptr[CLongLong], c: Int, value: Any): Unit = {
    !code = c
    !error = handle(value)
  }

  def ok(code: Ptr[CInt], error: Ptr[CLongLong]): Unit = {
    !code = 0
    !error = 0L
  }

  @exported("pybridge_error_message")
  def errorMessage(h: CLongLong, len: Ptr[CSize]): Ptr[Byte] = {
    val message = value(h) match {
      case t: Throwable =>
        val m = t.getMessage
        val name = t.getClass.getName
        if m == null then name else s"$name: $m"
      case other => other.toString
    }
    returnString(message, len)
  }
}
