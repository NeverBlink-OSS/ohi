package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.options.Neo4jOntologyGeneratorOptions
import eu.neverblink.linkml.generator.owl.OwlCorpusSpec
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.TestEnvironment
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

/** Round trips of the `neo4j` models in linkml-benchmark-schemas. */
class Neo4jOntologyCorpusSpec extends AnyWordSpec, Matchers {
  import Neo4jOntologyCorpusSpec.*

  for name <- models do
    s"The Neo4j model $name" when {
      lazy val original = text(name)
      lazy val imported = Neo4jOntologyImporter()
        .importWithWarnings(ByteArrayInputStream(original.getBytes(UTF_8)))
      lazy val schema = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromString(Neo4jOntologyImporter().serializeFromString(original)),
      )
      lazy val back =
        Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions())
      lazy val warnings = imported.report.warnings
      lazy val (before, after) = Neo4jModels.compared(original, back, warnings)

      "be imported as a schema without problems" in {
        schema.validationProblems shouldBe empty
      }

      "converted to LinkML and back" should {
        def keep(part: Neo4jModels.Model => Any): Unit = {
          val problems = OwlCorpusSpec.differences("model", part(before), part(after))
          if problems.nonEmpty then fail(problems.take(10).mkString("\n"))
        }

        "keep the nodes and their labels" in
          keep(_.nodes.view.mapValues(n => (n.implied, n.optional)).toMap)
        "keep the properties of the nodes" in keep(_.nodes.view.mapValues(_.properties).toMap)
        "keep the constraints of the nodes" in keep(_.nodes.view.mapValues(_.constraints).toMap)
        "keep the descriptions of the nodes" in keep(_.nodes.view.mapValues(_.about).toMap)
        "keep the relationships and their ends" in keep(_.relationships.keySet)
        "keep the counts at the ends" in
          keep(_.relationships.view.mapValues(r => (r.fromCounts, r.toCounts)).toMap)
        "keep the properties of the relationships" in
          keep(_.relationships.view.mapValues(r => (r.properties, r.constraints)).toMap)
        "keep the descriptions of the relationships" in
          keep(_.relationships.view.mapValues(_.about).toMap)
        "keep the name and description of the model" in keep(_.about)
        "give a valid model" in { Neo4jModels.coreIssues(back) shouldBe empty }
      }
    }
}

object Neo4jOntologyCorpusSpec {
  val models: Seq[String] = Seq(
    "movies",
    "attack-path-analysis",
    "configurable-bom",
    "ev-route-planning",
    "identity-validation",
    "insurance-claims-fraud",
    "patient-journey",
    "regulatory-dependency-mapping",
    "retail-banking",
    "ldbc",
    "dvd-rental",
    "northwind",
  )

  /** The `neo4j` folder of linkml-benchmark-schemas. */
  private val corpus: Option[os.Path] =
    Option(System.getenv("LINKML_NEO4J_CORPUS")).filter(_.nonEmpty).map(os.Path(_, os.pwd))

  /** The YAML of a model. Cancels the test if the corpus is missing, and fails it in CI. */
  def text(name: String): String =
    corpus.map(_ / name / "model.yaml").filter(os.exists).map(os.read(_)).getOrElse {
      val hint = "Set LINKML_NEO4J_CORPUS to the `neo4j` folder of linkml-benchmark-schemas"
      TestEnvironment.missing(s"$name is missing. $hint")
    }
}
