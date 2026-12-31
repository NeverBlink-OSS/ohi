package eu.neverblink.ohi.model

import eu.neverblink.linkml.yaml.{DecodeError, LinkmlYamlCodec, NodeJson}
import eu.neverblink.yaml.{Yaml, YamlError, YamlKind}
import scala.util.control.NonFatal

/** JSON text through the codecs of the generated classes. */
private[ohi] object ModelJson {

  /** @throws IllegalArgumentException if `text` cannot be parsed */
  def parse(text: String): Yaml = {
    // YAML ignores a leading byte order mark, but JSON text must not have one.
    require(!text.startsWith("\uFEFF"), "JSON text must not start with a byte order mark")
    Yaml.parse(text).fold(
      error => throw new IllegalArgumentException(message(error), error),
      identity,
    )
  }

  /** @throws IllegalArgumentException if `text` does not decode as a `T` */
  def decode[T](codec: LinkmlYamlCodec[T], text: String): T = decode(codec, parse(text))

  /** @throws IllegalArgumentException if `node` does not decode as a `T` */
  def decode[T](codec: LinkmlYamlCodec[T], node: Yaml): T =
    try codec.decode(node)
    catch {
      case cause: DecodeError =>
        val expected = cause.expected.fold(shortened(cause.problem))("expected " + _)
        throw new IllegalArgumentException(expected + at(cause.line, cause.column), cause)
      case cause: IllegalArgumentException => throw cause
      case NonFatal(cause) => throw new IllegalArgumentException(shortened(cause.getMessage), cause)
    }

  // Without the source line, which is the whole text when it is JSON on one line, as a service
  // usually returns it.
  private def message(error: YamlError): String = error.problem + at(error.line, error.column)

  private def at(line: Int, column: Int): String =
    if line > 0 then s" at line $line, column $column" else ""

  private def shortened(message: String): String = {
    val line = message.linesIterator.nextOption().getOrElse("")
    if line.length <= 200 then line else line.take(200) + "…"
  }

  def encode[T](codec: LinkmlYamlCodec[T], value: T): String = NodeJson.write(codec.encode(value))

  /** Whether `node` is text outside the enum of `codec`, so a value added to it after this build.
    */
  def isNew[T](codec: LinkmlYamlCodec[T], node: Yaml): Boolean = node match {
    case scalar @ Yaml.Scalar(_, YamlKind.Str) =>
      try {
        codec.decode(scalar)
        false
      } catch { case _: DecodeError => true }
    case _ => false
  }

  /** `node` with the value of `key` replaced, if it is a mapping with that key. */
  def updated(node: Yaml, key: String)(f: Yaml => Yaml): Yaml = node match {
    case mapping: Yaml.Mapping => mapping.updated(key)(f)
    case _ => node
  }
}
