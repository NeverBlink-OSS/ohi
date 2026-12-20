package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.yaml.LinkmlYamlCodec
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class JsonUtilSpec extends AnyWordSpec, Matchers {
  import JsonUtilSpec.*

  "JsonUtil.yamlToJson" should {
    "serialize a class with one field as an object" in {
      JsonUtil.yamlToJson(summon[LinkmlYamlCodec[Wrapper]].encode(Wrapper("abc"))) shouldBe
        """{
          |  "v": "abc"
          |}""".stripMargin
    }
    "serialize a class with one field annotated with '@flatten' as its value" in {
      val holder = Holder(Flat("abc"), Uri("https://example.org/x"), Reference("y"))
      JsonUtil.yamlToJson(summon[LinkmlYamlCodec[Holder]].encode(holder)) shouldBe
        """{
          |  "flat": "abc",
          |  "uri": "https://example.org/x",
          |  "ref": "y"
          |}""".stripMargin
    }
    "replace a lone surrogate with U+FFFD" in {
      JsonUtil.yamlToJson(summon[LinkmlYamlCodec[Wrapper]].encode(Wrapper("a\uD800b"))) shouldBe
        "{\n  \"v\": \"a\uFFFDb\"\n}"
    }
  }
}

object JsonUtilSpec {
  final case class Wrapper(v: String) derives LinkmlYamlCodec

  @flatten final case class Flat(v: String)

  final case class Holder(flat: Flat, uri: Uri, ref: Reference[Wrapper]) derives LinkmlYamlCodec
}
