package eu.neverblink.linkml.yaml

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.virtuslab.yaml.*

class NodeParserSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {

  import NodeGen.node

  private val documents = Seq(
    "",
    "a",
    "a: 1\nb: [x, {y: 2}]\nc:\n  - d: e\n  - 'f'\n",
    "a: &x {b: 1}\nc: *x\nd: &y s\ne: *y\n",
    "a: *x\n",
    "--- a\n--- b\n",
    "a: [1, 2\n",
    "a: b\n---\nc: [\n",
    "? [a, b]\n: c\n",
    "a:\n  b: c\n d: e\n",
    "{\"a\": [1, 2.5, null, true, \"x\"]}",
  )

  private def withoutPositions(n: Node): Boolean = n.pos.isEmpty && (n match {
    case m: Node.MappingNode =>
      m.mappings.forall((k, v) => withoutPositions(k) && withoutPositions(v))
    case s: Node.SequenceNode => s.nodes.forall(withoutPositions)
    case _ => true
  })

  "NodeParser" should {
    "parse the same nodes as parseYaml, with positions" in {
      for (doc <- documents) NodeParser.parse(doc, positions = true) shouldBe parseYaml(doc)
      forAll(node(4), minSuccessful(500)) { n =>
        val text = NodeYaml.write(n)
        NodeParser.parse(text, positions = true) shouldBe parseYaml(text)
      }
    }

    "parse the same nodes as parseYaml, without positions" in {
      for (doc <- documents) {
        val parsed = NodeParser.parse(doc, positions = false)
        parsed.map(NodeYaml.write) shouldBe parseYaml(doc).map(NodeYaml.write)
        parsed.left.toOption.map(_.msg) shouldBe parseYaml(doc).left.toOption.map(_.msg)
        parsed.foreach(n => withoutPositions(n) shouldBe true)
      }
    }
  }

  "YamlInput.decode" should {
    "give a decode error its position" in {
      val error = intercept[DecodeError] {
        YamlInput.decode("a:\n  b: [1]\n") { n =>
          val b = n.asInstanceOf[Node.MappingNode].mappings.head._2
          LinkmlYamlCodec.decodeError("a string", b)
        }
      }
      error.position.map(_.start.line) shouldBe Some(1)
      error.getMessage should include("at 1:")
    }
  }
}
