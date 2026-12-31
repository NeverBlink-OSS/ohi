package eu.neverblink.linkml.yaml

import eu.neverblink.yaml.{Yaml, YamlSink, YamlWriter}

import java.io.{OutputStream, OutputStreamWriter, StringWriter, Writer}
import java.nio.charset.StandardCharsets.UTF_8

/** Writes nodes as YAML, without holding the whole text when written to a stream. */
object NodeYaml {

  /** Writes `yaml` as UTF-8 to `out`. */
  def write(yaml: Yaml, out: OutputStream): Unit = yaml.write(OutputStreamWriter(out, UTF_8))

  /** Writes the events that `emit` gives, as `Yaml.write` would their node. */
  def writeEvents(emit: YamlSink => Unit): String = {
    val out = StringWriter()
    writeEvents(out)(emit)
    out.toString
  }

  /** Writes the events that `emit` gives as UTF-8 to `out`. */
  def writeEvents(out: OutputStream)(emit: YamlSink => Unit): Unit =
    writeEvents(OutputStreamWriter(out, UTF_8))(emit)

  def writeEvents(out: Writer)(emit: YamlSink => Unit): Unit = {
    val writer = new YamlWriter(out)
    emit(writer)
    writer.flush()
  }
}
