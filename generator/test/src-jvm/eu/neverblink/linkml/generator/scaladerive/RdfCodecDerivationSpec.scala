package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.net.URLClassLoader

/** Checks which classes [[RdfCodecDerivation]] leaves without a codec, and why, and that the codecs
  * of classes work for graphs with many objects.
  */
class RdfCodecDerivationSpec extends AnyWordSpec, Matchers {

  private def codecs(classes: String): String = {
    given SchemaView = schemaOf(classes)
    ScalaDeriveGenerator()
      .generate(ScalaGeneratorOptions(`package` = "generated"), Seq(RdfCodecDerivation())).head._2
  }

  private def schemaOf(classes: String): SchemaView = {
    val schema =
      s"""id: https://example.org/s
         |name: s
         |imports:
         |  - linkml:types
         |default_range: string
         |$classes""".stripMargin
    SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
  }

  "RdfCodecDerivation" should {
    "give the other classes a codec when one has none" in {
      val text = codecs(
        """classes:
          |  Good:
          |    attributes:
          |      name:
          |  Bad:
          |    attributes:
          |      a:
          |        slot_uri: https://example.org/same
          |      b:
          |        slot_uri: https://example.org/same
          |  HoldsBad:
          |    attributes:
          |      bad:
          |        range: Bad
          |""".stripMargin,
      )
      text should include("implicit lazy val goodRdfCodec: RObject[Good]")
      text should include("// No codec for Bad: in 'Bad', its slots 'a' and 'b' have the same URI")
      text should include(
        "// No codec for HoldsBad: in 'Bad', its slots 'a' and 'b' have the same URI",
      )
    }

    "refuse an enum with two values of the same meaning" in {
      codecs(
        """classes:
          |  C:
          |    attributes:
          |      e:
          |        range: E
          |enums:
          |  E:
          |    permissible_values:
          |      A:
          |        meaning: https://example.org/same
          |      B:
          |        meaning: https://example.org/same
          |""".stripMargin,
      ) should include("in 'C.e', two values of the enum 'E' have the same meaning")
    }

    "refuse ranges that the field can't tell apart" in {
      codecs(
        """classes:
          |  C:
          |    attributes:
          |      v:
          |        any_of:
          |          - range: integer
          |          - range: string
          |""".stripMargin,
      ) should include(
        "in 'C.v', the type of its field is String, but its values are of 'integer' or 'string'",
      )
    }
  }

  "The codec of a class" should {
    "read and write a graph with many objects" in {
      given SchemaView = schemaOf(
        """classes:
          |  Shape:
          |    abstract: true
          |    attributes:
          |      id:
          |        identifier: true
          |        range: uri
          |      kind:
          |        designates_type: true
          |      label:
          |        range: Label
          |        inlined: true
          |  Circle:
          |    is_a: Shape
          |  Square:
          |    is_a: Shape
          |  Label:
          |    attributes:
          |      text:
          |""".stripMargin,
      )
      val options = ScalaGeneratorOptions(`package` = "generated.rdfmany")
      // The compiler checks the types, and `result` is what the codecs did
      val check =
        """package generated.rdfmany
          |import eu.neverblink.linkml.rdf.*
          |import eu.neverblink.linkml.rdf.codec.RdfCodec
          |object Check {
          |  def result: (Boolean, String, Int, Int) = {
          |    val a = Circle(id = runtimeUri("a"), label = Some(Label(text = Some("A"))))
          |    val b = Square(id = runtimeUri("b"), label = Some(Label(text = Some("B"))))
          |    val shapes = RdfCodec.many(SRdfCodecs.shapeRdfCodec)
          |    val graph = Graph.Builder()
          |    shapes.encode(Seq(a, b), graph)
          |    val g = graph.result()
          |    (
          |      shapes.decode(g).toSet == Set[Shape](a, b),
          |      SRdfCodecs.squareRdfCodec.decodeAt(g, Iri("https://example.org/b")).id.original,
          |      RdfCodec.many(SRdfCodecs.circleRdfCodec).decode(g).size,
          |      RdfCodec.many(SRdfCodecs.labelRdfCodec).decode(g).size,
          |    )
          |  }
          |  private def runtimeUri(name: String) =
          |    eu.neverblink.linkml.runtime.Uri(s"https://example.org/$name")
          |}
          |""".stripMargin
      val files = ScalaGenerator().generate(options) ++
        ScalaDeriveGenerator().generate(options, Seq(RdfCodecDerivation())) ++
        Seq("Check.scala" -> check)
      val compiled = ScalaBatchCompiler.compile(Seq("many" -> files))
      compiled.errors shouldBe empty
      val loader =
        URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader)
      val module = loader.loadClass("generated.rdfmany.Check$").getField("MODULE$").get(null)
      // A label is part of its shape, so it isn't an object of the document
      module.getClass.getMethod("result").invoke(module) shouldBe
        (true, "https://example.org/b", 1, 0)
    }
  }

  "The metamodel" should {
    "have codecs that compile" in {
      given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))
      val options = ScalaGeneratorOptions(`package` = "generated.rdfmeta")
      val files = ScalaGenerator().generate(options) ++
        ScalaDeriveGenerator().generate(options, Seq(RdfCodecDerivation()))
      ScalaBatchCompiler.compile(Seq("meta" -> files)).errors shouldBe empty
    }
  }
}
