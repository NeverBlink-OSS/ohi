package eu.neverblink.linkml.yaml

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.virtuslab.yaml.*

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.immutable.ListMap

class NodeYamlSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {

  import NodeGen.node

  /** Whether `n` has a string that `asYaml` writes plain and NodeYaml quotes: a key that PyYAML
    * reads as other than a string, or the value `<<` or `=`.
    */
  private def hasYaml11String(n: Node): Boolean = n match {
    case m: Node.MappingNode =>
      m.mappings.exists { (k, v) =>
        (k match {
          case s: Node.ScalarNode => s.tag == Tag.str && PlainScalar.isYaml11NonString(s.value)
          case other => hasYaml11String(other)
        }) || hasYaml11String(v)
      }
    case s: Node.SequenceNode => s.nodes.exists(hasYaml11String)
    case s: Node.ScalarNode => s.tag == Tag.str && (s.value == "<<" || s.value == "=")
  }

  "NodeYaml" should {
    "write the same text as asYaml" in {
      forAll(node(4), minSuccessful(2000)) { n =>
        whenever(!hasYaml11String(n))(NodeYaml.write(n) shouldBe n.asYaml)
      }
    }

    "write the same bytes as asYaml to a stream" in {
      forAll(node(4), minSuccessful(200)) { n =>
        whenever(!hasYaml11String(n)) {
          val out = ByteArrayOutputStream()
          NodeYaml.write(n, out)
          out.toByteArray shouldBe n.asYaml.getBytes(UTF_8)
        }
      }
    }

    "quote a key that PyYAML reads as other than a string" in {
      val keys = Seq("yes", "On", "1_000", "2001-12-14", "<<", "=", "name")
      val node = Node.MappingNode(ListMap.from(keys.map(k => StringNode(k) -> StringNode("v"))))
      NodeYaml.write(node) shouldBe Seq(
        "\"yes\": v",
        "\"On\": v",
        "\"1_000\": v",
        "\"2001-12-14\": v",
        "\"<<\": v",
        "\"=\": v",
        "name: v",
      ).map(_ + YamlWriter.Newline).mkString
    }

    "quote the values << and =, which PyYAML can't read" in {
      NodeYaml.write(StringNode("<<")) shouldBe "\"<<\"" + YamlWriter.Newline
      NodeYaml.write(StringNode("=")) shouldBe "\"=\"" + YamlWriter.Newline
      NodeYaml.write(StringNode("yes")) shouldBe "yes" + YamlWriter.Newline
    }

    "write text longer than its buffer" in {
      val long = "x" * 20000
      val n = Node.MappingNode(
        StringNode("a") -> Node.SequenceNode(StringNode(long), StringNode(long + "\n")),
      )
      NodeYaml.write(n) shouldBe n.asYaml
    }

    "escape the characters that PyYAML reads as line breaks, and the byte order mark" in {
      NodeYaml.write(StringNode("a\u2028b\u2029c\uFEFFd")) shouldBe
        "\"a\\u2028b\\u2029c\\ufeffd\"" + YamlWriter.Newline
    }

    "write the tag before a value that would not read back with it" in {
      val text = "a: !!int \"1\\nclasses: x\"" + YamlWriter.Newline
      val node = NodeParser.parse(text, positions = false).toOption.get
      NodeYaml.write(node) shouldBe text
    }

    "write a value plain if it reads back with its tag" in {
      val node = NodeParser.parse("a: !!int \"12\"", positions = false).toOption.get
      NodeYaml.write(node) shouldBe "a: 12" + YamlWriter.Newline
    }
  }
}
