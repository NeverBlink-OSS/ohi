package eu.neverblink.linkml.yaml

import org.virtuslab.yaml.{Node, NodeParser, YamlError}

/** Reads YAML without source positions, which in a large document take more memory than the nodes.
  */
object YamlInput {

  /** Parses `text` and decodes it with `decode`. If `decode` throws a [[DecodeError]], parses
    * `text` again with positions, so the error says where it is.
    */
  def decode[T](text: String)(decode: Node => T): Either[YamlError, T] =
    try NodeParser.parse(text, positions = false).map(decode)
    catch { case _: DecodeError => NodeParser.parse(text, positions = true).map(decode) }
}
