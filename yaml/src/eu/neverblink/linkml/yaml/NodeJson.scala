package eu.neverblink.linkml.yaml

import com.github.plokhotnyuk.jsoniter_scala.core.*
import eu.neverblink.linkml.runtime.StringUtils.wellFormed
import eu.neverblink.yaml.{Yaml, YamlKind, YamlSink}

import java.io.OutputStream
import scala.util.control.NonFatal

/** Writes YAML nodes, such as those from [[LinkmlYamlCodec.encode]], as JSON. */
object NodeJson {

  /** Serialize `yaml` as pretty JSON. */
  def write(yaml: Yaml): String = writeEvents(_.node(yaml))

  /** Serialize `yaml` as pretty JSON straight to `out`. */
  def write(yaml: Yaml, out: OutputStream): Unit = writeEvents(out)(_.node(yaml))

  /** Serialize the events that `emit` gives as pretty JSON, as [[write]] would their node. */
  def writeEvents(emit: YamlSink => Unit): String =
    writeToString((), WriterConfig.withIndentionStep(2))(using emitting(emit))

  /** Serialize the events that `emit` gives as pretty JSON straight to `out`. */
  def writeEvents(out: OutputStream)(emit: YamlSink => Unit): Unit =
    writeToStream((), out, WriterConfig.withIndentionStep(2))(using emitting(emit))

  private def emitting(emit: YamlSink => Unit): JsonValueCodec[Unit] = new JsonValueCodec[Unit] {
    override def decodeValue(in: JsonReader, default: Unit): Unit =
      throw UnsupportedOperationException("This codec only encodes")

    override def encodeValue(x: Unit, out: JsonWriter): Unit = emit(JsonSink(out))

    override def nullValue: Unit = ()
  }

  private final class JsonSink(out: JsonWriter) extends YamlSink {
    override def mappingStart(tag: String): Unit = out.writeObjectStart()

    override def mappingEnd(): Unit = out.writeObjectEnd()

    override def sequenceStart(tag: String): Unit = out.writeArrayStart()

    override def sequenceEnd(): Unit = out.writeArrayEnd()

    override def key(name: String): Unit = out.writeKey(wellFormed(name))

    override def scalar(text: String, kind: YamlKind, tag: String): Unit = kind match {
      case YamlKind.Null => out.writeNull()
      case YamlKind.Bool => out.writeVal(text.equalsIgnoreCase("true"))
      case YamlKind.Int | YamlKind.Float =>
        // some valid YAML numbers cannot be serialized as JSON numbers
        val bytes = text.getBytes
        if (isJsonNumber(bytes)) out.writeRawVal(bytes) // serialize as JSON number
        else out.writeVal(wellFormed(text)) // serialize as JSON string
      case YamlKind.Str => out.writeVal(wellFormed(text))
    }
  }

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
}
