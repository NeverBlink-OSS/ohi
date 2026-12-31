package eu.neverblink.linkml.schemaview.expression

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import StringInterpolationExpression.{Literal, Substitution}
import eu.neverblink.linkml.schemaview.{AttributeView, SchemaIssues, SchemaView}

class StringInterpolationExpressionSpec extends AnyWordSpec, Matchers {

  private val schema = """
    |id: urn:test
    |name: test
    |imports:
    | - linkml:types
    |classes:
    |  C1:
    |    attributes:
    |      reference_value:
    |        range: string
    |      class:
    |        range: string
    |      other:
    |        range: string
    |      nested:
    |        range: Nested
    |        inlined: true
    |      nested_many:
    |        range: Nested
    |        inlined: true
    |        multivalued: true
    |      nested_ref:
    |        range: Identified
    |  C2:
    |    attributes:
    |      only_in_c2:
    |        range: string
    |  Nested:
    |    attributes:
    |      leaf:
    |        range: string
    |      deeper:
    |        range: Deeper
    |        inlined: true
    |  Deeper:
    |    attributes:
    |      bottom:
    |        range: string
    |  Identified:
    |    attributes:
    |      id:
    |        range: string
    |        identifier: true
  """.stripMargin

  private def parse(
      input: String,
  )(using AttributeView): Seq[StringInterpolationExpression.Element] =
    StringInterpolationExpression.parse(input) match {
      case Right(expr) => expr.elements
      case Left(error) => fail(s"Failed to parse '$input': $error")
    }

  private def parseError(input: String)(using AttributeView): String =
    StringInterpolationExpression.parse(input) match {
      case Right(expr) => fail(s"Expected '$input' to fail, but got ${expr.elements}")
      case Left(error) => error
    }

  "StringInterpolationExpression" should {
    given sv: SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
    given context: AttributeView = sv.classes("C1").attributeViews("reference_value")
    val attrReferenceValue = sv.classes("C1").attributeViews("reference_value")
    val attrClass = sv.classes("C1").attributeViews("class")
    val attrOther = sv.classes("C1").attributeViews("other")
    val attrNested = sv.classes("C1").attributeViews("nested")
    val attrLeaf = sv.classes("Nested").attributeViews("leaf")
    val attrDeeper = sv.classes("Nested").attributeViews("deeper")
    val attrBottom = sv.classes("Deeper").attributeViews("bottom")

    "parse a string with no substitutions" in {
      parse("No 'default_range' is defined in the schema") shouldBe
        Seq(Literal("No 'default_range' is defined in the schema"))
    }

    "parse a substitution in the middle of a string" in {
      parse("Unknown reference to element '{reference_value}'") shouldBe Seq(
        Literal("Unknown reference to element '"),
        Substitution(Seq(attrReferenceValue)),
        Literal("'"),
      )
    }

    "parse a substitution at the start of a string" in {
      parse("{other} is missing from the schema.") shouldBe Seq(
        Substitution(Seq(attrOther)),
        Literal(" is missing from the schema."),
      )
    }

    "parse multiple substitutions" in {
      parse("{reference_value}-{other}") shouldBe Seq(
        Substitution(Seq(attrReferenceValue)),
        Literal("-"),
        Substitution(Seq(attrOther)),
      )
    }

    "parse adjacent substitutions" in {
      parse("{reference_value}{other}{other}") shouldBe Seq(
        Substitution(Seq(attrReferenceValue)),
        Substitution(Seq(attrOther)),
        Substitution(Seq(attrOther)),
      )
    }

    "parse an empty string" in {
      parse("") shouldBe Seq()
    }

    "unescape doubled braces" in {
      parse("{{a}}") shouldBe Seq(Literal("{a}"))
    }

    "merge escapes into the surrounding literal" in {
      parse("a {{b}} {class} d") shouldBe Seq(
        Literal("a {b} "),
        Substitution(Seq(attrClass)),
        Literal(" d"),
      )
    }

    "parse a string that is only a substitution" in {
      parse("{reference_value}") shouldBe Seq(Substitution(Seq(attrReferenceValue)))
    }

    "unescape braces around a substitution" in {
      parse("{{{reference_value}}}") shouldBe Seq(
        Literal("{"),
        Substitution(Seq(attrReferenceValue)),
        Literal("}"),
      )
    }

    "unescape a brace on its own" in {
      parse("{{") shouldBe Seq(Literal("{"))
      parse("}}") shouldBe Seq(Literal("}"))
    }

    "resolve slots against the defining class of the context" in {
      given c2: AttributeView = sv.classes("C2").attributeViews("only_in_c2")
      parse("{only_in_c2}") shouldBe Seq(Substitution(Seq(c2)))
    }

    "reject a slot that belongs to a different class" in {
      given c2: AttributeView = sv.classes("C2").attributeViews("only_in_c2")
      parseError("{reference_value}") should include("reference_value")
    }

    "reject an unknown slot name, naming the slot and the class" in {
      val error = parseError("Hello {nope}")
      error should include("nope")
      error should include("C1")
    }

    "report the first unknown slot when there are several" in {
      parseError("{nope1} and {nope2}") should include("nope1")
    }

    "reject a slot name that is not trimmed" in {
      parseError("{ reference_value }") should include("reference_value")
    }

    "reject a lone closing brace" in {
      parseError("Hello }") should startWith("Unexpected '}' at character 7")
    }

    "reject an unclosed substitution" in {
      parseError("Hello {name") should startWith("Missing '}' for the '{' at character 7")
      parseError("Hello {") should startWith("Missing '}' for the '{' at character 7")
    }

    "reject an empty substitution" in {
      parseError("Hello {}") shouldBe "Empty slot name in '{}' at character 7"
    }

    "resolve a path into an inlined class" in {
      parse("{nested.leaf}") shouldBe Seq(Substitution(Seq(attrNested, attrLeaf)))
    }

    "resolve a path several levels deep" in {
      parse("in {nested.deeper.bottom}!") shouldBe Seq(
        Literal("in "),
        Substitution(Seq(attrNested, attrDeeper, attrBottom)),
        Literal("!"),
      )
    }

    "expose the path as written in the schema" in {
      parse("{nested.deeper.bottom}").head
        .asInstanceOf[Substitution].pathString shouldBe "nested.deeper.bottom"
    }

    "reject an unknown slot in a nested class, naming the nested class" in {
      val error = parseError("{nested.nope}")
      error should include("nope")
      error should include("Nested")
    }

    "reject descending into a multivalued inlined class" in {
      val error = parseError("{nested_many.leaf}")
      error should include("nested_many")
      error should include("multivalued")
    }

    "reject descending into a class reference" in {
      parseError("{nested_ref.id}") should include("nested_ref")
    }

    "reject descending into a plain type" in {
      parseError("{reference_value.leaf}") should include("reference_value")
    }

    "reject a path with an empty segment" in {
      parseError("{nested..leaf}") should include("nested..leaf")
      parseError("{.leaf}") should include(".leaf")
      parseError("{nested.}") should include("nested.")
    }
  }
}
