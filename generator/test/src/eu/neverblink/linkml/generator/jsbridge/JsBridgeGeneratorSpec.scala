package eu.neverblink.linkml.generator.jsbridge

import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks the text of the files that [[JsBridgeGenerator]] writes. The tests in `jsbridge/tests`
  * build and run them.
  */
class JsBridgeGeneratorSpec extends AnyWordSpec, Matchers {

  private def schema(elements: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/test
           |name: test
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |default_prefix: test
           |imports:
           |  - linkml:types
           |default_range: string
           |$elements""".stripMargin,
      ),
    )

  private def generate(sv: SchemaView, implementation: Option[String] = None): Map[String, String] =
    JsBridgeGenerator(using sv).generate(JsBridgeOptions("test.pkg", implementation)).toMap

  "JsBridgeGenerator" should {
    "name the files after the schema" in {
      generate(schema("classes: {A: {}}")).keySet shouldBe Set("TestBridge.scala", "test.d.ts")
    }

    "use camelCase properties, and the names of the schema as keys" in {
      val files = generate(
        schema(
          """classes:
          |  Book:
          |    attributes:
          |      page_count: {range: integer, required: true}
          |      type: {}
          |      copy: {}
          |""".stripMargin,
        ),
      )
      files("TestBridge.scala") should include(
        """jb.one("pageCount", "page_count", jb.types.int)((x: Book) => x.pageCount)""",
      )
      val types = files("test.d.ts")
      types should include("  readonly pageCount: number;\n")
      // The parameter of `new Book(...)`, where only the required field has to be given
      types should include("  pageCount: number;\n")
      types should include("  type?: string | null;\n")
      // Every object has a method `copy`
      types should include("  readonly copy_: string | undefined;\n")
    }

    "declare an inherited field again only if its type differs" in {
      val types = generate(
        schema(
          """classes:
          |  Named:
          |    attributes:
          |      name: {}
          |      note: {}
          |  Person:
          |    is_a: Named
          |    slot_usage:
          |      name: {required: true}
          |""".stripMargin,
        ),
      )("test.d.ts")
      types should include("export interface Person extends Named, bridge.Model {\n  copy(")
      types should include(
        "export interface PersonInit {\n  name: string;\n  note?: string | null;",
      )
    }

    "escape `*/` in descriptions" in {
      val types = generate(schema("classes: {A: {description: 'a */ b'}}"))("test.d.ts")
      types should include("/** a *\\/ b */\n")
    }

    "bridge functions only with an implementation" in {
      val sv = schema(
        """classes:
          |  Request: {attributes: {text: {}}}
          |  Failed: {}
          |functions:
          |  look_up:
          |    parameters: Request
          |    returns: integer
          |    errors: [Failed]
          |""".stripMargin,
      )
      generate(sv)("test.d.ts") should not include "lookUp"
      val files = generate(sv, Some("test.pkg.Impl"))
      files("test.d.ts") should include(
        "/** @throws {FailedException} */\n" +
          "export function lookUp(parameters?: Request | RequestInit): number;\n",
      )
      files("TestBridge.scala") should include("implementation.lookUp(text = p.text)")
    }

    "refuse two exports with the same name" in {
      val e = the[IllegalArgumentException] thrownBy generate(
        schema("classes: {Book: {}, BookInit: {}}"),
      )
      e.getMessage should include("both have the name 'BookInit'")
    }

    "refuse a class with the name of the bridge object" in {
      val e = the[IllegalArgumentException] thrownBy generate(schema("classes: {TestBridge: {}}"))
      e.getMessage should include("'TestBridge' has the name 'TestBridge'")
    }

    "refuse a function with `linkml:Any` as an error" in {
      val sv = schema(
        """classes: {Anything: {class_uri: linkml:Any}}
          |functions: {look_up: {errors: [Anything]}}
          |""".stripMargin,
      )
      val e = the[IllegalArgumentException] thrownBy generate(sv, Some("test.pkg.Impl"))
      e.getMessage should include("'look_up' has the error 'Anything'")
    }

    "export the names of the properties, so that the linker doesn't use them" in {
      val scala =
        generate(schema("classes: {A: {attributes: {r: {}, to: {}}}}"))("TestBridge.scala")
      scala should include("""@JSExport("r") def `property r`""")
      scala should include("""@JSExport("to") def `property to`""")
    }

    "declare which plain objects a field with subclasses takes" in {
      val types = generate(
        schema(
          """classes:
          |  Loan: {abstract: true, attributes: {kind: {designates_type: true}}}
          |  RoomLoan: {is_a: Loan}
          |  Shape: {abstract: true}
          |  Circle: {is_a: Shape}
          |  Holder:
          |    attributes:
          |      loan: {range: Loan, inlined: true}
          |      shape: {range: Shape, inlined: true}
          |""".stripMargin,
        ),
      )("test.d.ts")
      types should include(
        """  loan?: Loan | bridge.Designated<RoomLoanInit, "kind", "RoomLoan"> | null;""",
      )
      types should include("  shape?: Shape | null;\n")
    }

    "refuse a function whose parameters are an abstract class" in {
      val sv = schema(
        """classes: {Request: {abstract: true}}
          |functions: {look_up: {parameters: Request}}
          |""".stripMargin,
      )
      val e = the[IllegalArgumentException] thrownBy generate(sv, Some("test.pkg.Impl"))
      e.getMessage should include("'look_up'")
    }
  }
}
