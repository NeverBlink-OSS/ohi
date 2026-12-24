package eu.neverblink.linkml.proto

import scala.util.control.NoStackTrace

/** A message that is not valid protobuf, or not a valid value of its LinkML class.
  *
  * @param path
  *   the keys and indexes from the top message to the value, innermost last
  */
final class ProtoDecodeError(val problem: String, val path: List[String] = Nil)
    extends RuntimeException
    with NoStackTrace {
  override def getMessage: String =
    if (path.isEmpty) problem else s"At ${path.mkString("/")}: $problem"

  /** Returns the same error with `segment` added to the front of its path. */
  def in(segment: String): ProtoDecodeError = ProtoDecodeError(problem, segment :: path)
}

/** The wire types of protobuf. */
object WireType {
  final val Varint = 0
  final val I64 = 1
  final val Len = 2
  final val StartGroup = 3
  final val EndGroup = 4
  final val I32 = 5

  def name(wireType: Int): String = wireType match {
    case Varint => "varint"
    case I64 => "64-bit"
    case Len => "length-delimited"
    case StartGroup => "group start"
    case EndGroup => "group end"
    case I32 => "32-bit"
    case other => s"unknown ($other)"
  }
}

/** Reads the protobuf wire format from an array.
  *
  * Reads never go past [[limit]]: decoding a nested message sets it to the end of that message with
  * [[pushLimit]], so that a broken length can't make the reader run into the fields after it.
  */
final class ProtoReader private[proto] (val buf: Array[Byte], var pos: Int, var limit: Int) {
  def this(buf: Array[Byte]) = this(buf, 0, buf.length)

  /** The number of nested messages the reader is in. Reading fails past [[ProtoReader.MaxDepth]].
    */
  private var depth = 0

  private def enter(): Unit = {
    depth += 1
    if (depth > ProtoReader.MaxDepth)
      fail(s"Messages are nested more than ${ProtoReader.MaxDepth} deep")
  }

  /** Reads the `len` bytes at `start` with `f`, as a nested message, then restores the reader's
    * position and limit.
    */
  private[proto] def within[A](start: Int, len: Int)(f: ProtoReader => A): A = {
    if (start < 0 || len < 0 || start.toLong + len > limit)
      fail(s"A nested message of $len bytes at offset $start runs past the end of the message")
    val oldPos = pos
    val oldLimit = limit
    enter()
    pos = start
    limit = start + len
    val v = f(this)
    if (pos != limit) fail("A nested message was not read to its end")
    pos = oldPos
    limit = oldLimit
    depth -= 1
    v
  }

  /** Reads the first `len` bytes of `bytes` with `f`, as a message nested in this one. */
  private[proto] def inOther[A](bytes: Array[Byte], len: Int)(f: ProtoReader => A): A = {
    val other = new ProtoReader(bytes, 0, len)
    other.depth = depth
    other.enter()
    f(other)
  }

  def atEnd: Boolean = pos >= limit

  def fail(problem: String): Nothing = throw ProtoDecodeError(problem)

  private def truncated(): Nothing = fail("The message ends in the middle of a value")

  /** Reads the next tag: the field number and the wire type. Fails on field number 0. */
  def readTag(): Int = {
    val tag = readVarint32()
    if ((tag >>> 3) == 0) fail("Field number 0 is not allowed")
    tag
  }

  def readVarint64(): Long = {
    var result = 0L
    var shift = 0
    while (shift < 64) {
      if (pos >= limit) truncated()
      val b = buf(pos)
      pos += 1
      result |= (b & 0x7fL) << shift
      if (b >= 0) return result
      shift += 7
    }
    fail("A varint is longer than 10 bytes")
  }

  /** Reads a varint and returns its low 32 bits, as protobuf does for `uint32` and enum values. */
  def readVarint32(): Int = {
    // The fast path: one byte
    if (pos < limit) {
      val b = buf(pos)
      if (b >= 0) {
        pos += 1
        return b
      }
    }
    readVarint64().toInt
  }

  /** Reads an `int32`: a varint cut to its low 32 bits, as protobuf reads it. */
  def readInt32(): Int = readVarint64().toInt

  /** Reads a `bool`: any varint other than 0 is true, as protobuf reads it. */
  def readBool(): Boolean = readVarint64() != 0L

  def readFixed32(): Int = {
    if (limit - pos < 4) truncated()
    val p = pos
    pos += 4
    (buf(p) & 0xff) | (buf(p + 1) & 0xff) << 8 | (buf(p + 2) & 0xff) << 16 | (buf(
      p + 3,
    ) & 0xff) << 24
  }

  def readFixed64(): Long = {
    val lo = readFixed32() & 0xffffffffL
    val hi = readFixed32() & 0xffffffffL
    lo | (hi << 32)
  }

  def readFloat(): Float = java.lang.Float.intBitsToFloat(readFixed32())

  def readDouble(): Double = java.lang.Double.longBitsToDouble(readFixed64())

  /** Reads the length of a length-delimited value. Fails if the value would run past [[limit]]. */
  def readLength(): Int = {
    val len = readVarint64()
    if (len < 0 || len > limit - pos)
      fail(
        s"A length of $len bytes runs past the end of the message, which has ${limit - pos} " +
          "bytes left",
      )
    len.toInt
  }

  /** Reads a string: a length, then that many bytes of valid UTF-8. */
  def readString(): String = {
    val len = readLength()
    val s = Utf8.decode(buf, pos, len)
    if (s eq null) fail("A string is not valid UTF-8")
    pos += len
    s
  }

  /** Reads a length and makes the end of that value the limit. Give the result to [[popLimit]]. */
  def pushLimit(): Int = {
    val len = readLength()
    enter()
    val old = limit
    limit = pos + len
    old
  }

  /** Restores the limit that [[pushLimit]] returned. Fails if the nested value was not read to its
    * end.
    */
  def popLimit(old: Int): Unit = {
    if (pos != limit) fail("A nested message was not read to its end")
    depth -= 1
    limit = old
  }

  /** Skips the value of a field that the reader doesn't know. */
  def skip(tag: Int): Unit = (tag & 7) match {
    case WireType.Varint => readVarint64(): Unit
    case WireType.I64 =>
      if (limit - pos < 8) truncated()
      pos += 8
    case WireType.Len =>
      // Not `pos += readLength()`, which would read `pos` before the length moves it
      val len = readLength()
      pos += len
    case WireType.I32 =>
      if (limit - pos < 4) truncated()
      pos += 4
    case WireType.StartGroup =>
      depth += 1
      if (depth > ProtoReader.MaxDepth) fail("Groups are nested too deep")
      var t = readTag()
      while ((t & 7) != WireType.EndGroup) {
        skip(t)
        t = readTag()
      }
      if ((t >>> 3) != (tag >>> 3)) fail("A group ends with another field number")
      depth -= 1
    case other => fail(s"Wire type $other is not allowed here")
  }

  /** Fails because the field has a wire type that its type doesn't allow. */
  def wrongWireType(tag: Int, expected: String): Nothing =
    fail(s"Field ${tag >>> 3} has wire type ${WireType.name(tag & 7)}, expected $expected")
}

object ProtoReader {

  /** The deepest nesting of messages that the reader accepts, the same as protobuf's default
    * recursion limit.
    */
  final val MaxDepth = 100
}

/** Strict UTF-8 decoding that behaves the same on every platform. */
private[proto] object Utf8 {

  /** Decodes the `len` bytes at `off`, or returns null if they aren't valid UTF-8: overlong forms,
    * surrogates and code points over U+10FFFF are rejected.
    */
  def decode(buf: Array[Byte], off: Int, len: Int): String = {
    val end = off + len
    var i = off
    // ASCII only, which is most strings
    while (i < end && buf(i) >= 0) i += 1
    if (i == end) return new String(buf, off, len, java.nio.charset.StandardCharsets.ISO_8859_1)
    val chars = new Array[Char](len)
    var n = 0
    i = off
    while (i < end) {
      val b0 = buf(i) & 0xff
      if (b0 < 0x80) {
        chars(n) = b0.toChar
        n += 1
        i += 1
      } else if (b0 >= 0xc2 && b0 <= 0xdf) {
        if (i + 1 >= end) return null
        val b1 = buf(i + 1) & 0xff
        if ((b1 & 0xc0) != 0x80) return null
        chars(n) = (((b0 & 0x1f) << 6) | (b1 & 0x3f)).toChar
        n += 1
        i += 2
      } else if (b0 >= 0xe0 && b0 <= 0xef) {
        if (i + 2 >= end) return null
        val b1 = buf(i + 1) & 0xff
        val b2 = buf(i + 2) & 0xff
        if ((b1 & 0xc0) != 0x80 || (b2 & 0xc0) != 0x80) return null
        val c = ((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f)
        if (c < 0x800 || (c >= 0xd800 && c <= 0xdfff)) return null
        chars(n) = c.toChar
        n += 1
        i += 3
      } else if (b0 >= 0xf0 && b0 <= 0xf4) {
        if (i + 3 >= end) return null
        val b1 = buf(i + 1) & 0xff
        val b2 = buf(i + 2) & 0xff
        val b3 = buf(i + 3) & 0xff
        if ((b1 & 0xc0) != 0x80 || (b2 & 0xc0) != 0x80 || (b3 & 0xc0) != 0x80) return null
        val c = ((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f)
        if (c < 0x10000 || c > 0x10ffff) return null
        val u = c - 0x10000
        chars(n) = (0xd800 + (u >>> 10)).toChar
        chars(n + 1) = (0xdc00 + (u & 0x3ff)).toChar
        n += 2
        i += 4
      } else return null
    }
    new String(chars, 0, n)
  }

  /** Returns the number of UTF-8 bytes in `s`. A lone surrogate, which has no UTF-8 form, counts as
    * one byte, as it is written as `?`.
    */
  def encodedLength(s: String): Int = {
    var n = 0
    var i = 0
    val len = s.length
    while (i < len) {
      val c = s.charAt(i)
      if (c < 0x80) n += 1
      else if (c < 0x800) n += 2
      else if (
        Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(s.charAt(i + 1))
      ) {
        n += 4
        i += 1
      } else if (Character.isSurrogate(c)) n += 1
      else n += 3
      i += 1
    }
    n
  }
}
