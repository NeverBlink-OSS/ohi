package eu.neverblink.linkml.yaml

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.virtuslab.yaml.*

import scala.collection.immutable.ListMap
import scala.util.Try

class NodeSinkSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  import NodeGen.node

  "NodeBuilder" should {
    "build the node of the events" in {
      forAll(node(4), minSuccessful(1000)) { n =>
        val builder = new NodeBuilder
        builder.node(n)
        builder.result() shouldBe n
        val events = new NodeBuilder
        new NodeSink {
          def mappingStart(): Unit = events.mappingStart()
          def mappingEnd(): Unit = events.mappingEnd()
          def sequenceStart(): Unit = events.sequenceStart()
          def sequenceEnd(): Unit = events.sequenceEnd()
          def scalar(value: String, tag: Tag): Unit = events.scalar(value, tag)
        }.node(n)
        events.result() shouldBe n
      }
    }
  }

  "NodeJson" should {
    "write events as it writes their node" in {
      forAll(node(4), minSuccessful(1000)) { n =>
        // A null key can't be written either way
        def result(write: => String) = Try(write).toEither.left.map(_.getClass)
        result(NodeJson.writeEvents(_.node(n))) shouldBe result(NodeJson.write(n))
      }
    }
  }

  "BareValues" should {
    "wrap the bare values of a dict only" in {
      val dict = Node.MappingNode(
        ListMap[Node, Node](
          StringNode("a") -> StringNode("x"),
          StringNode("b") -> Node.ScalarNode(null),
          StringNode("c") -> Node.MappingNode(StringNode("v") -> StringNode("y")),
          StringNode("d") -> Node.SequenceNode(StringNode("z")),
          Node.SequenceNode(StringNode("k")) -> StringNode("w"),
        ),
      )
      val builder = new NodeBuilder
      new LinkmlYamlCodec.BareValues(builder, "v").node(dict)
      def wrapped(n: Node) = Node.MappingNode(StringNode("v") -> n)
      builder.result() shouldBe Node.MappingNode(
        ListMap[Node, Node](
          StringNode("a") -> wrapped(StringNode("x")),
          StringNode("b") -> Node.ScalarNode(null),
          StringNode("c") -> Node.MappingNode(StringNode("v") -> StringNode("y")),
          StringNode("d") -> wrapped(Node.SequenceNode(StringNode("z"))),
          Node.SequenceNode(StringNode("k")) -> wrapped(StringNode("w")),
        ),
      )
    }

    "leave a value that is not a dict as it is" in {
      val builder = new NodeBuilder
      new LinkmlYamlCodec.BareValues(builder, "v").node(Node.SequenceNode(StringNode("x")))
      builder.result() shouldBe Node.SequenceNode(StringNode("x"))
    }
  }
}
