package eu.neverblink.linkml.yaml

import com.github.plokhotnyuk.jsoniter_scala.core.*
import eu.neverblink.linkml.runtime.StringUtils.wellFormed
import org.virtuslab.yaml.{Node, NodeBuilder, Tag}

import java.io.OutputStream
import scala.util.control.NonFatal

/** Writes scala-yaml [[Node]]s, such as those from [[LinkmlYamlCodec.encode]], as JSON. */
object NodeJson {

  /** Serialize `yaml` as pretty JSON. */
  def write(yaml: Node): String = writeToString(yaml, WriterConfig.withIndentionStep(2))

  /** Serialize `yaml` as pretty JSON straight to `out`. */
  def write(yaml: Node, out: OutputStream): Unit =
    writeToStream(yaml, out, WriterConfig.withIndentionStep(2))

  /** Serialize the events that `emit` gives as pretty JSON, as [[write]] would their node. */
  def writeEvents(emit: NodeSink => Unit): String =
    writeToString((), WriterConfig.withIndentionStep(2))(using emitting(emit))

  /** Serialize the events that `emit` gives as pretty JSON straight to `out`. */
  def writeEvents(out: OutputStream)(emit: NodeSink => Unit): Unit =
    writeToStream((), out, WriterConfig.withIndentionStep(2))(using emitting(emit))

  private def emitting(emit: NodeSink => Unit): JsonValueCodec[Unit] = new JsonValueCodec[Unit] {
    override def decodeValue(in: JsonReader, default: Unit): Unit =
      throw UnsupportedOperationException("This codec only encodes")

    override def encodeValue(x: Unit, out: JsonWriter): Unit = emit(JsonSink(out))

    override def nullValue: Unit = ()
  }

  private implicit val nodeCodec: JsonValueCodec[Node] = new JsonValueCodec[Node] {
    override def decodeValue(in: JsonReader, default: Node): Node =
      throw UnsupportedOperationException("This codec only encodes")

    override def encodeValue(x: Node, out: JsonWriter): Unit = x match {
      case s: Node.ScalarNode => writeScalar(s.value, s.tag, out)
      case m: Node.MappingNode =>
        out.writeObjectStart()
        m.mappings.foreach { kv =>
          out.writeKey(kv._1 match {
            case s: Node.ScalarNode => wellFormed(s.value)
            case n => writeToStringReentrant(n)
          })
          nodeCodec.encodeValue(kv._2, out)
        }
        out.writeObjectEnd()
      case s: Node.SequenceNode =>
        out.writeArrayStart()
        s.nodes.foreach(e => nodeCodec.encodeValue(e, out))
        out.writeArrayEnd()
    }

    override def nullValue: Node =
      throw UnsupportedOperationException("This codec only encodes")
  }

  private def writeScalar(value: String, tag: Tag, out: JsonWriter): Unit =
    if (tag eq Tag.nullTag) out.writeNull()
    else if (tag eq Tag.boolean) {
      out.writeVal(value.trim match {
        case "true" | "True" | "TRUE" => true
        case _ => false
      })
    } else if ((tag eq Tag.int) || (tag eq Tag.float)) {
      val trimmed = value.trim
      // some valid YAML numbers cannot be serialized as JSON numbers
      val bytes = trimmed.getBytes
      if (isJsonNumber(bytes)) out.writeRawVal(bytes) // serialize as JSON number
      else out.writeVal(wellFormed(trimmed)) // serialize as JSON string
    } else out.writeVal(wellFormed(value))

  private def isJsonNumber(bytes: Array[Byte]): Boolean =
    try {
      readFromArray[Float](bytes, readerConfig)
      true
    } catch {
      case ex if NonFatal(ex) => false
    }

  implicit private val floatCodec: JsonValueCodec[Float] = new JsonValueCodec[Float] {
    override def decodeValue(in: JsonReader, default: Float): Float = in.readFloat()

    override def encodeValue(x: Float, out: JsonWriter): Unit = out.writeVal(x)

    override def nullValue: Float = 0f
  }
  private val readerConfig: ReaderConfig = ReaderConfig.withAppendHexDumpToParseException(false)

  /** Writes the events as [[nodeCodec]] writes their node. */
  private final class JsonSink(out: JsonWriter) extends NodeSink {
    // What each open collection expects next, innermost last
    private var frames = new Array[Byte](16)
    private var depth = 0

    // The key being read, when it is a collection
    private var key: NodeBuilder = null
    private var keyDepth = 0

    override def mappingStart(): Unit =
      if (inKey()) {
        key.mappingStart()
        keyDepth += 1
      } else {
        out.writeObjectStart()
        push(MapKey)
      }

    override def sequenceStart(): Unit =
      if (inKey()) {
        key.sequenceStart()
        keyDepth += 1
      } else {
        out.writeArrayStart()
        push(Seq)
      }

    override def mappingEnd(): Unit =
      if (key ne null) {
        key.mappingEnd()
        keyEnded()
      } else {
        out.writeObjectEnd()
        depth -= 1
        valueEnded()
      }

    override def sequenceEnd(): Unit =
      if (key ne null) {
        key.sequenceEnd()
        keyEnded()
      } else {
        out.writeArrayEnd()
        depth -= 1
        valueEnded()
      }

    override def scalar(value: String, tag: Tag): Unit =
      if (key ne null) key.scalar(value, tag)
      else if (parent == MapKey) {
        out.writeKey(wellFormed(value))
        frames(depth - 1) = MapValue
      } else {
        writeScalar(value, tag, out)
        valueEnded()
      }

    private def parent: Byte = if (depth == 0) Top else frames(depth - 1)

    private def push(frame: Byte): Unit = {
      if (depth == frames.length) frames = java.util.Arrays.copyOf(frames, depth * 2)
      frames(depth) = frame
      depth += 1
    }

    private def valueEnded(): Unit = if (parent == MapValue) frames(depth - 1) = MapKey

    /** Whether the collection that starts is in a key, or is a key. */
    private def inKey(): Boolean = {
      if ((key eq null) && parent == MapKey) key = new NodeBuilder
      key ne null
    }

    private def keyEnded(): Unit = {
      keyDepth -= 1
      if (keyDepth == 0) {
        out.writeKey(writeToStringReentrant(key.result()))
        key = null
        frames(depth - 1) = MapValue
      }
    }
  }

  private final val Top: Byte = 0
  private final val Seq: Byte = 1
  private final val MapKey: Byte = 2
  private final val MapValue: Byte = 3
}
