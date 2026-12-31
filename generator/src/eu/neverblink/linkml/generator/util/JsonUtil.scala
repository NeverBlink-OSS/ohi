package eu.neverblink.linkml.generator.util

import com.github.plokhotnyuk.jsoniter_scala.core.{
  JsonKeyCodec,
  JsonReader,
  JsonValueCodec,
  JsonWriter,
}
import eu.neverblink.linkml.generator.options.JsonOutputFormat
import eu.neverblink.linkml.runtime.StringUtils
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.schemaview.SchemaCodec
import eu.neverblink.linkml.yaml.{NodeJson, NodeYaml}
import eu.neverblink.yaml.{Yaml, YamlSink}

import java.io.OutputStream

object JsonUtil {

  /** Writes strings and keys with lone surrogates replaced, see [[StringUtils.wellFormed]]. Import
    * it where `JsonCodecMaker` builds a codec for schema text.
    */
  given wellFormedStrings: (JsonValueCodec[String] & JsonKeyCodec[String]) =
    new JsonValueCodec[String] with JsonKeyCodec[String] {
      override def encodeValue(x: String, out: JsonWriter): Unit =
        out.writeVal(StringUtils.wellFormed(x))

      override def encodeKey(x: String, out: JsonWriter): Unit =
        out.writeKey(StringUtils.wellFormed(x))

      override def decodeValue(in: JsonReader, default: String): String =
        throw UnsupportedOperationException("This codec only encodes")

      override def decodeKey(in: JsonReader): String =
        throw UnsupportedOperationException("This codec only encodes")

      override def nullValue: String = null
    }

  /** Serialize a YAML node to pretty JSON string
    */
  def yamlToJson(yaml: Yaml): String = NodeJson.write(yaml)

  /** Serialize a YAML node as pretty JSON straight to [[out]], skipping the string. */
  def writeJson(yaml: Yaml, out: OutputStream): Unit = NodeJson.write(yaml, out)

  /** Serialize a YAML node in [[format]]. */
  def write(yaml: Yaml, format: JsonOutputFormat): String =
    if (format == JsonOutputFormat.Json) yamlToJson(yaml) else yaml.write

  /** Serialize a YAML node in [[format]] straight to [[out]]. */
  def write(yaml: Yaml, format: JsonOutputFormat, out: OutputStream): Unit =
    if (format == JsonOutputFormat.Json) writeJson(yaml, out)
    else NodeYaml.write(yaml, out)

  /** Serialize the events that `emit` gives in [[format]], as [[write]] would their node. */
  def writeEvents(format: JsonOutputFormat)(emit: YamlSink => Unit): String =
    if (format == JsonOutputFormat.Json) NodeJson.writeEvents(emit) else NodeYaml.writeEvents(emit)

  /** Serialize the events that `emit` gives in [[format]] straight to [[out]]. */
  def writeEvents(format: JsonOutputFormat, out: OutputStream)(emit: YamlSink => Unit): Unit =
    if (format == JsonOutputFormat.Json) NodeJson.writeEvents(out)(emit)
    else NodeYaml.writeEvents(out)(emit)

  /** Serialize a schema in [[format]], with URIs in full if [[fullUris]]. */
  def writeSchema(schema: SchemaDefinition, fullUris: Boolean, format: JsonOutputFormat): String =
    writeEvents(format)(SchemaCodec.write(schema, _, fullUris))

  /** Serialize a schema in [[format]] straight to [[out]], with URIs in full if [[fullUris]]. */
  def writeSchema(
      schema: SchemaDefinition,
      fullUris: Boolean,
      format: JsonOutputFormat,
      out: OutputStream,
  ): Unit = writeEvents(format, out)(SchemaCodec.write(schema, _, fullUris))
}
