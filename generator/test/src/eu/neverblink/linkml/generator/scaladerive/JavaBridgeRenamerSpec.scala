package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class JavaBridgeRenamerSpec extends AnyWordSpec, Matchers {
  "JavaBridgeRenamer" should {
    "fail on two slots with the same Java name" in {
      given SchemaView = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromString(
          """id: https://example.org/test
          |name: test
          |prefixes:
          |  linkml: https://w3id.org/linkml/
          |imports:
          |  - linkml:types
          |default_range: string
          |classes:
          |  Page:
          |    attributes:
          |      URL:
          |      url:
          |""".stripMargin,
        ),
      )
      val ex = the[IllegalArgumentException] thrownBy
        ScalaDeriveGenerator().generate(ScalaGeneratorOptions(), Seq(JavaBridgeDerivation))
      ex.getMessage should be(
        "Slots 'URL' and 'url' of class 'Page' both map to the Java name 'url'. " +
          "Rename or alias one of them to generate Java.",
      )
    }
  }
}
