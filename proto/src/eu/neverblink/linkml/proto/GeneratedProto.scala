package eu.neverblink.linkml.proto

import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.yaml.{DecodeError, GeneratedCodec, LinkmlYamlCodec}
import org.virtuslab.yaml.{Node, StringNode, Tag}

import scala.collection.immutable.VectorMap

/** Helpers that the generated protobuf codecs call, so that the generated code stays short.
  *
  * Values of `linkml:Any`, of localized strings and of `union_of` types are `google.protobuf.Value`
  * messages, so that their JSON is the same as in LinkML. They are read into a YAML node, as the
  * YAML codec reads them from JSON, and written from one.
  */
object GeneratedProto {

  /** A codec built from the generated read and write methods of a message. */
  final class Of[A](read: ProtoReader => A, write: (A, ProtoWriter) => Unit) extends ProtoCodec[A] {
    override def readMessage(r: ProtoReader): A = read(r)
    override def writeMessage(x: A, w: ProtoWriter): Unit = write(x, w)
  }

  /** Holds a nested message to read after the fields around it: a singular message field, which
    * protobuf merges when it appears more than once, or the value of a map entry, whose key can
    * come after it.
    */
  final class Later {
    private var start = -1
    private var len = 0

    /** The bytes of all the messages so far, once there is more than one, in the first `mergedLen`
      * bytes. Its size doubles as needed, so that many repeats take linear time.
      */
    private var merged: Array[Byte] = null
    private var mergedLen = 0

    def isEmpty: Boolean = start < 0 && (merged eq null)

    /** Records where the length-delimited value at the reader is, and moves the reader past it. */
    def add(r: ProtoReader): Unit = {
      val l = r.readLength()
      val s = r.pos
      r.pos += l
      if (isEmpty) {
        start = s
        len = l
      } else {
        // Merging two messages is reading them one after the other
        if (merged eq null) {
          merged = java.util.Arrays.copyOfRange(r.buf, start, start + len)
          mergedLen = len
          start = -1
        }
        val need = mergedLen + l
        if (merged.length < need) {
          val cap = math.min(math.max(merged.length.toLong * 2, need.toLong), Int.MaxValue - 8L)
          merged = java.util.Arrays.copyOf(merged, cap.toInt)
        }
        System.arraycopy(r.buf, s, merged, mergedLen, l)
        mergedLen = need
      }
    }

    /** Reads the stored message with `f`, or an empty message if there was none. */
    def read[A](r: ProtoReader)(f: ProtoReader => A): A =
      if (merged ne null) r.inOther(merged, mergedLen)(f)
      else if (start < 0) r.inOther(Array.emptyByteArray, 0)(f)
      else r.within(start, len)(f)
  }

  // --- Errors ---

  def missing(key: String, message: String): Nothing =
    throw new ProtoDecodeError(s"The required slot '$key' of $message is missing")

  def badEnum(value: String, enumName: String): Nothing =
    throw new ProtoDecodeError(s"'$value' is not a permissible value of the enum $enumName")

  def badEnumNumber(value: Int, enumName: String): Nothing =
    throw new ProtoDecodeError(s"The enum $enumName has no value with number $value")

  def unknownDesignator(value: String, key: String, message: String): Nothing =
    throw new ProtoDecodeError(
      s"The type designator '$key' of $message is '$value', which is not one of its classes",
    )

  def noDesignator(key: String, message: String): Nothing =
    throw new ProtoDecodeError(s"The type designator '$key' of $message is missing")

  def notAMember(x: Any, tpeName: String): Nothing =
    throw new IllegalArgumentException(s"$x is not a value of $tpeName")

  def badDecimal(value: String): Nothing =
    throw new ProtoDecodeError(s"'$value' is not a decimal number")

  /** Runs `f` and adds `key` to the path of a [[ProtoDecodeError]] that it throws. */
  inline def in[A](key: String)(inline f: A): A =
    try f
    catch { case e: ProtoDecodeError => throw e.in(key) }

  // --- Simple values ---

  def decimal(s: String): BigDecimal =
    try BigDecimal(s)
    catch { case _: NumberFormatException => badDecimal(s) }

  /** Returns `x` as `java.math.BigDecimal.toString` writes it, which uses an exponent when the
    * scale is negative or the number is below 1e-6.
    */
  def decimalText(x: BigDecimal): String = x.bigDecimal.toString

  /** Reads a nested message with `read`, between [[ProtoReader.pushLimit]] and `popLimit`. */
  inline def nested[A](r: ProtoReader)(inline read: ProtoReader => A): A = {
    val old = r.pushLimit()
    val v = read(r)
    r.popLimit(old)
    v
  }

  /** Writes a nested message as field `field`. */
  inline def writeNested(w: ProtoWriter, field: Int)(inline write: ProtoWriter => Unit): Unit = {
    w.writeTag(field, WireType.Len)
    val start = w.beginLen()
    write(w)
    w.endLen(start)
  }

  // --- google.protobuf.Value ---

  /** Reads a `google.protobuf.Value` that is the value of a field. */
  def readValueField(r: ProtoReader): Node = nested(r)(readValue)

  def writeValueField(w: ProtoWriter, field: Int, node: Node): Unit =
    writeNested(w, field)(writeValue(_, node))

  /** The YAML node of a `google.protobuf.Value` with no kind set. */
  val nullNode: Node = Node.ScalarNode(null)

  /** Reads the fields of a `google.protobuf.Value` into a YAML node. A value with no kind set is
    * null.
    */
  def readValue(r: ProtoReader): Node = {
    var node = nullNode
    while (!r.atEnd) {
      val tag = r.readTag()
      (tag >>> 3) match {
        case 1 =>
          if ((tag & 7) != WireType.Varint) r.wrongWireType(tag, "varint")
          r.readVarint32(): Unit
          node = nullNode
        case 2 =>
          if ((tag & 7) != WireType.I64) r.wrongWireType(tag, "64-bit")
          node = numberNode(r.readDouble())
        case 3 =>
          if ((tag & 7) != WireType.Len) r.wrongWireType(tag, "length-delimited")
          node = StringNode(r.readString())
        case 4 =>
          if ((tag & 7) != WireType.Varint) r.wrongWireType(tag, "varint")
          node = Node.ScalarNode(if (r.readBool()) "true" else "false")
        case 5 =>
          if ((tag & 7) != WireType.Len) r.wrongWireType(tag, "length-delimited")
          node = nested(r)(readStruct)
        case 6 =>
          if ((tag & 7) != WireType.Len) r.wrongWireType(tag, "length-delimited")
          node = nested(r)(readList)
        case _ => r.skip(tag)
      }
    }
    node
  }

  /** A JSON number as YAML reads it: an integer if it is a whole number that a double holds
    * exactly, otherwise a float.
    */
  private def numberNode(d: Double): Node =
    if (d.isNaN) Node.ScalarNode(".nan")
    else if (d.isInfinite) Node.ScalarNode(if (d > 0) ".inf" else "-.inf")
    else if (d == Math.rint(d) && Math.abs(d) < 9.007199254740992e15)
      Node.ScalarNode(d.toLong.toString)
    else Node.ScalarNode(d.toString)

  private def readStruct(r: ProtoReader): Node = {
    // A map entry that comes again replaces the earlier one, in its place
    var m = VectorMap.empty[Node, Node]
    while (!r.atEnd) {
      val tag = r.readTag()
      if ((tag >>> 3) == 1) {
        if ((tag & 7) != WireType.Len) r.wrongWireType(tag, "length-delimited")
        val (k, v) = nested(r) { r =>
          var key = ""
          var value = nullNode
          while (!r.atEnd) {
            val t = r.readTag()
            (t >>> 3) match {
              case 1 =>
                if ((t & 7) != WireType.Len) r.wrongWireType(t, "length-delimited")
                key = r.readString()
              case 2 =>
                if ((t & 7) != WireType.Len) r.wrongWireType(t, "length-delimited")
                value = readValueField(r)
              case _ => r.skip(t)
            }
          }
          (key, value)
        }
        m = m.updated(StringNode(k), v)
      } else r.skip(tag)
    }
    Node.MappingNode(m)
  }

  private def readList(r: ProtoReader): Node = {
    val b = Vector.newBuilder[Node]
    while (!r.atEnd) {
      val tag = r.readTag()
      if ((tag >>> 3) == 1) {
        if ((tag & 7) != WireType.Len) r.wrongWireType(tag, "length-delimited")
        b += readValueField(r)
      } else r.skip(tag)
    }
    Node.SequenceNode(b.result()*)
  }

  /** Writes the fields of a `google.protobuf.Value` for `node`. */
  def writeValue(w: ProtoWriter, node: Node): Unit = node match {
    case s: Node.ScalarNode =>
      val tag = s.tag
      if ((tag eq Tag.nullTag) || (s.value eq null)) {
        w.writeTag(1, WireType.Varint)
        w.writeVarint32(0)
      } else if (tag eq Tag.boolean) {
        w.writeTag(4, WireType.Varint)
        w.writeBool(s.value.trim.equalsIgnoreCase("true"))
      } else if ((tag eq Tag.int) || (tag eq Tag.float)) {
        val d =
          try java.lang.Double.parseDouble(s.value.trim)
          catch { case _: NumberFormatException => Double.NaN }
        // A YAML number that is no JSON number, such as `0x1F` or `.inf`, is written as text, as the
        // JSON writer does
        if (d.isNaN || d.isInfinite) {
          w.writeTag(3, WireType.Len)
          w.writeString(s.value.trim)
        } else {
          w.writeTag(2, WireType.I64)
          w.writeDouble(d)
        }
      } else {
        w.writeTag(3, WireType.Len)
        w.writeString(s.value)
      }
    case m: Node.MappingNode =>
      writeNested(w, 5) { w =>
        m.mappings.foreach { (k, v) =>
          val key = k match {
            case s: Node.ScalarNode => s.value
            case other =>
              throw new IllegalArgumentException(s"A mapping key is not a scalar: $other")
          }
          writeNested(w, 1) { w =>
            w.writeTag(1, WireType.Len)
            w.writeString(key)
            writeValueField(w, 2, v)
          }
        }
      }
    case s: Node.SequenceNode =>
      writeNested(w, 6)(w => s.nodes.foreach(writeValueField(w, 1, _)))
  }

  // --- Values held in a google.protobuf.Value ---

  def any(node: Node): LinkmlAny = LinkmlYamlCodec.anythingCodec.decode(node)

  def anyNode(x: LinkmlAny): Node = LinkmlYamlCodec.anythingCodec.encode(x)

  def localizedText(node: Node): LocalizedText =
    try LinkmlYamlCodec.localizedTextCodec.decode(node)
    catch { case e: DecodeError => throw new ProtoDecodeError(e.getMessage) }

  def localizedTextNode(x: LocalizedText): Node = LinkmlYamlCodec.localizedTextCodec.encode(x)

  /** Reads a scalar node as a string, as the YAML codec does for a union member that is a URI, a
    * date or a similar type.
    */
  def scalarString(node: Node): String = GeneratedCodec.string(node)

  /** Returns the string of a string node, or null for other nodes, as the YAML codec does for a
    * union member of type string.
    */
  def unionString(node: Node): String = GeneratedCodec.stringOrNull(node)

  def unionInt(node: Node): Int = GeneratedCodec.int(node)

  def unionDouble(node: Node): Double = GeneratedCodec.double(node)

  def unionBoolean(node: Node): Boolean = GeneratedCodec.boolean(node)

  def unionError(expected: String, node: Node): Nothing =
    throw new ProtoDecodeError(s"Expected $expected but got ${describe(node)}")

  /** Returns a short description of `node` for an error message: its kind, or the scalar cut to 80
    * characters.
    */
  private def describe(node: Node): String = node match {
    case _: Node.MappingNode => "a mapping"
    case _: Node.SequenceNode => "a list"
    case s: Node.ScalarNode =>
      if (s.value eq null) "null"
      else if (s.value.length <= 80) s"'${s.value}'"
      else s"'${s.value.take(80)}...'"
  }

  def intNode(x: Int): Node = Node.ScalarNode(x.toString)

  def doubleNode(x: Double): Node = numberNode(x)

  def booleanNode(x: Boolean): Node = Node.ScalarNode(if (x) "true" else "false")

  def stringNode(x: String): Node = StringNode(x)

  // --- Slots that the classes of a type designator hold with different types ---

  private def fromYaml[A](f: => A): A =
    try f
    catch { case e: DecodeError => throw new ProtoDecodeError(e.getMessage) }

  /** Reads a string node. Fails on other nodes, so that a number is not read as a string. */
  def nodeString(node: Node): String = {
    val s = GeneratedCodec.stringOrNull(node)
    if (s eq null) throw new ProtoDecodeError(s"Expected a string but got ${describe(node)}")
    s
  }

  def nodeInt(node: Node): Int = fromYaml(GeneratedCodec.int(node))

  def nodeDouble(node: Node): Double = fromYaml(GeneratedCodec.double(node))

  def nodeBoolean(node: Node): Boolean = fromYaml(GeneratedCodec.boolean(node))

  def nodeList(node: Node): Seq[Node] = node match {
    case s: Node.SequenceNode => s.nodes
    case other => throw new ProtoDecodeError(s"Expected a list but got ${describe(other)}")
  }

  def listNode(nodes: Iterable[Node]): Node = Node.SequenceNode(nodes.toSeq*)

  /** Returns true if `e` is a YAML decoding error, so that the next union member is tried. */
  def isDecodeError(e: Throwable): Boolean = e.isInstanceOf[DecodeError]

  // --- Ids ---

  /** Parses `s` as a `UriOrCurie` without prefixes, as the YAML codec does. */
  def uriOrCurie(s: String): UriOrCurie = UriOrCurie.expanded(s, PrefixMap.empty)
}
