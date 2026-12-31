package eu.neverblink.linkml.agents

import eu.neverblink.linkml.yaml.YamlInput
import eu.neverblink.yaml.{Yaml as Node, YamlKind}

/** Loose reading of YAML documents, for files that have no fixed schema. */
object Yaml {

  /** The document, or None for an empty one. */
  def parse(text: String): Either[String, Option[Node]] =
    if text.trim.isEmpty then Right(None)
    else YamlInput.parse(text).left.map(_.getMessage).map(Some(_))

  def load(text: String): Option[Node] =
    parse(text).fold(e => throw IllegalArgumentException(e), identity)

  extension (node: Node) {
    def entries: Seq[(String, Node)] = node match {
      case m: Node.Mapping => m.entries.toSeq
      case _ => Seq.empty
    }

    def items: Seq[Node] = node match {
      case s: Node.Sequence => s.items
      case _ => Seq.empty
    }

    /** The value of a scalar, or None for null and for collections. */
    def text: Option[String] = node.asString

    /** Like Python's truthiness of the loaded value. */
    def isTrue: Boolean = node match {
      case Node.Scalar(_, YamlKind.Bool) => node.asBoolean.contains(true)
      case s: Node.Scalar => s.asString.exists(_.nonEmpty)
      case _ => entries.nonEmpty || items.nonEmpty
    }
  }
}
