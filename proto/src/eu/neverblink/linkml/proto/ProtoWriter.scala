package eu.neverblink.linkml.proto

/** Writes the protobuf wire format to a growing array.
  *
  * A nested message is written in place: [[beginLen]] reserves one byte for its length, and
  * [[endLen]] writes the length there, shifting the message right if the length needs more bytes.
  * This avoids a separate pass to compute sizes.
  */
final class ProtoWriter(initialSize: Int = 256) {
  private var buf = new Array[Byte](math.max(initialSize, 16))
  private var pos = 0

  def size: Int = pos

  def toByteArray: Array[Byte] = java.util.Arrays.copyOf(buf, pos)

  private def ensure(n: Int): Unit =
    if (buf.length - pos < n) {
      val need = pos.toLong + n
      if (need > Int.MaxValue - 8)
        throw new IllegalStateException("A protobuf message can't be larger than 2 GiB")
      val cap = math.min(math.max(buf.length.toLong * 2, need), Int.MaxValue - 8L)
      buf = java.util.Arrays.copyOf(buf, cap.toInt)
    }

  def writeTag(fieldNumber: Int, wireType: Int): Unit = writeVarint32((fieldNumber << 3) | wireType)

  /** Writes `value` as an unsigned 32-bit varint. */
  def writeVarint32(value: Int): Unit = {
    ensure(5)
    var v = value
    while ((v & ~0x7f) != 0) {
      buf(pos) = ((v & 0x7f) | 0x80).toByte
      pos += 1
      v >>>= 7
    }
    buf(pos) = v.toByte
    pos += 1
  }

  def writeVarint64(value: Long): Unit = {
    ensure(10)
    var v = value
    while ((v & ~0x7fL) != 0L) {
      buf(pos) = ((v & 0x7f) | 0x80).toByte
      pos += 1
      v >>>= 7
    }
    buf(pos) = v.toByte
    pos += 1
  }

  /** Writes an `int32`. Negative values take 10 bytes, sign-extended as protobuf writes them. */
  def writeInt32(value: Int): Unit =
    if (value >= 0) writeVarint32(value) else writeVarint64(value.toLong)

  def writeBool(value: Boolean): Unit = {
    ensure(1)
    buf(pos) = if (value) 1 else 0
    pos += 1
  }

  def writeFixed32(value: Int): Unit = {
    ensure(4)
    buf(pos) = value.toByte
    buf(pos + 1) = (value >>> 8).toByte
    buf(pos + 2) = (value >>> 16).toByte
    buf(pos + 3) = (value >>> 24).toByte
    pos += 4
  }

  def writeFixed64(value: Long): Unit = {
    writeFixed32(value.toInt)
    writeFixed32((value >>> 32).toInt)
  }

  def writeFloat(value: Float): Unit = writeFixed32(java.lang.Float.floatToRawIntBits(value))

  def writeDouble(value: Double): Unit = writeFixed64(java.lang.Double.doubleToRawLongBits(value))

  /** Writes a string as its length and its UTF-8 bytes. A lone surrogate is written as `?`. */
  def writeString(s: String): Unit = {
    val len = s.length
    // ASCII only, which is most strings: one byte per char
    var ascii = true
    var i = 0
    while (ascii && i < len) {
      if (s.charAt(i) >= 0x80) ascii = false
      i += 1
    }
    if (ascii) {
      writeVarint32(len)
      ensure(len)
      i = 0
      while (i < len) {
        buf(pos + i) = s.charAt(i).toByte
        i += 1
      }
      pos += len
    } else {
      val n = Utf8.encodedLength(s)
      writeVarint32(n)
      ensure(n)
      i = 0
      while (i < len) {
        val c = s.charAt(i)
        if (c < 0x80) {
          buf(pos) = c.toByte
          pos += 1
        } else if (c < 0x800) {
          buf(pos) = (0xc0 | (c >> 6)).toByte
          buf(pos + 1) = (0x80 | (c & 0x3f)).toByte
          pos += 2
        } else if (
          Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(s.charAt(i + 1))
        ) {
          val cp = Character.toCodePoint(c, s.charAt(i + 1))
          buf(pos) = (0xf0 | (cp >> 18)).toByte
          buf(pos + 1) = (0x80 | ((cp >> 12) & 0x3f)).toByte
          buf(pos + 2) = (0x80 | ((cp >> 6) & 0x3f)).toByte
          buf(pos + 3) = (0x80 | (cp & 0x3f)).toByte
          pos += 4
          i += 1
        } else if (Character.isSurrogate(c)) {
          buf(pos) = '?'.toByte
          pos += 1
        } else {
          buf(pos) = (0xe0 | (c >> 12)).toByte
          buf(pos + 1) = (0x80 | ((c >> 6) & 0x3f)).toByte
          buf(pos + 2) = (0x80 | (c & 0x3f)).toByte
          pos += 3
        }
        i += 1
      }
    }
  }

  /** Starts a length-delimited value. Give the result to [[endLen]] once it is written. */
  def beginLen(): Int = {
    ensure(1)
    val start = pos
    pos += 1
    start
  }

  /** Writes the length of the value started at `start`. */
  def endLen(start: Int): Unit = {
    val len = pos - start - 1
    if (len < 0x80) buf(start) = len.toByte
    else {
      var extra = 0
      var v = len >>> 7
      while (v != 0) {
        extra += 1
        v >>>= 7
      }
      ensure(extra)
      System.arraycopy(buf, start + 1, buf, start + 1 + extra, len)
      var p = start
      v = len
      while ((v & ~0x7f) != 0) {
        buf(p) = ((v & 0x7f) | 0x80).toByte
        p += 1
        v >>>= 7
      }
      buf(p) = v.toByte
      pos += extra
    }
  }
}
