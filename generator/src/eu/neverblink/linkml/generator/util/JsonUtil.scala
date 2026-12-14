package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.generator.options.JsonOutputFormat
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.schemaview.SchemaCodec
import eu.neverblink.linkml.yaml.{NodeJson, NodeSink, NodeYaml}
import org.virtuslab.yaml.Node

import java.io.OutputStream

object JsonUtil {

  /** Serialize scala-yaml [[Node]] to pretty JSON string
    */
  def yamlToJson(yaml: Node): String = NodeJson.write(yaml)

  /** Serialize scala-yaml [[Node]] as pretty JSON straight to [[out]], skipping the string. */
  def writeJson(yaml: Node, out: OutputStream): Unit = NodeJson.write(yaml, out)

  /** Serialize scala-yaml [[Node]] in [[format]]. */
  def write(yaml: Node, format: JsonOutputFormat): String =
    if (format == JsonOutputFormat.Json) yamlToJson(yaml) else NodeYaml.write(yaml)

  /** Serialize scala-yaml [[Node]] in [[format]] straight to [[out]]. */
  def write(yaml: Node, format: JsonOutputFormat, out: OutputStream): Unit =
    if (format == JsonOutputFormat.Json) writeJson(yaml, out)
    else NodeYaml.write(yaml, out)

  /** Serialize the events that `emit` gives in [[format]], as [[write]] would their node. */
  def writeEvents(format: JsonOutputFormat)(emit: NodeSink => Unit): String =
    if (format == JsonOutputFormat.Json) NodeJson.writeEvents(emit) else NodeYaml.writeEvents(emit)

  /** Serialize the events that `emit` gives in [[format]] straight to [[out]]. */
  def writeEvents(format: JsonOutputFormat, out: OutputStream)(emit: NodeSink => Unit): Unit =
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
