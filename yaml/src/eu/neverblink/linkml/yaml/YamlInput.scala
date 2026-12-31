package eu.neverblink.linkml.yaml

import eu.neverblink.yaml.{Yaml, YamlError, YamlOptions}

/** Reads YAML documents that people write, such as schemas. */
object YamlInput {

  /** Aliases are allowed, as Python LinkML reads them too. */
  val options: YamlOptions = YamlOptions(aliases = true)

  /** Parses a document. */
  def parse(text: String): Either[YamlError, Yaml] = Yaml.parse(text, options)

  /** Parses `text` and decodes it with `decode`. If `decode` throws a [[DecodeError]], the error
    * also gets the line of the text it is about.
    */
  def decode[T](text: String)(decode: Yaml => T): Either[YamlError, T] =
    this.decode(() => text)(decode)

  /** Parses the text that `read` gives and decodes it with `decode`. Calls `read` again only on a
    * [[DecodeError]], so the text isn't kept while decoding.
    */
  def decode[T](read: () => String)(decode: Yaml => T): Either[YamlError, T] =
    parse(read()).map { node =>
      try decode(node)
      catch { case e: DecodeError if e.line > 0 => throw e.withSource(read()) }
    }
}
