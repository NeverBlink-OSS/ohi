package eu.neverblink.linkml.pybridge

import java.nio.charset.StandardCharsets.UTF_8

import scala.collection.immutable.ArraySeq
import scala.reflect.ClassTag
import scala.collection.mutable.ArrayBuffer
import scala.scalanative.libc.{stdlib, string}
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

import eu.neverblink.linkml.runtime.{
  LinkmlAny,
  LocalizedText,
  MultilingualText,
  PlainText,
  PrefixMap,
  UriOrCurie,
}
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, NodeJson}

/** The calling thread's error state, in `pybridge_scope.c`. */
@extern
private object ThreadError {

  /** Stores `h` as the error and sets the flag. Returns the handle it replaces, or 0. */
  def pybridge_error_store(h: CLongLong): CLongLong = extern

  /** Returns the error handle, or 0, and clears it and the flag. */
  def pybridge_error_take(): CLongLong = extern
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

  // A handle has the table index in its low 32 bits and the entry's generation in its high 32
  // bits. Releasing an entry increments its generation, so a stale handle is refused instead of
  // reaching the value that reused the entry.

  private val table = ArrayBuffer[AnyRef](null) // Index 0 is never used: handle 0 is "no value"
  private var generations = new Array[Int](16)
  private var free = new Array[Int](16)
  private var freeCount = 0

  private inline def indexOf(h: CLongLong): Int = (h & 0xffffffffL).toInt
  private inline def generationOf(h: CLongLong): Int = (h >>> 32).toInt

  /** Returns true if `h` is a handle that has not been released. */
  private def live(h: CLongLong): Boolean = {
    val index = indexOf(h)
    h > 0 && index > 0 && index < table.length && generations(index) == generationOf(h) &&
    table(index) != null
  }

  /** Stores `value` in the table and returns a new handle for it. The value stays alive until
    * [[release]].
    */
  def handle(value: Any): CLongLong = {
    val ref = value.asInstanceOf[AnyRef]
    val index =
      if freeCount > 0 then {
        freeCount -= 1
        free(freeCount)
      } else {
        table += null
        if table.length > generations.length then
          generations = java.util.Arrays.copyOf(generations, generations.length * 2)
        generations(table.length - 1) = 1
        table.length - 1
      }
    table(index) = ref
    (generations(index).toLong << 32) | index.toLong
  }

  /** Returns the value of handle `h`, cast to `T`. A handle of another class fails with a
    * `ClassCastException`, which reaches Python as a `BridgeError`.
    */
  inline def get[T](h: CLongLong): T = value(h).asInstanceOf[T]

  def value(h: CLongLong): AnyRef = {
    if !live(h) then
      throw new IllegalArgumentException(
        if h == 0 then "Bad handle 0" else s"Released or unknown handle $h",
      )
    table(indexOf(h))
  }

  /** Releases a handle. A handle that is not live is ignored, so releasing twice frees nothing. */
  @exported("pybridge_release")
  def release(h: CLongLong): Unit =
    if live(h) then {
      val index = indexOf(h)
      table(index) = null
      // Generations stay positive, so a handle is never negative or 0
      generations(index) = if generations(index) == Int.MaxValue then 1 else generations(index) + 1
      if freeCount == free.length then free = java.util.Arrays.copyOf(free, free.length * 2)
      free(freeCount) = index
      freeCount += 1
    }

  // Errors of exports without error parameters, such as getters. Scala Native aborts the process
  // when an exception leaves an exported function, so [[guard]] catches the exception, stores it
  // and sets a flag in C memory. Python checks the flag after the call and, if it is set, gets the
  // exception with [[takeError]] and raises it. The flag and the exception are per thread
  // (`pybridge_error_flag` in `pybridge_scope.c` returns the flag's address).

  /** Stores `t` as the calling thread's error and sets its error flag. */
  private def storeError(t: Throwable): Unit = {
    val old = ThreadError.pybridge_error_store(handle(t))
    if old != 0 then release(old)
  }

  /** Returns a handle for the exception of the last failed export on the calling thread, to pass to
    * [[errorMessage]], and clears the error flag.
    */
  @exported("pybridge_take_error")
  def takeError(): CLongLong = {
    val h = ThreadError.pybridge_error_take()
    if h != 0 then h else handle(new IllegalStateException("no error"))
  }

  /** Runs the body of an export. On an exception, stores it for Python, sets the error flag and
    * returns `zero`.
    */
  inline def guard[T](zero: T)(inline body: T): T =
    try body
    catch {
      case t: Throwable =>
        storeError(t)
        zero
    }

  /** The version of the `pybridge_*` exports and of what they mean, such as the layout of a handle.
    * Bump it with every change that breaks a caller, and `RUNTIME_ABI_VERSION` in `linkml_bridge`
    * and `PB_RUNTIME_ABI_VERSION` in `pybridge_cext.h` with it. They refuse a library of another
    * version on loading it. (The exports of each schema are checked by a fingerprint instead.)
    */
  final val AbiVersion = 1

  @exported("pybridge_abi_version")
  def abiVersion(): CInt = AbiVersion

  // The arguments of a packed constructor: one 8-byte word each, which the caller wrote as a
  // 64-bit integer, a double, a size or a pointer

  inline def argLong(args: Ptr[CLongLong], i: Int): CLongLong = args(i)
  inline def argInt(args: Ptr[CLongLong], i: Int): CInt = args(i).toInt
  inline def argDouble(args: Ptr[CLongLong], i: Int): CDouble =
    !(args + i).asInstanceOf[Ptr[CDouble]]
  inline def argSize(args: Ptr[CLongLong], i: Int): CSize = !(args + i).asInstanceOf[Ptr[CSize]]
  inline def argPtr(args: Ptr[CLongLong], i: Int): Ptr[Byte] =
    !(args + i).asInstanceOf[Ptr[Ptr[Byte]]]

  /** How many handles are live, for tests that check nothing leaks. */
  @exported("pybridge_live_handles")
  def liveHandles(): CLongLong = (table.length - 1 - freeCount).toLong

  /** Probes for measuring the cost of a call: one that does nothing, one that looks up a handle. */
  @exported("pybridge_probe_noop")
  def probeNoop(h: CLongLong): CLongLong = h

  @exported("pybridge_probe_lookup")
  def probeLookup(h: CLongLong): CLongLong = guard(0L)(if value(h) eq null then 0L else 1L)

  // Strings

  /** Decodes `len` UTF-8 bytes at `ptr`. The bytes may contain NUL. Returns null for a null
    * pointer.
    */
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

  /** Writes `value` as UTF-8 into the shared buffer, stores its length in `*len` and returns the
    * buffer. Returns NULL for a null string.
    */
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

  /** Converts a `Float`, which the generated classes use for LinkML's `float`, to the `Double` of
    * its shortest decimal text: 1.2f becomes 1.2, not 1.2000000476837158. It goes back as the same
    * `Float`.
    */
  def floatToDouble(f: Float): Double = java.lang.Float.toString(f).toDouble

  def asBoolean(v: Any): Boolean = v match {
    case b: Boolean => b
    case other => throw new ClassCastException(s"Expected a boolean, got $other")
  }

  // Values that cross as text

  /** Parses a URI or a CURIE without the schema's prefixes, as the generated YAML and protobuf
    * codecs do: text with `://`, `urn:` or that is a valid URI is a `Uri`, and other text a
    * `Curie`.
    */
  def uriOrCurie(text: String): UriOrCurie = UriOrCurie.expanded(text, PrefixMap.empty)

  /** Parses the JSON text of a value of a union of types. `flags` lists the kinds of value the
    * union accepts: `s` strings, `i` integers, `f` floats, `d` doubles, `n` decimals, `b` booleans.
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

  /** Parses a language string from JSON text: a string, or an object that maps language tags to
    * strings.
    */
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

  /** Returns the value of a `linkml:Any` as JSON text. The value holds YAML, which is converted as
    * the YAML codec converts it for `ohi`.
    */
  def anyJson(value: LinkmlAny): String =
    NodeJson.write(LinkmlYamlCodec.anythingCodec.encode(value))

  // Sequences: a list field, or a list built in Python, is an IndexedSeq behind a handle

  def seq(h: CLongLong): IndexedSeq[Any] = get[IndexedSeq[Any]](h)

  /** Returns a handle for the values of a `Seq` field. Python indexes it, so a `List` is first
    * copied into a `Vector`.
    */
  def seqHandle(values: Seq[?]): CLongLong = handle(values match {
    case indexed: IndexedSeq[?] => indexed
    case other => other.toVector
  })

  /** Returns the values behind `h` as `Seq[Double]`, without copying when they are already unboxed
    * doubles.
    */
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

  /** Returns the values behind `h` as objects of `T`. Checks the class of each value, because a
    * list from Scala can be passed back for a field of another class.
    */
  def objects[T](h: CLongLong)(using ct: ClassTag[T]): Seq[T] = seq(h).map { v =>
    if !ct.runtimeClass.isInstance(v) then
      throw new ClassCastException(s"Expected a ${ct.runtimeClass.getSimpleName}, got $v")
    v.asInstanceOf[T]
  }

  @exported("pybridge_seq_len")
  def seqLen(h: CLongLong): CLongLong = guard(0L)(seq(h).length.toLong)

  @exported("pybridge_seq_obj")
  def seqObj(h: CLongLong, i: CLongLong): CLongLong = guard(0L)(handle(seq(h)(i.toInt)))

  @exported("pybridge_seq_i64")
  def seqI64(h: CLongLong, i: CLongLong): CLongLong = guard(0L)(asLong(seq(h)(i.toInt)))

  @exported("pybridge_seq_f64")
  def seqF64(h: CLongLong, i: CLongLong): CDouble = guard(0.0)(asDouble(seq(h)(i.toInt)))

  @exported("pybridge_seq_bool")
  def seqBool(h: CLongLong, i: CLongLong): CInt =
    guard(0)(if asBoolean(seq(h)(i.toInt)) then 1 else 0)

  @exported("pybridge_seq_str")
  def seqStr(h: CLongLong, i: CLongLong, len: Ptr[CSize]): Ptr[Byte] =
    guard(null: Ptr[Byte])(returnString(seq(h)(i.toInt).asInstanceOf[String], len))

  private def checkRange(values: IndexedSeq[?], start: CLongLong, n: CLongLong): Unit =
    if start < 0 || n < 0 || start > values.length || n > values.length - start then
      throw new IndexOutOfBoundsException(s"$n values from $start of ${values.length}")

  /** Returns `n`, the number of values that Python passes, as an array length. */
  private def count(n: CLongLong): Int =
    if n < 0 || n > Int.MaxValue then throw new IllegalArgumentException(s"Invalid list length $n")
    else n.toInt

  /** Copies `n` values from index `start` into `out`, in one call instead of one per value. */
  @exported("pybridge_seq_copy_f64")
  def seqCopyF64(h: CLongLong, start: CLongLong, n: CLongLong, out: Ptr[CDouble]): Unit =
    guard(()) {
      val values = seq(h)
      checkRange(values, start, n)
      values match {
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
    }

  @exported("pybridge_seq_copy_i64")
  def seqCopyI64(h: CLongLong, start: CLongLong, n: CLongLong, out: Ptr[CLongLong]): Unit =
    guard(()) {
      val values = seq(h)
      checkRange(values, start, n)
      var i = 0
      while i < n do {
        out(i) = asLong(values(start.toInt + i))
        i += 1
      }
    }

  @exported("pybridge_seq_from_f64")
  def seqFromF64(values: Ptr[CDouble], n: CLongLong): CLongLong = guard(0L) {
    val array = new Array[Double](count(n))
    if n > 0 then string.memcpy(array.at(0), values, (n * 8).toUSize)
    handle(ArraySeq.unsafeWrapArray(array))
  }

  @exported("pybridge_seq_from_i64")
  def seqFromI64(values: Ptr[CLongLong], n: CLongLong): CLongLong = guard(0L) {
    val array = new Array[Long](count(n))
    if n > 0 then string.memcpy(array.at(0), values, (n * 8).toUSize)
    handle(ArraySeq.unsafeWrapArray(array))
  }

  @exported("pybridge_seq_from_bool")
  def seqFromBool(values: Ptr[Byte], n: CLongLong): CLongLong =
    guard(0L)(handle(ArraySeq.unsafeWrapArray(Array.tabulate(count(n))(i => values(i) != 0))))

  @exported("pybridge_seq_from_handles")
  def seqFromHandles(handles: Ptr[CLongLong], n: CLongLong): CLongLong =
    guard(0L)(handle(Vector.tabulate(count(n))(i => value(handles(i)))))

  @exported("pybridge_seq_from_strs")
  def seqFromStrs(ptrs: Ptr[Ptr[Byte]], lens: Ptr[CSize], n: CLongLong): CLongLong =
    guard(0L)(handle(Vector.tabulate(count(n))(i => utf8(ptrs(i), lens(i)))))

  // Maps: the keys in a fixed order, so Python can go through them by index

  final class MapView(val map: Map[String, Any]) {
    val keys: IndexedSeq[String] = map.keys.toVector
    lazy val values: IndexedSeq[Any] = keys.map(map)
  }

  def mapHandle(map: Map[String, ?]): CLongLong = handle(new MapView(map))

  def map(h: CLongLong): Map[String, Any] = get[MapView](h).map

  /** Builds a map from Python: the keys and the values are two sequences of the same length. */
  @exported("pybridge_map_from")
  def mapFrom(keys: CLongLong, values: CLongLong): CLongLong = guard(0L) {
    val k = seq(keys)
    val v = seq(values)
    if k.length != v.length then throw new IllegalArgumentException("keys and values differ")
    handle(new MapView(k.iterator.map(_.asInstanceOf[String]).zip(v.iterator).toMap))
  }

  @exported("pybridge_map_keys")
  def mapKeys(h: CLongLong): CLongLong = guard(0L)(handle(get[MapView](h).keys))

  @exported("pybridge_map_values")
  def mapValues(h: CLongLong): CLongLong = guard(0L)(handle(get[MapView](h).values))

  @exported("pybridge_map_index")
  def mapIndex(h: CLongLong, key: Ptr[Byte], len: CSize): CLongLong =
    guard(-1L)(get[MapView](h).keys.indexOf(utf8(key, len)).toLong)

  // Any value. Equality, hashing and toString of case classes recurse, so a deeply nested value
  // would overflow the stack and crash the process. They check the depth first.

  /** The deepest nesting that [[equals]], [[hash]] and [[toString]] accept, the same as Python's
    * default recursion limit.
    */
  final val MaxDepth = 1000

  /** Throws if `root` holds values nested deeper than [[MaxDepth]]. Walks the value without
    * recursion and stops at the first level that is too deep.
    */
  def checkDepth(root: Any): Unit = {
    val stack = scala.collection.mutable.Stack[(Iterator[Any], Int)]()
    def children(v: Any): Iterator[Any] = v match {
      case _: String | _: ArraySeq.ofDouble | _: ArraySeq.ofLong | _: ArraySeq.ofInt =>
        Iterator.empty
      case m: MapView => m.map.valuesIterator
      case m: Map[?, ?] => m.valuesIterator
      case p: Product => p.productIterator
      case i: Iterable[?] => i.iterator
      case _ => Iterator.empty
    }
    stack.push((children(root), 1))
    while stack.nonEmpty do {
      val (it, depth) = stack.top
      if !it.hasNext then stack.pop()
      else {
        val next = children(it.next())
        if next.hasNext then {
          if depth + 1 > MaxDepth then
            throw new IllegalArgumentException(s"The value is nested deeper than $MaxDepth levels")
          stack.push((next, depth + 1))
        }
      }
    }
  }

  @exported("pybridge_equals")
  def equals(a: CLongLong, b: CLongLong): CInt = guard(0) {
    val (x, y) = (value(a), value(b))
    // Equality recurses no deeper than the shallower value, so checking `x` is enough
    if x eq y then 1
    else {
      checkDepth(x)
      if x == y then 1 else 0
    }
  }

  @exported("pybridge_hash")
  def hash(h: CLongLong): CLongLong = guard(0L) {
    val v = value(h)
    checkDepth(v)
    v.hashCode.toLong
  }

  @exported("pybridge_to_string")
  def toString(h: CLongLong, len: Ptr[CSize]): Ptr[Byte] = guard(null: Ptr[Byte]) {
    val v = value(h)
    checkDepth(v)
    returnString(v.toString, len)
  }

  // Errors

  /** Reports a failure: sets `*code` to the position of the error class in the function's `errors`,
    * counted from 1, or to -1 for any other exception, and sets `*error` to a handle for the error
    * value or the exception.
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
    val message =
      try
        value(h) match {
          case t: Throwable =>
            val m = t.getMessage
            val name = t.getClass.getName
            if m == null then name else s"$name: $m"
          case other => other.toString
        }
      catch { case t: Throwable => s"No error message: $t" }
    returnString(message, len)
  }
}
