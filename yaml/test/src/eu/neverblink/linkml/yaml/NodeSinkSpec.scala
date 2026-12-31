package eu.neverblink.linkml.yaml

import eu.neverblink.linkml.runtime.LinkmlAny
import eu.neverblink.yaml.{Yaml, YamlBuilder}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

class NodeSinkSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  import NodeGen.node

  "NodeJson" should {
    "write JSON that reads back the same" in {
      forAll(node(4), minSuccessful(1000)) { n =>
        // Numbers that JSON doesn't have, such as `.inf` and `0x1F`, are written as strings
        val read = Yaml.read(NodeJson.write(n))
        NodeJson.write(read) shouldBe NodeJson.write(n)
      }
    }
  }

  "BareValues" should {
    "wrap the bare values of a dict only" in {
      val dict = Yaml.map(
        "a" -> Yaml.string("x"),
        "b" -> Yaml.nullValue,
        "c" -> Yaml.map("v" -> Yaml.string("y")),
        "d" -> Yaml.seq(Yaml.string("z"), Yaml.seq()),
      )
      val builder = new YamlBuilder
      new LinkmlYamlCodec.BareValues(builder, "v").node(dict)
      def wrapped(n: Yaml) = Yaml.map("v" -> n)
      builder.result() shouldBe Yaml.map(
        "a" -> wrapped(Yaml.string("x")),
        "b" -> Yaml.nullValue,
        "c" -> Yaml.map("v" -> Yaml.string("y")),
        "d" -> wrapped(Yaml.seq(Yaml.string("z"), Yaml.seq())),
      )
    }

    "leave a value that is not a dict as it is" in {
      val builder = new YamlBuilder
      new LinkmlYamlCodec.BareValues(builder, "v").node(Yaml.seq(Yaml.string("x")))
      builder.result() shouldBe Yaml.seq(Yaml.string("x"))
    }
  }

  "anythingCodec" should {
    "read back any node" in {
      forAll(node(3), minSuccessful(1000)) { n =>
        val any = LinkmlYamlCodec.anythingCodec.decode(n)
        any.value shouldBe n.write
        LinkmlYamlCodec.anythingCodec.encode(any) shouldBe n
      }
    }

    "keep empty collections and document markers" in {
      for (n <- Seq(Yaml.seq(), Yaml.Mapping.empty, Yaml.string("---"), Yaml.string("...")))
        LinkmlYamlCodec.anythingCodec.encode(LinkmlYamlCodec.anythingCodec.decode(n)) shouldBe n
    }

    "give null for text that is not YAML" in {
      LinkmlYamlCodec.anythingCodec.encode(LinkmlAny("[")) shouldBe Yaml.nullValue
    }
  }

  "YamlInput.decode" should {
    "give a decode error its place and the line there" in {
      val error = intercept[DecodeError] {
        YamlInput.decode("a:\n  b: [1]\n")(n =>
          LinkmlYamlCodec.decodeError("a string", n("a")("b")),
        )
      }
      (error.line, error.column) shouldBe (2, 6)
      error.getMessage shouldBe "Expected a string at line 2, column 6\n  b: [1]\n     ^"
    }

    "read aliases, up to a limit" in {
      YamlInput.parse("a: &x {b: 1}\nc: *x\n") shouldBe Yaml.parse("a: {b: 1}\nc: {b: 1}\n")
      val laughs = (0 to 8).map { i =>
        val items = Seq.fill(10)(if (i == 0) "lol" else s"*a${i - 1}")
        items.mkString(s"l$i: &a$i [", ",", "]")
      }
      YamlInput.parse(laughs.mkString("\n")).left.map(_.problem) shouldBe
        Left("The aliases repeat more than 1000000 nodes")
    }
  }
}
