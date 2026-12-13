package eu.neverblink.linkml.yaml

import org.virtuslab.yaml.{Node, Tag}

/** Takes a YAML document as events, in the order a walk of its [[Node]] tree meets them. In a
  * mapping, each key is followed by its value.
  */
trait NodeSink {
  def mappingStart(): Unit
  def mappingEnd(): Unit
  def sequenceStart(): Unit
  def sequenceEnd(): Unit
  def scalar(value: String, tag: Tag): Unit

  /** A string, or null for `null`. */
  final def string(value: String): Unit =
    scalar(value, if (value eq null) Tag.nullTag else Tag.str)

  def node(n: Node): Unit = n match {
    case s: Node.ScalarNode => scalar(s.value, s.tag)
    case m: Node.MappingNode =>
      mappingStart()
      m.mappings.foreachEntry { (k, v) =>
        node(k)
        node(v)
      }
      mappingEnd()
    case s: Node.SequenceNode =>
      sequenceStart()
      s.nodes.foreach(node)
      sequenceEnd()
  }
}
