package eu.neverblink.linkml.generator

import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator
import eu.neverblink.linkml.generator.frictionless.FrictionlessGenerator
import eu.neverblink.linkml.generator.graphql.GraphQlGenerator
import eu.neverblink.linkml.generator.javagen.JavaGenerator
import eu.neverblink.linkml.generator.jsonldcontext.JsonLdContextGenerator
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.kotlin.KotlinGenerator
import eu.neverblink.linkml.generator.ossie.OssieGenerator
import eu.neverblink.linkml.generator.owl.OwlGenerator
import eu.neverblink.linkml.generator.pydantic.PydanticGenerator
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.rust.RustGenerator
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.shacl.ShaclGenerator
import eu.neverblink.linkml.generator.typescript.TypeScriptGenerator
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks that generators fail if two schema elements get the same name in the output. */
class NameClashSpec extends AnyWordSpec, Matchers {
  import NameClashSpec.*

  for clash <- clashes do
    s"With ${clash.name}, the generator" should {
      for (generator, generate) <- generators do
        if clash.fails(generator) then
          s"fail for $generator" in {
            val message =
              (the[IllegalArgumentException] thrownBy generate(using clash.sv)).getMessage
            clash.elements.foreach(e => message should include(s"'$e'"))
            message should include("one of them to generate")
          }
        else s"work for $generator" in { generate(using clash.sv) }
    }
}

object NameClashSpec {

  private val generators: Seq[(String, SchemaView ?=> Any)] = Seq(
    "Scala" -> ScalaGenerator().generate().toSeq,
    "Java" -> JavaGenerator().generate(),
    "Kotlin" -> KotlinGenerator().generate(),
    "Rust" -> RustGenerator().generateFiles(),
    "Python" -> PydanticGenerator().serialize(),
    "TypeScript" -> TypeScriptGenerator().serialize(),
    "GraphQL" -> GraphQlGenerator().serialize(),
    "JSON Schema" -> JsonSchemaGenerator().serialize(),
    "JSON-LD" -> JsonLdContextGenerator().serialize(),
    "Frictionless" -> FrictionlessGenerator().serialize(),
    "Ossie" -> OssieGenerator().serialize(),
    "ER diagram" -> ErDiagramGenerator().serialize(),
    "SHACL" -> ShaclGenerator().serialize(),
    "OWL" -> OwlGenerator().serialize(),
    "RDFS" -> RdfsGenerator().serialize(),
  )

  /** @param elements
    *   the elements that the error message must include
    * @param fails
    *   the generators that must fail
    */
  private final case class Clash(
      name: String,
      elements: Seq[String],
      fails: Set[String],
      schema: String,
  ) {
    lazy val sv: SchemaView = SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/clash/
           |name: clash
           |default_prefix: https://example.org/clash/
           |imports: [linkml:types]
           |default_range: string
           |$schema""".stripMargin,
      ),
    )
  }

  private def thing(attributes: String): String =
    s"""  Thing:
       |    tree_root: true
       |    attributes:
       |      id: {identifier: true}
       |$attributes""".stripMargin

  private val rdf = Set("SHACL", "OWL", "RDFS")
  private val code = Set("Scala", "Java", "Kotlin", "Rust", "Python", "TypeScript")
  private val sameSlotName = Set("Scala", "Java", "Kotlin", "GraphQL", "JSON-LD") ++ rdf

  private val clashes: Seq[Clash] = Seq(
    Clash(
      "two slots `foo_bar` and `fooBar`",
      Seq("foo_bar", "fooBar"),
      sameSlotName,
      "classes:\n" + thing("      foo_bar: {}\n      fooBar: {range: integer}\n"),
    ),
    Clash(
      "a slot `fooBar` and an inherited slot `foo_bar`",
      Seq("foo_bar", "fooBar"),
      sameSlotName,
      "classes:\n" + thing("      fooBar: {}\n    is_a: Base\n") +
        "  Base:\n    attributes:\n      foo_bar: {}\n",
    ),
    Clash(
      "two slots with the same alias",
      Seq("one", "two"),
      code ++ Set("JSON Schema", "JSON-LD", "Frictionless", "Ossie"),
      "classes:\n" + thing("      one: {alias: same}\n      two: {alias: same}\n"),
    ),
    Clash(
      "two classes `foo bar` and `FooBar`",
      Seq("foo bar", "FooBar"),
      code ++ rdf ++ Set("GraphQL", "JSON Schema", "Frictionless", "Ossie", "ER diagram"),
      "classes:\n" + thing(
        "      a: {range: foo bar, inlined: true}\n      b: {range: FooBar, inlined: true}\n",
      ) +
        """  foo bar: {attributes: {id: {identifier: true}}}
          |  FooBar: {attributes: {id: {identifier: true}}}
          |""".stripMargin,
    ),
    Clash(
      "a class `FooBar` and an enum `foo_bar`",
      Seq("foo_bar", "FooBar"),
      code ++ Set("GraphQL", "JSON Schema", "Ossie", "OWL", "RDFS"),
      "classes:\n" + thing("      a: {range: foo_bar}\n      b: {range: FooBar}\n") +
        """  FooBar: {attributes: {c: {}}}
          |enums:
          |  foo_bar: {permissible_values: {x: {}}}
          |""".stripMargin,
    ),
    Clash(
      "two functions `foo_bar` and `fooBar`",
      Seq("foo_bar", "fooBar"),
      Set("Scala", "Java", "Python", "TypeScript"),
      "classes:\n" + thing("") +
        """functions:
          |  foo_bar: {parameters: Thing, returns: Thing}
          |  fooBar: {returns: Thing}
          |""".stripMargin,
    ),
    Clash(
      "two function parameters `foo_bar` and `fooBar`",
      Seq("foo_bar", "fooBar"),
      Set("Scala", "Java", "Kotlin", "Python", "GraphQL") ++ rdf,
      "classes:\n" + thing("") +
        """  Args: {attributes: {foo_bar: {}, fooBar: {}}}
          |functions:
          |  go: {parameters: Args, returns: Thing}
          |""".stripMargin,
    ),
    Clash(
      "elements with the same explicit URI",
      Nil,
      Set.empty,
      "classes:\n" +
        thing(
          """      one: {slot_uri: https://example.org/shared}
            |      two: {slot_uri: https://example.org/shared}
            |""".stripMargin,
        ) +
        """  A: {class_uri: https://example.org/Shared, attributes: {id: {identifier: true}}}
          |  B: {class_uri: https://example.org/Shared, attributes: {id: {identifier: true}}}
          |""".stripMargin,
    ),
    Clash(
      "two enum values `foo_bar` and `fooBar`",
      Nil,
      Set.empty,
      "classes:\n" + thing("      a: {range: Color}\n") +
        "enums:\n  Color: {permissible_values: {foo_bar: {}, fooBar: {}}}\n",
    ),
  )
}
