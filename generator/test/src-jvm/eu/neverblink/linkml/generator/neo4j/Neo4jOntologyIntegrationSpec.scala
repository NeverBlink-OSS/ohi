package eu.neverblink.linkml.generator.neo4j

import com.networknt.schema.dialect.Dialects
import com.networknt.schema.{InputFormat, Schema, SchemaRegistry}
import eu.neverblink.linkml.generator.options.{
  JsonOutputFormat,
  Neo4jOntologyGeneratorOptions,
  Neo4jSpecVersion,
}
import eu.neverblink.linkml.generator.owl.OwlCorpusSpec
import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.runtime.SchemaConversionException
import eu.neverblink.linkml.schemaview.*
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec, TestEnvironment}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

import scala.jdk.CollectionConverters.*

/** Checks against the specification's JSON Schemas, upstream library and conformance cases. The OGS
  * 1.1.0 schema is vendored under `generator/test/resources/neo4j`.
  */
class Neo4jOntologyIntegrationSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import Neo4jOntologyIntegrationSpec.*

  override def skipModels: Map[String, String] = Map(
    "langString" -> "Defines a type with the name of a built-in one, `langstring`",
  )

  "Neo4jOntologyGenerator" should {
    for entry <- ModelCatalogue.all :+ ModelCatalogue.kitchenSink do
      s"generate a model for '${entry.name}'" when {
        lazy val generator = Neo4jOntologyGenerator(using entry.model)

        for version <- versions do {
          val ogs = ogsName(version)
          val options = Neo4jOntologyGeneratorOptions(specVersion = version)
          lazy val yaml = generator.serialize(options)
          lazy val json = generator.serialize(options.copy(format = JsonOutputFormat.Json))
          lazy val reimported = SchemaIssues.orThrow(
            SchemaView.loadSchemaViewFromString(Neo4jOntologyImporter().serializeFromString(yaml)),
          )

          s"the YAML output validates against the JSON Schema of $ogs" in {
            validate(yaml, InputFormat.YAML, version) shouldBe empty
          }

          s"the JSON output validates against the JSON Schema of $ogs" in {
            validate(json, InputFormat.JSON, version) shouldBe empty
          }

          s"the upstream library finds no problem with the $ogs output" in {
            Neo4jModels.coreIssues(yaml) shouldBe empty
          }

          s"the $ogs output comes back as a schema without new problems" in {
            processSkip(entry.name, "reimport")
            val before = entry.model.validationProblems.map(_.getClass).toSet
            reimported.validationProblems.filterNot(p => before(p.getClass)) shouldBe empty
          }

          s"a second trip through LinkML changes nothing in the $ogs output" in {
            processSkip(entry.name, "second-trip")
            val twice = Neo4jOntologyGenerator(using reimported).serialize(options)
            Neo4jModels.longhand(twice) shouldBe Neo4jModels.longhand(yaml)
          }

          s"the $ogs output comes back as the classes and slots it was written from" in {
            processSkip(entry.name, "schema")
            val warned = generator.generate(version).warnings.flatMap(_.places).toSet
            val problems = OwlCorpusSpec.differences(
              "schema",
              schemaShape(entry.model, warned),
              schemaShape(reimported, warned),
            )
            if problems.nonEmpty then fail(problems.take(10).mkString("\n"))
          }
        }

        "the OGS 1.1.0 and 3.0.0 outputs come back as the same schema" in {
          def imported(version: Neo4jSpecVersion) = Neo4jOntologyImporter().serializeFromString(
            generator.serialize(Neo4jOntologyGeneratorOptions(specVersion = version)),
          )
          imported(Neo4jSpecVersion.V3_0_0) shouldBe imported(Neo4jSpecVersion.V1_1_0)
        }
      }
  }

  "The specification's conformance cases" when {
    for c <- documentCases do
      s"the case ${c.last}" should {
        "import to the same schema in each of its forms" in {
          val expected = Neo4jOntologyImporter().serializeFromString(os.read(c / "model.yaml"))
          for form <- os.list(c).filter(f => f.ext == "yaml" || f.ext == "json") do
            withClue(form.last) {
              Neo4jOntologyImporter().serializeFromString(os.read(form)) shouldBe expected
            }
        }

        "come back as the same model, in either version" in {
          val original = os.read(c / "model.yaml")
          val schema = SchemaIssues.orThrow(
            SchemaView.loadSchemaViewFromString(
              Neo4jOntologyImporter().serializeFromString(original),
            ),
          )
          val warnings = Neo4jOntologyImporter()
            .importWithWarnings(ByteArrayInputStream(original.getBytes(UTF_8))).report.warnings
          for version <- versions do
            val back = Neo4jOntologyGenerator(using schema)
              .serialize(Neo4jOntologyGeneratorOptions(specVersion = version))
            val (before, after) = Neo4jModels.compared(original, back, warnings)
            val problems = OwlCorpusSpec.differences(s"model in ${ogsName(version)}", before, after)
            if problems.nonEmpty then fail(problems.take(10).mkString("\n"))
        }
      }

    for c <- invalidCases do
      s"the invalid input ${c.relativeTo(c / os.up / os.up)}" should {
        "be imported, or refused as not readable" in {
          for input <- os.list(c).filter(_.last.startsWith("input.")) do
            try Neo4jOntologyImporter().importSchemaFromString(os.read(input))
            catch { case _: SchemaConversionException => }
        }
      }
  }
}

object Neo4jOntologyIntegrationSpec {

  /** The neo4j/ontology-graph-spec checkout at OGS 3.0.0, set by Mill to
    * `generator.jvm.test.neo4jSpecRepo`.
    */
  private lazy val specRepo: os.Path =
    Option(System.getenv("LINKML_NEO4J_SPEC_REPO")).filter(_.nonEmpty).map(os.Path(_, os.pwd))
      .filter(os.exists).getOrElse(
        TestEnvironment.missing(
          "No neo4j/ontology-graph-spec checkout. Run the tests with Mill, which sets " +
            "LINKML_NEO4J_SPEC_REPO to one.",
        ),
      )

  private lazy val schema1: Schema = {
    val url = Option(getClass.getResource("/neo4j/ontology-graph-spec-1.1.0.schema.json"))
      .getOrElse(sys.error("The vendored OGS 1.1.0 schema is not on the test classpath"))
    SchemaRegistry.withDialect(Dialects.getDraft202012)
      .getSchema(os.read(os.Path(java.nio.file.Paths.get(url.toURI))))
  }

  private lazy val schema3: Schema =
    SchemaRegistry.withDialect(Dialects.getDraft202012)
      .getSchema(os.read(specRepo / "ontology-graph-spec.schema.json"))

  val versions: Seq[Neo4jSpecVersion] = Seq(Neo4jSpecVersion.V1_1_0, Neo4jSpecVersion.V3_0_0)

  def ogsName(version: Neo4jSpecVersion): String = version match {
    case Neo4jSpecVersion.V1_1_0 => "OGS 1.1.0"
    case Neo4jSpecVersion.V3_0_0 => "OGS 3.0.0"
  }

  def validate(
      document: String,
      format: InputFormat,
      version: Neo4jSpecVersion,
  ): Set[String] = {
    val schema = version match {
      case Neo4jSpecVersion.V1_1_0 => schema1
      case Neo4jSpecVersion.V3_0_0 => schema3
    }
    schema.validate(document, format).asScala.map(_.toString).toSet
  }

  /** Conformance case folders. Listed at class init, so empty without a checkout. */
  private def casesIn(dir: os.SubPath): Seq[os.Path] =
    Option(System.getenv("LINKML_NEO4J_SPEC_REPO")).filter(_.nonEmpty)
      .map(r => os.Path(r, os.pwd) / "spec-tests" / "cases" / dir)
      .filter(os.exists).toSeq.flatMap(os.list(_)).filter(os.isDir)

  /** Cases with `model.yaml`, and the other forms that read as the same model. */
  private val documentCases: Seq[os.Path] =
    casesIn(os.sub / "documents").filter(c => os.exists(c / "model.yaml"))

  private val invalidCases: Seq[os.Path] =
    casesIn(os.sub / "validate").flatMap(set => os.list(set).filter(os.isDir))

  /** Ancestors and slots by class, except the slots in `warned`. */
  def schemaShape(sv: SchemaView, warned: Set[String]): Map[String, Any] =
    sv.classes.values.filterNot(_.isAny).filter(_.isConcrete).map { cv =>
      def ranges(av: AttributeView) =
        (if av.rangeAlternatives.isEmpty then Seq(av) else av.rangeAlternatives).map {
          case c: ClassInlineAttributeView => c.classView.name
          case c: ClassReferenceAttributeView => c.classView.name
          case t: TypeAttributeView => t.typeView.name
          case e: EnumAttributeView => e.enumView.name
          case _: AnyView => "Any"
        }
      cv.name -> Map(
        "ancestors" -> cv.ancestorsWithSelf.map(_.name).toSet,
        "represents_relationship" -> cv.representsRelationship,
        "slots" -> cv.attributeViews.filterNot((n, _) => warned(s"${cv.name}.$n")).map { (n, av) =>
          val slot = av.slotView.slot
          n -> Map(
            "ranges" -> ranges(av).toSet,
            "required" -> (slot.required || slot.identifier),
            "multivalued" -> slot.multivalued,
            "identifies" -> (slot.identifier || slot.key),
            "pattern" -> slot.pattern,
            "minimum_value" -> slot.minimumValue.map(_.value.strip),
            "maximum_value" -> slot.maximumValue.map(_.value.strip),
            "values" -> (av match {
              // An imported value that had to be renamed has its original text in the alias
              case e: EnumAttributeView =>
                e.enumView.derivedValues.map(v =>
                  SourceName.original(v.pv.alias).fold(v.pv.text)(_.verbatim),
                ).toSet
              case _ => Set.empty
            }),
            "relational_role" -> slot.relationalRole,
          )
        },
      )
    }.toMap
}
