package eu.neverblink.linkml.generator.pybridge

import eu.neverblink.linkml.generator.util.GeneratedHeader
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks the text of the files that [[PyBridgeGenerator]] writes. The tests in `pybridge/tests`
  * build and run them.
  */
class PyBridgeGeneratorSpec extends AnyWordSpec, Matchers {

  private def schema(id: String, classes: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: $id
           |name: test
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |default_prefix: test
           |imports:
           |  - linkml:types
           |default_range: string
           |classes:
           |$classes""".stripMargin,
      ),
    )

  /** The files of both backends. Those of the C extension backend are under `cext/`. */
  private def generate(sv: SchemaView): Map[String, String] = {
    given SchemaView = sv
    val generator = PyBridgeGenerator()
    val options = PyBridgeOptions(`package` = "test")
    generator.generate(options).toMap ++
      generator.generateCext(options).map((name, text) => s"cext/$name" -> text)
  }

  private val tagged = schema(
    "https://example.org/test",
    """  Named:
      |    mixin: true
      |    attributes:
      |      name:
      |  Labeled:
      |    mixin: true
      |    is_a: Named
      |    attributes:
      |      label:
      |  Tagged:
      |    description: "A NUL (\u0000) and a table:\n| a | b |\n| 1 | 2 |"
      |    mixins:
      |      - Named
      |      - Labeled
      |    attributes:
      |      code:
      |        description: "A NUL (\u0000) and a bar:\n| x |"
      |""".stripMargin,
  )

  "PyBridgeGenerator" should {
    "leave out a base class that another base class already inherits" in {
      val files = generate(tagged)
      files("test_bridge.py") should include("class Tagged(Labeled):")
      files("cext/test_bridge.py") should include("class Tagged(_cx.Tagged, Labeled):")
    }

    "fail on classes whose bases Python can't order" in {
      val sv = schema(
        "https://example.org/test",
        """  A:
          |    mixin: true
          |  B:
          |    mixin: true
          |  AB:
          |    mixin: true
          |    mixins: [A, B]
          |  BA:
          |    mixin: true
          |    mixins: [B, A]
          |  Both:
          |    mixins: [AB, BA]
          |""".stripMargin,
      )
      the[IllegalArgumentException] thrownBy generate(sv) should have message
        "Python can't order the parents of class 'Both' (AB, BA), because their own parents " +
        "come in conflicting orders. Change the order of its mixins to generate Python."
    }

    "escape descriptions and keep lines that start with a bar" in {
      val files = generate(tagged)
      for (name <- Seq("test_bridge.py", "cext/test_bridge.py")) {
        withClue(s"$name: ") {
          val py = files(name)
          py should include("\"\"\"A NUL (\\x00) and a table:\n| a | b |\n| 1 | 2 |\"\"\"")
          py should not include "\u0000"
        }
      }
      files("test_bridge.py") should include("\"A NUL (\\u0000) and a bar:\\n| x |\"")
      val c = files("cext/_test_cext.c")
      c should include("\"A NUL (\\000) and a bar:\\n| x |\"")
      c should not include "\u0000"
    }

    "write the usual header, even for a schema id that would end a C comment" in {
      val files = generate(schema("https://example.org/a*/b", "  Thing:\n"))
      files.foreach { (name, text) =>
        withClue(s"$name: ") {
          val prefix = if name.endsWith(".py") then "#" else "//"
          GeneratedHeader.startsHeader(text.linesIterator.next(), prefix) shouldBe true
          text.linesIterator.take(2).toSeq(1) shouldBe s"$prefix DO NOT EDIT."
        }
      }
    }
  }
}
