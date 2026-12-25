package eu.neverblink.linkml.generator

import eu.neverblink.linkml.generator.options.{
  ErDiagramGeneratorOptions,
  JsonLdContextGeneratorOptions,
  JsonOutputFormat,
  LinkMlGeneratorOptions,
  OssieGeneratorOptions,
  PruningMode,
  ScalaGeneratorOptions,
}
import com.networknt.schema.InputFormat
import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator
import eu.neverblink.linkml.generator.graphql.GraphQlGenerator
import eu.neverblink.linkml.generator.jsonldcontext.JsonLdContextGenerator
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.linkml.LinkMlGenerator
import eu.neverblink.linkml.generator.ossie.{OssieGenerator, OssieSchema}
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.csharp.{CSharpGenerator, CSharpRenamer}
import eu.neverblink.linkml.generator.kotlin.{KotlinGenerator, KotlinRenamer}
import eu.neverblink.linkml.generator.rust.{RustGenerator, RustRenamer}
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.shacl.ShaclGenerator
import eu.neverblink.linkml.generator.frictionless.FrictionlessGenerator
import eu.neverblink.linkml.schemaview.SchemaIssues
import eu.neverblink.linkml.schemaview.SchemaView
import io.circe.parser.parse as parseJson
import _root_.no.hasmac.jsonld.JsonLd
import _root_.no.hasmac.jsonld.document.JsonDocument
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.virtuslab.yaml.parseYaml
import sangria.parser.{ParserConfig, QueryParser}
import sangria.schema.Schema

import java.io.StringReader

/** End-to-end smoke test over the real-world schemas in the benchmark dataset:
  * https://github.com/NeverBlink-labs/linkml-benchmark-schemas
  *
  * For every dataset directory it loads `main.yaml` and runs the schema through every generator,
  * asserting that the output is well-formed in its target format.
  *
  * The dataset is not vendored into this repo. When run via mill, the `generator.jvm.test`
  * `benchmarkSchemas` task fetches it and points `LINKML_BENCHMARK_SCHEMAS` at it.
  */
class BenchmarkSchemaSpec extends AnyWordSpec, Matchers {
  import BenchmarkSchemaSpec.*

  private def assertParsesAsJson(name: String, s: String): Unit = {
    withClue("output is empty: ") { s.trim should not be empty }
    parseJson(s) match {
      case Right(_) => ()
      case Left(err) =>
        val path = os.Path(s"$name.json", os.pwd)
        os.write(path, s)
        fail(s"output did not parse as JSON: ${err.message}\noutput stored in $path")
    }
  }

  private def assertParsesAsRdf(rdf: String): Unit =
    withClue(s"output did not parse as Turtle:\n$rdf\n") {
      noException should be thrownBy Rio.parse(StringReader(rdf), RDFFormat.TURTLE)
    }

  private def assertParsesAsYaml(s: String): Unit = {
    withClue("output is empty: ") { s.trim should not be empty }
    parseYaml(s) match {
      case Right(_) => ()
      case Left(err) => fail(s"output did not parse as YAML: $err\n$s")
    }
  }

  private def assertIsGraphQlSchema(name: String, s: String): Unit = {
    withClue("output is empty: ") { s.trim should not be empty }
    val document = "type Query {\n  test: String\n}\n" + s
    try {
      Schema.buildFromAst(QueryParser.parse(document, ParserConfig()).get)
      ()
    } catch {
      case err: Throwable =>
        val path = os.Path(s"$name.graphql", os.pwd)
        os.write.over(path, document)
        fail(s"output is not a valid GraphQL schema: ${err.getMessage}\noutput stored in $path")
    }
  }

  /** Check the LinkML output of a schema with [[check]], or, for a schema in
    * [[undeclaredPrefixUris]], that writing it fails with an error that names the URI.
    */
  private def assertLinkMl(name: String, generate: => String)(check: String => Unit): Unit =
    undeclaredPrefixUris.get(name) match {
      case Some(uri) =>
        (the[IllegalArgumentException] thrownBy generate).getMessage should include(s"'$uri'")
      case _ => check(generate)
    }

  private def assertIsOssieOntology(s: String, format: InputFormat): Unit = {
    withClue("output is empty: ") { s.trim should not be empty }
    withClue("output is not a valid Ossie ontology:\n") {
      OssieSchema.validate(s, format) shouldBe empty
    }
  }

  if datasets.isEmpty then
    "The benchmark schema dataset" should {
      "be available for generation tests" in {
        cancel(
          s"linkml-benchmark-schemas checkout not found at '$modelsDir'. " +
            "Clone it next to this repo " +
            "(git clone https://github.com/NeverBlink-labs/linkml-benchmark-schemas.git) " +
            "or set the LINKML_BENCHMARK_SCHEMAS environment variable to its path.",
        )
      }
    }
  else
    "generators" should {
      for dataset <- datasets do {
        val name = dataset.last
        s"produce well-formed output for benchmark schema '$name'" when {
          lazy val sv: SchemaView =
            SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri((dataset / "main.yaml").toString))

          "JSON Schema output parses as JSON" in {
            skip.get((name, "json-schema")).foreach(cancel(_))
            assertParsesAsJson(name, JsonSchemaGenerator(using sv).serialize())
          }

          "SHACL output parses as RDF" in {
            skip.get((name, "shacl")).foreach(cancel(_))
            assertParsesAsRdf(ShaclGenerator(using sv).serialize())
          }

          "RDFS output parses as RDF" in {
            skip.get((name, "rdfs")).foreach(cancel(_))
            assertParsesAsRdf(RdfsGenerator(using sv).serialize())
          }

          "JSON-LD context loads in a JSON-LD processor" in {
            skip.get((name, "jsonld-context")).foreach(cancel(_))
            val context = JsonLdContextGenerator(using sv).serialize()
            val document = context.trim.stripSuffix("}") + ", \"@graph\": []}"
            try Rio.parse(StringReader(document), "https://example.org/", RDFFormat.JSONLD)
            catch {
              case e: Exception =>
                val reason = Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null)
                  .map(_.getMessage).mkString(": ")
                fail(s"the context did not load: $reason")
            }
          }

          "JSON-LD frame works in a JSON-LD processor" in {
            skip.get((name, "jsonld-context")).foreach(cancel(_))
            val frame = JsonLdContextGenerator(using sv).serialize(
              JsonLdContextGeneratorOptions(frame = true),
            )
            noException should be thrownBy
              JsonLd.frame(
                JsonDocument.of(StringReader("[]")),
                JsonDocument.of(StringReader(frame)),
              )
                .get()
          }

          "data package output parses as JSON" in {
            skip.get((name, "frictionless")).foreach(cancel(_))
            // Every class becomes a table, so unlike the other generators this one does not care
            // whether the schema declares a tree_root.
            assertParsesAsJson(name, FrictionlessGenerator(using sv).serialize())
          }

          "LinkML (YAML) output parses as YAML" in {
            skip.get((name, "linkml-yaml")).foreach(cancel(_))
            assertLinkMl(
              name,
              LinkMlGenerator(using sv).serialize(
                LinkMlGeneratorOptions(format = JsonOutputFormat.Yaml),
              ),
            )(assertParsesAsYaml)
          }

          "LinkML (JSON) output parses as JSON" in {
            skip.get((name, "linkml-json")).foreach(cancel(_))
            assertLinkMl(
              name,
              LinkMlGenerator(using sv).serialize(
                LinkMlGeneratorOptions(format = JsonOutputFormat.Json),
              ),
            )(assertParsesAsJson(name, _))
          }

          "GraphQL output is a well-formed GraphQL schema" in {
            skip.get((name, "graphql")).foreach(cancel(_))
            assertIsGraphQlSchema(name, GraphQlGenerator(using sv).serialize())
          }

          "Ossie ontology (YAML) output validates against the Ossie ontology schema" in {
            skip.get((name, "ossie-yaml")).foreach(cancel(_))
            assertIsOssieOntology(
              OssieGenerator(using sv).serialize(
                OssieGeneratorOptions(format = JsonOutputFormat.Yaml),
              ),
              InputFormat.YAML,
            )
          }

          "Ossie ontology (JSON) output validates against the Ossie ontology schema" in {
            skip.get((name, "ossie-json")).foreach(cancel(_))
            assertIsOssieOntology(
              OssieGenerator(using sv).serialize(
                OssieGeneratorOptions(format = JsonOutputFormat.Json),
              ),
              InputFormat.JSON,
            )
          }

          "ER diagram output is a well-formed Mermaid document" in {
            skip.get((name, "er-diagram")).foreach(cancel(_))
            val diagram =
              ErDiagramGenerator(using sv).serialize(
                ErDiagramGeneratorOptions(pruningMode = PruningMode.Skip),
              )
            diagram should include("erDiagram")
            withClue("output has no entities: ") {
              diagram.linesIterator.count(_.startsWith("  ")) should be > 0
            }
          }

          "Scala output is non-empty" in {
            skip.get((name, "scala")).foreach(cancel(_))
            val files = ScalaGenerator(using sv).generate(
              ScalaGeneratorOptions(`package` = "eu.neverblink.linkml.generated"),
            ).toSeq
            files should not be empty
            files.foreach { case (fileName, contents) =>
              withClue(s"generated Scala file '$fileName' is empty: ") {
                contents.trim should not be empty
              }
            }
          }

          "Rust output has the struct of each class" in {
            skip.get((name, "rust")).foreach(cancel(_))
            val lib = RustGenerator(using sv).generateFiles().toMap.apply("src/lib.rs")
            // One pass over the output: searching it once per class is slow for large schemas
            val structs = structPattern.findAllMatchIn(lib).map(_.group(1)).toSet
            val classes =
              sv.classes.values.filterNot(_.isAny).map(RustRenamer(using sv).className).toSet
            classes.toSet[String].diff(structs) shouldBe empty
          }

          "Kotlin output has a class or interface for each class" in {
            skip.get((name, "kotlin")).foreach(cancel(_))
            val code = KotlinGenerator(using sv).generate()
            val declared = kotlinClassPattern.findAllMatchIn(code).map(_.group(1)).toSet
            val classes =
              sv.classes.values.filterNot(_.isAny).map(KotlinRenamer(using sv).className).toSet
            classes.toSet[String].diff(declared) shouldBe empty
          }

          "C# output has a record or interface for each class" in {
            skip.get((name, "csharp")).foreach(cancel(_))
            val code = CSharpGenerator(using sv).generate()
            val declared = csharpTypePattern.findAllMatchIn(code).map(_.group(1)).toSet
            val classes =
              sv.classes.values.filterNot(_.isAny).map(CSharpRenamer(using sv).className).toSet
            classes.toSet[String].diff(declared) shouldBe empty
          }

          "validate" in {
            skip.get((name, "validation")).foreach(cancel(_))
            sv.validationProblems.map(_.infer().message) shouldBe empty
            // The URI that the LinkML output can't hold gets an `UnwritableUri` warning
            undeclaredPrefixUris.get(name).foreach { uri =>
              sv.lintProblems.flatMap(_.infer().message)
                .exists(m => m.contains(s"URI '$uri'") && m.contains("can't be written")) shouldBe
                true
            }
          }
        }
      }
    }
}

object BenchmarkSchemaSpec {

  private val structPattern = """pub struct (\w+) \{""".r

  private val csharpTypePattern = """public (?:sealed record|interface) (\w+)""".r

  private val kotlinClassPattern = """(?:class|interface) (\w+)""".r

  private val repoRoot: os.Path =
    Option(System.getenv("MILL_WORKSPACE_ROOT")).map(os.Path(_)).getOrElse(os.pwd)

  /** Location of the linkml-benchmark-schemas checkout. */
  private val modelsDir: os.Path =
    Option(System.getenv("LINKML_BENCHMARK_SCHEMAS"))
      .filter(_.nonEmpty)
      .map(os.Path(_, os.pwd))
      .getOrElse(repoRoot / os.up / "linkml-benchmark-schemas")

  val datasets: Seq[os.Path] =
    if os.exists(modelsDir) && os.isDir(modelsDir) then
      os.list(modelsDir)
        .filter(os.isDir)
        .filter(dir => os.exists(dir / "main.yaml"))
        .sortBy(_.last)
    else Seq.empty

  /** Map of dataset name -> a URI with an undeclared prefix that the LinkML output can't hold. An
    * imported schema uses a prefix that it doesn't declare, but the merged output declares a prefix
    * with that name, so the URI would be read back as a CURIE with another meaning.
    */
  private val undeclaredPrefixUris: Map[String, String] = Map(
    "cdm" -> "icma:ISO20022#Val",
    "chem-dcat-ap" -> "NCIT:C41185",
    "nmdc_microbiome" -> "ORCID:0009-0001-1555-1601",
  )

  /** Map of (dataset name, generator id) -> reason, for skipping known-failing combinations.
    */
  private val skip: Map[(String, String), String] = Map(
    "iso27001" -> "kotlin" ->
      ("The slots `review_date` and `ManagementReview_review_date` of ManagementReview have the " +
        "same JSON key"),
    "tc57cim" -> "kotlin" ->
      "The slots `DER Function` and `DERFunction` of EndDeviceGroup are both `derFunction`",
    "iso27001" -> "csharp" ->
      ("The slots `review_date` and `ManagementReview_review_date` of ManagementReview have the " +
        "same JSON key"),
    "tc57cim" -> "csharp" ->
      "The slots `DER Function` and `DERFunction` of EndDeviceGroup are both `DERFunction`",
    "d3fend" -> "validation" -> "LNK-209: Time -> time renaming clash",
    "iso27001" -> "validation" -> "LNK-209: Vendored linkml:types?",
    "nmdc_microbiome" -> "validation" -> "LNK-208, LNK-209: '%'-named PV",
    "tc57cim" -> "validation" -> "LNK-208, LNK-209: '%'-named PV",
    "cdm" -> "validation" ->
      "The permissible values `S300` and `_S300` of CollateralEquityIndexEnum have one base name",
    "crdch" -> "validation" ->
      ("Enum names that differ only in case and underscores have one base name, such as " +
        "`enum_CRDCH_Substance_role` and `enum_CRDCH_Substance__role`"),
    "ai-atlas-nexus" -> "graphql" ->
      ("Bug: emits `enum X {}` for an enum with no permissible values, " +
        "which is a syntax error in GraphQL"),
    "tc57cim" -> "graphql" ->
      ("Bug: emits `enum X {}` for an enum with no permissible values, " +
        "which is a syntax error in GraphQL"),
    "crdch" -> "graphql" ->
      ("Not valid, see the validation skip: two enum names that differ only in case and " +
        "underscores become one GraphQL type - " +
        "`enum_CRDCH_TimePoint_event_type` and `enum_CRDCH_TimePoint_eventType` both render as " +
        "`EnumCrdchTimePointEventType`"),
    "iso27001" -> "graphql" ->
      ("Bug: two slots whose aliases collide become one duplicated field - " +
        "ManagementReview gets `review_date` twice, from the slots `review_date` and " +
        "`ManagementReview_review_date`"),
    "nmdc_microbiome" -> "graphql" ->
      ("Bug: a subclass narrowing a slot's range to an enum breaks GraphQL " +
        "field covariance - NucleotideSequencing.analyte_category is an enum where the " +
        "DataGeneration interface declares String"),
    "crdch" -> "rust" ->
      ("Not valid, see the validation skip: `enum_CRDCH_Substance_role` and " +
        "`enum_CRDCH_Substance__role` have one Rust name"),
    "sssom" -> "graphql" ->
      ("A permissible value of \"1.0\" becomes the enum " +
        "value `1_0`, and a GraphQL name may not start with a digit."),
  )
}
