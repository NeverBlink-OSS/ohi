package eu.neverblink.linkml.yaml

import org.virtuslab.yaml.{CustomTag, PlainScalar, Tag}

import java.io.Writer
import scala.annotation.switch

/** Writes YAML to `out` as the events come, with the same text as scala-yaml's `asYaml`. Call
  * [[flush]] at the end.
  */
final class YamlWriter(out: Writer, bufferSize: Int = 8 * 1024) extends NodeSink {
  import YamlWriter.*

  private val buffer = new Array[Char](bufferSize)
  private var pos = 0
  private var written = false

  /** What each open collection expects next, innermost last. */
  private var frames = new Array[Byte](16)
  private var depth = 0

  private var indent = 0
  private var topLevel = true
  private var afterSequence = false

  override def mappingStart(): Unit = start(MapKey)

  override def sequenceStart(): Unit = start(Seq)

  override def mappingEnd(): Unit = end()

  override def sequenceEnd(): Unit = end()

  override def scalar(value: String, tag: Tag): Unit =
    if (parent == MapKey) {
      keyPadding()
      // PyYAML would read such a key as a bool, number or date, which can be the same as another key
      if (tag == Tag.str && PlainScalar.isYaml11NonString(value)) doubleQuoted(value)
      else writeScalar(value, tag)
      put(':')
      frames(depth - 1) = MapValue
    } else {
      sequencePadding()
      if (pos > 0 || written) put(' ')
      afterSequence = false
      writeScalar(value, tag)
      put(Newline)
      valueEnded()
    }

  def flush(): Unit = {
    flushBuffer()
    out.flush()
  }

  private def parent: Byte = if (depth == 0) Top else frames(depth - 1)

  private def start(frame: Byte): Unit = {
    if (parent == MapKey) {
      // A key that is a collection
      keyPadding()
      put('?')
      frames(depth - 1) = ComplexKey
    } else sequencePadding()
    if (topLevel) topLevel = false
    else {
      indent += 2
      if (!afterSequence) put(Newline)
    }
    if (depth == frames.length) frames = java.util.Arrays.copyOf(frames, depth * 2)
    frames(depth) = frame
    depth += 1
  }

  private def end(): Unit = {
    indent -= 2
    depth -= 1
    afterSequence = false
    valueEnded()
  }

  private def valueEnded(): Unit = (parent: @switch) match {
    case MapValue => frames(depth - 1) = MapKey
    case ComplexKey =>
      spaces(indent)
      put(':')
      frames(depth - 1) = MapValue
    case _ =>
  }

  private def keyPadding(): Unit =
    if (afterSequence) {
      put(' ')
      afterSequence = false
    } else spaces(indent)

  private def sequencePadding(): Unit =
    if (parent == Seq) {
      keyPadding()
      put('-')
      afterSequence = true
    }

  /** Writes `value`. A value with a tag other than `!!str` is written plain if it reads back with
    * the same tag. Otherwise a core tag such as `!!int` is written before the quoted value, and
    * other tags are left out.
    */
  private def writeScalar(value: String, tag: Tag): Unit =
    if (tag == Tag.str || tag.isInstanceOf[CustomTag]) {
      if (PlainScalar.needsQuotes(value)) doubleQuoted(value) else put(value)
    } else if (tag == Tag.nullTag) put("!!null")
    else if (PlainScalar.readsAs(value, tag)) put(value)
    else {
      put("!!")
      put(tag.value.substring(tag.value.lastIndexOf(':') + 1))
      put(' ')
      doubleQuoted(value)
    }

  private def doubleQuoted(s: String): Unit = {
    put('"')
    val len = s.length
    var i = 0
    while (i < len) {
      val c = s.charAt(i)
      (c: @switch) match {
        case '"' => put("\\\"")
        case '\\' => put("\\\\")
        case '\n' => put("\\n")
        case '\r' => put("\\r")
        case '\t' => put("\\t")
        case '\b' => put("\\b")
        case '\f' => put("\\f")
        case _ =>
          if (PlainScalar.isNonPrintable(c)) {
            put("\\u")
            put(Character.forDigit((c >> 12) & 0xf, 16))
            put(Character.forDigit((c >> 8) & 0xf, 16))
            put(Character.forDigit((c >> 4) & 0xf, 16))
            put(Character.forDigit(c & 0xf, 16))
          } else put(c)
      }
      i += 1
    }
    put('"')
  }

  private def spaces(n: Int): Unit = {
    var i = n
    while (i > 0) {
      put(' ')
      i -= 1
    }
  }

  private def put(c: Char): Unit = {
    if (pos == buffer.length) flushBuffer()
    buffer(pos) = c
    pos += 1
  }

  private def put(s: String): Unit = {
    var from = 0
    val len = s.length
    while (from < len) {
      if (pos == buffer.length) flushBuffer()
      val n = math.min(len - from, buffer.length - pos)
      s.getChars(from, from + n, buffer, pos)
      pos += n
      from += n
    }
  }

  private def flushBuffer(): Unit =
    if (pos > 0) {
      out.write(buffer, 0, pos)
      pos = 0
      written = true
    }
}

private object YamlWriter {
  private final val Top: Byte = 0
  private final val Seq: Byte = 1
  private final val MapKey: Byte = 2
  private final val MapValue: Byte = 3

  /** Inside a key that is a collection. */
  private final val ComplexKey: Byte = 4

  val Newline: String = System.lineSeparator()
}
