package org.virtuslab.yaml

import eu.neverblink.linkml.yaml.NodeSink

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Builds the [[Node]] of the events it is given. It makes scalars with the given tag, which only
  * scala-yaml's own package can do.
  */
final class NodeBuilder extends NodeSink {
  // Each open collection: a builder of its entries, and for a mapping, its key once it is read
  private val open = new mutable.ArrayBuffer[NodeBuilder.Open](8)
  private var done: Node = null

  override def mappingStart(): Unit = open.addOne(new NodeBuilder.OpenMapping)

  override def sequenceStart(): Unit = open.addOne(new NodeBuilder.OpenSequence)

  override def mappingEnd(): Unit = end()

  override def sequenceEnd(): Unit = end()

  override def scalar(value: String, tag: Tag): Unit = add(new Node.ScalarNode(value, tag))

  override def node(n: Node): Unit = add(n)

  /** The node of the events so far, which must make one whole node. */
  def result(): Node = {
    if ((done eq null) || open.nonEmpty) throw new IllegalStateException("No whole node")
    done
  }

  private def end(): Unit = add(open.remove(open.length - 1).result())

  private def add(n: Node): Unit =
    if (open.isEmpty) done = n
    else open.last.add(n)
}

private object NodeBuilder {
  sealed trait Open {
    def add(n: Node): Unit
    def result(): Node
  }

  final class OpenSequence extends Open {
    private val nodes = Vector.newBuilder[Node]
    def add(n: Node): Unit = nodes.addOne(n)
    def result(): Node = Node.SequenceNode(nodes.result()*)
  }

  final class OpenMapping extends Open {
    private val entries = VectorMap.newBuilder[Node, Node]
    private var key: Node = null
    def add(n: Node): Unit =
      if (key eq null) key = n
      else {
        entries.addOne((key, n))
        key = null
      }
    def result(): Node = Node.MappingNode(entries.result())
  }
}
