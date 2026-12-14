package eu.neverblink.linkml.yaml

import org.virtuslab.yaml.Node

import java.io.{OutputStream, OutputStreamWriter, StringWriter, Writer}
import java.nio.charset.StandardCharsets.UTF_8

/** Writes scala-yaml [[Node]]s as YAML, with the same text as `asYaml`, but without holding the
  * whole text when written to a stream.
  */
object NodeYaml {

  def write(yaml: Node): String = {
    val out = new StringWriter
    // Most nodes written to a string are small, such as annotation values
    val writer = new YamlWriter(out, 256)
    writer.node(yaml)
    writer.flush()
    out.toString
  }

  /** Writes `yaml` as UTF-8 to `out`. */
  def write(yaml: Node, out: OutputStream): Unit = write(yaml, new OutputStreamWriter(out, UTF_8))

  def write(yaml: Node, out: Writer): Unit = writeEvents(out)(_.node(yaml))

  /** Writes the events that `emit` gives, as [[write]] would their node. */
  def writeEvents(emit: NodeSink => Unit): String = {
    val out = new StringWriter
    writeEvents(out)(emit)
    out.toString
  }

  /** Writes the events that `emit` gives as UTF-8 to `out`. */
  def writeEvents(out: OutputStream)(emit: NodeSink => Unit): Unit =
    writeEvents(new OutputStreamWriter(out, UTF_8))(emit)

  def writeEvents(out: Writer)(emit: NodeSink => Unit): Unit = {
    val writer = new YamlWriter(out)
    emit(writer)
    writer.flush()
  }
}
