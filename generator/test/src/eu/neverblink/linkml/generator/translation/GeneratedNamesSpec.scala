package eu.neverblink.linkml.generator.translation

import eu.neverblink.linkml.generator.csharp.CSharpGenerator
import eu.neverblink.linkml.generator.docs.DocsGenerator
import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator
import eu.neverblink.linkml.generator.frictionless.FrictionlessGenerator
import eu.neverblink.linkml.generator.graphql.GraphQlGenerator
import eu.neverblink.linkml.generator.javagen.JavaGenerator
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.kotlin.KotlinGenerator
import eu.neverblink.linkml.generator.neo4j.Neo4jOntologyGenerator
import eu.neverblink.linkml.generator.options.*
import eu.neverblink.linkml.generator.ossie.{OssieGenerator, OssieRelationships}
import eu.neverblink.linkml.generator.pydantic.PydanticGenerator
import eu.neverblink.linkml.generator.rust.RustGenerator
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.typescript.TypeScriptGenerator
import eu.neverblink.linkml.schemaview.{
  ClassAttributeView,
  ClassView,
  EnumAttributeView,
  EnumView,
  IncludeAllReachabilityQuery,
  SchemaReachabilityQuery,
  SchemaView,
}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.util.matching.Regex

/** Checks that the names in the translation dictionaries are the ones in the generated output. */
class GeneratedNamesSpec extends AnyWordSpec, Matchers {
  import GeneratedNamesSpec.*

  "The dictionary" should {
    "cover every generator with names" in {
      TranslationGenerator.targets.toSet shouldBe outputs.keySet ++ Set("base", "uri")
    }

    for (target, output) <- outputs do
      s"have the names in the $target output" when {
        for (name, model) <- models do
          s"generated from '$name'" in {
            given sv: SchemaView = model()
            val names = output.names(sv)
            val dictionary = TranslationGenerator()
              .generate(TranslationGeneratorOptions(target = target, derivedAttributes = true))
            val classes = sv.classes.values.filter(c => !c.isAny && output.hasClass(c))
            val enums = sv.enums.values.filter(output.hasEnum)
            check(classes.map(c => dictionary.classes(c.name)), names.types)
            check(enums.map(e => dictionary.enums(e.name)), names.types)
            check(
              classes.filter(output.hasAttributes)
                .flatMap(c => dictionary.classAttributes(c.name).values),
              names.slots,
            )
            check(
              sv.enums.values.filter(output.hasValues).flatMap(e =>
                dictionary.permissibleValues(e.name).values,
              ),
              names.values,
            )
          }
      }
  }

  private def check(dictionary: Iterable[String], generated: Set[String]): Unit =
    dictionary.toSet.diff(generated) shouldBe empty
}

object GeneratedNamesSpec {

  /** The names that some output declares. */
  private final case class Names(types: Set[String], slots: Set[String], values: Set[String])

  private final case class Output(
      names: SchemaView => Names,
      hasClass: ClassView => Boolean = _ => true,
      hasAttributes: ClassView => Boolean = _ => true,
      hasEnum: EnumView => Boolean = _ => true,
      hasValues: EnumView => Boolean = _ => true,
  )

  /** All first groups of the pattern, which is matched in each line. */
  private def all(pattern: String, text: String): Set[String] = {
    val regex = Regex(pattern)
    // Scala.js has no multi-line regular expressions
    text.linesIterator.flatMap(regex.findAllMatchIn(_).map(_.group(1))).toSet
  }

  private def names(text: String, types: String, slots: String, values: String): Names =
    Names(all(types, text), all(slots, text), all(values, text))

  /** All strings of a JSON document. */
  private def strings(json: String): Names = {
    val found = all("\"((?:[^\"\\\\]|\\\\.)*)\"", json)
      .map(s => Regex("\\\\(.)").replaceAllIn(s, m => Regex.quoteReplacement(m.group(1))))
    Names(found, found, found)
  }

  private def code(files: Iterable[(String, String)]): String = files.map(_._2).mkString("\n")

  private val outputs: Map[String, Output] = Map(
    "java" -> Output(
      sv =>
        names(
          code(JavaGenerator(using sv).generate(JavaGeneratorOptions(pruningMode = Skip))),
          """^public .*?(?:class|enum) (\w+)""",
          """^    private .* (\w+)(?: = .*)?;$""",
          """^    (\w+)\("""",
        ),
      hasEnum = JavaGenerator.definesEnum,
      hasValues = JavaGenerator.definesEnum,
    ),
    "kotlin" -> Output(
      sv =>
        names(
          KotlinGenerator(using sv).generate(KotlinGeneratorOptions(pruningMode = Skip)),
          """(?:class|interface) (\w+)""",
          """^\s+(?:override )?val (\w+):""",
          """^    (\w+)\("""",
        ),
      hasEnum = KotlinGenerator.definesEnum,
      hasValues = KotlinGenerator.definesEnum,
    ),
    "csharp" -> Output(
      sv =>
        names(
          CSharpGenerator(using sv).generate(CSharpGeneratorOptions(pruningMode = Skip)),
          """^public (?:sealed record|interface|enum) (\w+)""",
          """^    public (?:required )?\S.* (\w+) \{ get; init; \}""",
          """^    (\w+),$""",
        ),
      hasEnum = CSharpGenerator.definesEnum,
      hasValues = CSharpGenerator.definesEnum,
    ),
    "pydantic" -> Output(
      sv =>
        names(
          PydanticGenerator(using sv).serialize(PydanticGeneratorOptions(pruningMode = Skip)),
          """^class (\w+)\(""",
          """^    (\w+): """,
          """^    (\w+) = """",
        ),
      hasEnum = PydanticGenerator.definesEnum,
      hasValues = PydanticGenerator.definesEnum,
    ),
    "typescript" -> Output { sv =>
      val text = TypeScriptGenerator(using sv)
        .serialize(TypeScriptGeneratorOptions(pruningMode = Skip))
      Names(
        all("""^export (?:interface|type) (\w+)""", text),
        all("""^  ([\w$]+)\??: """, text) ++ strings(text).slots,
        strings(text).values,
      )
    },
    "rust" -> Output(
      sv =>
        names(
          code(RustGenerator(using sv).generateFiles()),
          """^pub (?:struct|enum|type) (\w+)""",
          """^    pub (\w+): """,
          """^    (\w+),$""",
        ),
      hasEnum = RustGenerator.definesEnum,
      hasValues = RustGenerator.definesEnum,
      // Without attributes, it is any value
      hasAttributes = !_.isAny,
    ),
    "scala" -> Output(
      sv =>
        names(
          code(ScalaGenerator(using sv).generate(ScalaGeneratorOptions())),
          """(?:class|trait|type) (\w+)""",
          """^ +(?:def )?((?:`\w+`|\w+)): """,
          """case object (\w+)""",
        ),
      hasEnum = ScalaGenerator.definesEnum,
      hasValues = ScalaGenerator.definesEnum,
    ),
    "graphql" -> Output(
      sv =>
        names(
          GraphQlGenerator(using sv).serialize(GraphQlGeneratorOptions(pruningMode = Skip)),
          """^(?:type|interface|enum|scalar) (\w+)""",
          """^\s+(\w+): """,
          """^\s+(\w+)$""",
        ),
      hasValues = !_.hasExternalValues,
    ),
    "erdiagram" -> Output { sv =>
      val text = ErDiagramGenerator(using sv)
        .serialize(ErDiagramGeneratorOptions(pruningMode = Skip))
      // A diagram shows an enum as the type of an attribute, and doesn't have its values
      Names(
        all("""^\s+("[^"]+"|\w+)""", text),
        all("""^\s+\S+ (\w+)""", text) ++ all(""": "?([^"\n]+)"?$""", text),
        Set.empty,
      )
    }.copy(hasEnum = _ => false, hasValues = _ => false),
    "json" -> Output(
      sv => strings(JsonSchemaGenerator(using sv).serialize()),
      hasClass = c => fromTreeRoot(c.sv).reachable(c),
      hasEnum = e => fromTreeRoot(e.sv).reachable(e),
      hasValues = e => fromTreeRoot(e.sv).reachable(e),
    ),
    "frictionless" -> Output(
      sv =>
        strings(
          FrictionlessGenerator(using sv)
            .serialize(FrictionlessGeneratorOptions(pruningMode = Skip)),
        ),
      // Only a concrete class is a table. The values of an enum are on the fields that use it.
      hasClass = _.isConcrete,
      hasEnum = _ => false,
      hasValues = isUsed,
    ),
    "ossie" -> Output(
      sv => {
        val names = strings(
          OssieGenerator(using sv).serialize(
            OssieGeneratorOptions(pruningMode = Skip, format = JsonOutputFormat.Json),
          ),
        )
        // Values are in the `IN` expression of an enum
        names.copy(values = all("'((?:[^']|'')*)'", names.values.mkString("\n")))
      },
      // The class of a slot with a relationship of several roles only gives the roles
      hasClass = c => !OssieRelationships(using c.sv).held(c.name),
      // The slots of a relationship class can become roles
      hasAttributes = !_.representsRelationship,
    ),
    "neo4j" -> Output(
      sv =>
        strings(
          Neo4jOntologyGenerator(using sv)
            .serialize(Neo4jOntologyGeneratorOptions(format = JsonOutputFormat.Json)),
        ),
      // Relationships can also be named after the values of a predicate, or the slot that holds them
      hasClass = c =>
        !c.representsRelationship || c.relationshipShape.exists(_.predicate.isEmpty) &&
          !c.sv.slotsWithRange.contains(c.name),
      hasAttributes = c =>
        c.isConcrete && !c.representsRelationship && !c.attributeViews.values.exists {
          case a: ClassAttributeView =>
            a.classView.relationshipShape.exists(r => r.predicate.isDefined || r.isSymmetric)
          case _ => false
        },
      hasEnum = isUsed,
      hasValues = isUsed,
    ),
    "docs" -> Output { sv =>
      val pages = DocsGenerator(using sv)
        .generateFiles(DocsGeneratorOptions(pruningMode = Skip)).map(_.path).mkString("\n")
      Names(all("""^\w+/(.+)\.md$""", pages), Set.empty, Set.empty)
      // Attributes and permissible values have no page
    }.copy(hasAttributes = _ => false, hasValues = _ => false),
  )

  private val Skip = PruningMode.Skip

  /** What the JSON Schema has, which always starts from the tree root. */
  private def fromTreeRoot(sv: SchemaView): SchemaReachabilityQuery =
    sv.treeRoot.fold(IncludeAllReachabilityQuery(using sv))(root =>
      sv.withTypeDesignatorMembers(sv.derivedReachabilityQuery(Seq(root), true, false), true, false),
    )

  /** Whether a slot of a concrete class, other than a relationship, has the enum as its range. */
  private def isUsed(ev: EnumView): Boolean =
    ev.sv.classes.values.exists(c =>
      c.isConcrete && !c.representsRelationship && c.attributeViews.values.exists {
        case e: EnumAttributeView => e.enumView.name == ev.name && !e.slotView.slot.multivalued
        case _ => false
      },
    )

  /** Names that need care in some target: reserved words, names that aren't identifiers, aliases,
    * non-ASCII names, and names that are the same once they are cased.
    */
  private val careful: SchemaView = SchemaView.loadSchemaViewFromString(
    """id: https://example.org/careful
      |name: careful
      |imports: [linkml:types]
      |default_range: string
      |classes:
      |  Animal:
      |    attributes:
      |      full name:
      |      class:
      |      2nd:
      |      weight: {alias: massKg}
      |      status: {range: life status, required: true}
      |  guide dog:
      |    is_a: Animal
      |    attributes:
      |      Animal:
      |    slot_usage:
      |      weight: {alias: dogMass}
      |  Record: {attributes: {self: }}
      |  U91cdu91cf: {alias: 重量, attributes: {import: {alias: 進口}}}
      |enums:
      |  life status:
      |    permissible_values:
      |      in-active:
      |      in_transit: {alias: on its way}
      |      2nd:
      |      g:
      |      "[g]":
      |      true:
      |""".stripMargin,
  ).fold(e => throw IllegalStateException(e.toString), identity)

  private val models: Seq[(String, () => SchemaView)] =
    ModelCatalogue.all.map(e => e.name -> (() => e.model)) :+ ("careful" -> (() => careful))
}
