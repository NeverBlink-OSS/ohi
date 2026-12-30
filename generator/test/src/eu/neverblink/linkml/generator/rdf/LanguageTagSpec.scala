package eu.neverblink.linkml.generator.rdf

import eu.neverblink.linkml.generator.options.*
import eu.neverblink.linkml.generator.owl.{OwlGenerator, OwlImporter}
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.shacl.ShaclGenerator
import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.SchemaConversionException
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.{Failure, Success, Try}

/** Language tags from the schema in the RDF that the generators write. Turtle and N-Triples write a
  * tag after `@` as it is, so a tag such as `en . <s> <p> <o>` would add statements.
  *
  * For each place in a schema that has a language tag, and each RDF generator and format, a valid
  * tag shows whether the generator writes the tag. If it does, a bad tag must be an error. If it
  * doesn't, the output read back must have no statement that the bad tag added.
  */
class LanguageTagSpec extends AnyWordSpec, Matchers {
  import LanguageTagSpec.*

  "The RDF generators" should {
    for (generator, generate) <- generators; format <- Seq(RdfFormat.Ttl, RdfFormat.Nt) do
      s"refuse a language tag that RDF can't have ($generator, $format)" when {
        for (source, body) <- sources do
          s"it is the $source" in {
            val written = languages(generate(schema(body, "en-GB"), format), format)
            Try(generate(schema(body, badTag), format)) match {
              case Failure(e: SchemaConversionException) =>
                withClue(s"$generator doesn't write this tag, but failed: ")(
                  written should contain("en-GB"),
                )
                e.getMessage should include(s"Invalid language tag '$badTag'")
              case Failure(e) => throw e
              case Success(output) =>
                written should not contain "en-GB"
                read(output, format).map(_.subj) should not contain injected
            }
          }
      }

    "write the tags of every place in this spec, in at least one generator" in {
      for (source, body) <- sources do
        withClue(s"$source: ") {
          generators.map((_, generate) =>
            languages(generate(schema(body, "en-GB"), RdfFormat.Ttl), RdfFormat.Ttl),
          ).exists(_.contains("en-GB")) shouldBe true
        }
    }

    "refuse a bad in_language that the OWL importer read from schema:inLanguage" in {
      val ontology =
        s"""@prefix owl: <http://www.w3.org/2002/07/owl#> .
           |@prefix schema: <http://schema.org/> .
           |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
           |<https://example.org/o> a owl:Ontology ; schema:inLanguage "${badTag.replace(
            "\"",
            "\\\"",
          )}" .
           |<https://example.org/o/Thing> a owl:Class ; rdfs:label "Thing" .
           |""".stripMargin
      val imported = OwlImporter().importSchema(ByteArrayInputStream(ontology.getBytes(UTF_8)))
      imported.inLanguage shouldBe Some(badTag)
      val sv = SchemaIssues.orThrow(SchemaView.loadSchemaView(imported))
      val e = the[SchemaConversionException] thrownBy OwlGenerator(using sv).serialize()
      e.getMessage should include(s"Invalid language tag '$badTag'")
    }
  }
}

object LanguageTagSpec {

  /** The subject of the statement that [[badTag]] adds. */
  private val injected = Iri("urn:x:s")

  private val badTag = """en . <urn:x:s> <urn:x:p> "x"@en"""

  /** The places in a schema that have a language tag, with `TAG` for the tag. */
  private val sources: Seq[(String, String)] = Seq(
    "in_language of the schema" ->
      """in_language: 'TAG'
        |description: A schema
        |annotations:
        |  note: A note
        |classes:
        |  Thing:
        |    title: Thing
        |    description: A thing
        |""",
    "in_language of a class" ->
      """classes:
        |  Thing:
        |    in_language: 'TAG'
        |    title: Thing
        |    description: A thing
        |""",
    "title of the schema" -> "title:\n  'TAG': A schema\n",
    "description of the schema" -> "description:\n  'TAG': A schema\n",
    "title of a class" ->
      """classes:
        |  Thing:
        |    title:
        |      'TAG': Thing
        |""",
    "description of a class" ->
      """classes:
        |  Thing:
        |    description:
        |      'TAG': A thing
        |""",
    "comments of a class" ->
      """classes:
        |  Thing:
        |    comments:
        |      - 'TAG': A comment
        |""",
    "description of an attribute" ->
      """classes:
        |  Thing:
        |    attributes:
        |      name:
        |        description:
        |          'TAG': A name
        |""",
    "description of a slot" ->
      """classes:
        |  Thing:
        |    slots:
        |      - name
        |slots:
        |  name:
        |    description:
        |      'TAG': A name
        |""",
    "description of an enum" ->
      """enums:
        |  Kind:
        |    description:
        |      'TAG': A kind
        |    permissible_values:
        |      a:
        |""",
    "description of a permissible value" ->
      """enums:
        |  Kind:
        |    permissible_values:
        |      a:
        |        description:
        |          'TAG': A kind
        |""",
    "description of a type" ->
      """types:
        |  Code:
        |    typeof: string
        |    description:
        |      'TAG': A code
        |""",
  )

  private val generators: Seq[(String, (SchemaView, RdfFormat) => String)] = Seq(
    "shacl" -> ((sv, f) => ShaclGenerator(using sv).serialize(ShaclGeneratorOptions(format = f))),
    "owl" -> ((sv, f) => OwlGenerator(using sv).serialize(OwlGeneratorOptions(format = f))),
    "rdfs" -> ((sv, f) => RdfsGenerator(using sv).serialize(RdfsGeneratorOptions(format = f))),
  )

  private def schema(body: String, tag: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/s
           |name: s
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |default_prefix: https://example.org/s/
           |default_range: string
           |imports:
           |  - linkml:types
           |${body.stripMargin.replace("TAG", tag.replace("'", "''"))}""".stripMargin,
      ),
    )

  private def read(output: String, format: RdfFormat): Seq[Triple] =
    if format == RdfFormat.Nt then RdfUtils.parseNTriples(output) else RdfUtils.parseTurtle(output)

  /** The language tags of the literals in `output`. */
  private def languages(output: String, format: RdfFormat): Set[String] =
    read(output, format).collect { case Triple(_, _, l: LanguageLiteral) => l.language }.toSet
}
