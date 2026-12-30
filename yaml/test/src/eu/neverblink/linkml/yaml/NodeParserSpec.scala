package eu.neverblink.linkml.yaml

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import eu.neverblink.linkml.runtime.LinkmlAny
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

    "report collections nested too deep as an error" in {
      def nested(n: Int) = "[" * n + "]" * n
      NodeParser.parse(nested(NodeParser.MaxDepth), positions = false).isRight shouldBe true
      for (n <- Seq(NodeParser.MaxDepth + 1, 100_000))
        NodeParser.parse(nested(n), positions = true).left.map(_.msg) shouldBe
          Left("Collections are nested deeper than 1000 levels")
      NodeParser.parse("a: {b: " + nested(5000) + "}", positions = false).isLeft shouldBe true
    }
  }

  "anythingCodec" should {
    val literals = Seq(
      "",
      "---",
      "--- a",
      "...",
      "0",
      "-1",
      "1.5e3",
      ".inf",
      "0x1F",
      "true",
      "~",
      "null",
      "-",
      "a: b",
      " a",
      "a ",
      "#a",
      "'a'",
      "\"a\"",
      "a\\b",
      "chebi_ontology",
      "http://x.org/a#b",
    )

    "encode to the node that parsing gives" in {
      def check(text: String) =
        LinkmlYamlCodec.anythingCodec.encode(LinkmlAny(text)) shouldBe
          NodeParser.parse(text, positions = false).getOrElse(Node.ScalarNode(null))
      for (v <- literals) check(v + System.lineSeparator())
      forAll(NodeGen.scalar, minSuccessful(2000))(n => check(NodeYaml.write(n)))
    }

    "decode to the text NodeYaml writes" in {
      forAll(node(3), minSuccessful(1000)) { n =>
        LinkmlYamlCodec.anythingCodec.decode(n).value shouldBe NodeYaml.write(n)
      }
    }
  }

  "NodeParser without aliases" should {
    "parse JSON as before" in {
      val json = "{\"a\": [1, 2.5, null, true, \"&x *x\"]}"
      NodeParser.parse(json, positions = true, aliases = false) shouldBe parseYaml(json)
    }

    "reject anchors and aliases" in {
      for (doc <- Seq("a: &x b\n", "{\"a\": &x [1], \"b\": *x}", "a: *x\n"))
        NodeParser.parse(doc, positions = true, aliases = false).isLeft shouldBe true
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
