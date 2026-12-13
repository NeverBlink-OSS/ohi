package eu.neverblink.linkml.yaml

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.virtuslab.yaml.*

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

class NodeYamlSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {

  import NodeGen.node

  "NodeYaml" should {
    "write the same text as asYaml" in {
      forAll(node(4), minSuccessful(2000)) { n =>
        NodeYaml.write(n) shouldBe n.asYaml
      }
    }

    "write the same bytes as asYaml to a stream" in {
      forAll(node(4), minSuccessful(200)) { n =>
        val out = new ByteArrayOutputStream()
        NodeYaml.write(n, out)
        out.toByteArray shouldBe n.asYaml.getBytes(UTF_8)
      }
    }

    "write text longer than its buffer" in {
      val long = "x" * 20000
      val n = Node.MappingNode(
        StringNode("a") -> Node.SequenceNode(StringNode(long), StringNode(long + "\n")),
      )
      NodeYaml.write(n) shouldBe n.asYaml
    }
  }
}
