package eu.neverblink.linkml.generator.jsonldcontext

import eu.neverblink.linkml.generator.WarningGenerator
import eu.neverblink.linkml.schemaview.SchemaView
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import io.circe.Json
import io.circe.parser.parse
import org.eclipse.rdf4j.model.{Literal, Model, Statement}
import org.eclipse.rdf4j.model.impl.{LinkedHashModel, SimpleValueFactory}
import org.eclipse.rdf4j.model.util.Models
import org.eclipse.rdf4j.model.vocabulary.{RDF, XSD}
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.StringReader
import scala.jdk.CollectionConverters.*

/** Compares the RDF of each valid catalogue instance, read as JSON-LD, with its Turtle. Ignores
  * missing `rdf:type` triples and the lexical form of floats and doubles.
  */
class JsonLdContextIntegrationSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import JsonLdContextIntegrationSpec.*

  "JsonLdContextGenerator" should {
    for entry <- ModelCatalogue.all do
      s"generate a context for model '${entry.name}'" when {
        lazy val document = JsonLdContextGenerator(using entry.model).generate()
        lazy val context = contextOf(entry.model)

        "it is a valid JSON-LD context" in {
          noException should be thrownBy readJsonLd(context, Json.arr())
        }

        for
          instance <- entry.validInstances.distinct
          json <- instance.json
          turtle <- instance.turtle
        do
          s"valid instance '${instance.name}'" in {
            processSkip(entry, instance)
            val data = parse(json).fold(throw _, identity)
            val actual = readJsonLd(context, data)
            val expected = Rio.parse(StringReader(turtle), Base, RDFFormat.TURTLE)
            val problems = differences(expected, actual)
            expectedDifferences.get((entry.name, instance.name)) match {
              case Some(reason) =>
                withClue("The RDF was expected to differ: ") { problems should not be empty }
                WarningGenerator.lines(document.warnings).exists(_.contains(reason)) shouldBe true
              case None =>
                if problems.nonEmpty then
                  fail(problems.mkString("\n") + "\nThe context:\n" + context.spaces2)
            }
          }
      }
  }
}

object JsonLdContextIntegrationSpec {

  /** Instances whose RDF differs, with the warning that explains it. */
  val expectedDifferences: Map[(String, String), String] = {
    val idLiteral = "String identifier without its literal value"
    val numberId = "Number or boolean identifier"
    val documentDict = "Tree root that is a dict"
    Map(
      ("anything", "complex") -> "Value of range Any",
      ("identifiedInteger", "full") -> numberId,
      ("identifiedInteger", "minimal") -> numberId,
      ("identifiedString", "minimal") -> idLiteral,
      ("identifiedString", "slash") -> idLiteral,
      ("explicitInlineImplicitlyAsCompactDict", "multiple") -> idLiteral,
      ("explicitInlineImplicitlyAsCompactDict", "provided") -> idLiteral,
      ("explicitInlineImplicitlyAsSimpleDict", "multiple") -> "SimpleDict",
      ("explicitInlineImplicitlyAsSimpleDict", "provided") -> "SimpleDict",
      ("identifierAlias", "compact") -> idLiteral,
      ("recursiveTree", "leaf") -> idLiteral,
      ("recursiveTree", "nested") -> idLiteral,
      ("langString", "mixedList") -> "List of language maps",
      ("referenceInteger", "instance") -> "Number or boolean reference",
      ("treeRootAsCompactDict", "provided") -> documentDict,
      ("treeRootAsSimpleDict", "provided") -> documentDict,
      ("typed", "001") -> "Decimal",
      ("typed", "002") -> "Decimal",
    )
  }

  /** The base IRI of the instance files that have relative IRIs. */
  val Base = "https://neverblink.eu/linkml/tests/instances/"

  private val vf = SimpleValueFactory.getInstance()

  def contextOf(sv: SchemaView): Json =
    parse(JsonLdContextGenerator(using sv).serialize()).fold(throw _, identity)
      .hcursor.downField("@context").focus.get

  // The processor fails on an empty object or null in @graph
  def readJsonLd(context: Json, data: Json): Model = {
    val withContext = Json.obj("@context" -> context)
    val document =
      if data.isObject then withContext.deepMerge(data)
      else if data.isNull then withContext.deepMerge(Json.obj("@graph" -> Json.arr()))
      else withContext.deepMerge(Json.obj("@graph" -> data))
    Rio.parse(StringReader(document.noSpaces), Base, RDFFormat.JSONLD)
  }

  def differences(expected: Model, actual: Model): Seq[String] = {
    def split(model: Model): (Model, Seq[String]) = {
      val (types, rest) = model.asScala.partition(_.getPredicate == RDF.TYPE)
      (LinkedHashModel(rest.map(normalized).asJava), types.toSeq.map(_.getObject.stringValue))
    }
    val (expectedRest, expectedTypes) = split(expected)
    val (actualRest, actualTypes) = split(actual)
    val wrongTypes = actualTypes.diff(expectedTypes)
    val rest =
      if Models.isomorphic(expectedRest, actualRest) then Nil
      else
        Seq(
          "Expected, without rdf:type:\n" + turtle(expectedRest),
          "Read from JSON:\n" + turtle(actualRest),
        )
    rest ++ wrongTypes.map(t => s"Type $t is not in the expected RDF")
  }

  private def normalized(st: Statement): Statement = st.getObject match {
    case l: Literal if l.getDatatype == XSD.FLOAT || l.getDatatype == XSD.DOUBLE =>
      val value = vf.createLiteral(java.lang.Double.toString(l.doubleValue()), l.getDatatype)
      vf.createStatement(st.getSubject, st.getPredicate, value)
    case _ => st
  }

  private def turtle(model: Model): String = {
    val out = java.io.StringWriter()
    Rio.write(model, out, RDFFormat.TURTLE)
    out.toString
  }
}
