package eu.neverblink.linkml.generator.jsonldcontext

import eu.neverblink.linkml.generator.WarningGenerator
import eu.neverblink.linkml.generator.options.JsonLdContextGeneratorOptions
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import io.circe.Json
import io.circe.parser.parse
import no.hasmac.jsonld.JsonLd
import no.hasmac.jsonld.document.{JsonDocument, RdfDocument}
import org.eclipse.rdf4j.model.Model
import org.eclipse.rdf4j.model.util.Models
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.{ByteArrayInputStream, StringReader, StringWriter}
import java.nio.charset.StandardCharsets

/** Frames the Turtle of each valid catalogue instance, then checks that the result gives the same
  * RDF, and that without `@type` it is the instance's JSON.
  */
class JsonLdFrameIntegrationSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import JsonLdContextIntegrationSpec.Base
  import JsonLdFrameIntegrationSpec.*

  "JsonLdContextGenerator" should {
    for entry <- ModelCatalogue.all do
      s"generate a frame for model '${entry.name}'" when {
        lazy val generator = JsonLdContextGenerator(using entry.model)
        lazy val options = JsonLdContextGeneratorOptions(frame = true)
        lazy val document = generator.generate(options)
        lazy val frame = generator.serialize(options)

        for
          instance <- entry.validInstances.distinct
          json <- instance.json
          turtle <- instance.turtle
        do
          s"valid instance '${instance.name}'" in {
            processSkip(entry, instance)
            val rdf = Rio.parse(StringReader(turtle), Base, RDFFormat.TURTLE)
            val framed = frameRdf(rdf, frame)
            val back = Rio.parse(StringReader(framed.noSpaces), Base, RDFFormat.JSONLD)
            val expected = parse(json).fold(throw _, identity)
            val actual = withoutTypes(framedObjects(framed))
            val problems =
              Option.unless(Models.isomorphic(rdf, back))("Its RDF differs").toSeq ++
                Option.unless(sameJson(documentObjects(expected), actual))("Its JSON differs")
            expectedDifferences.get((entry.name, instance.name)) match {
              case Some(reason) =>
                withClue("It was expected to differ: ") { problems should not be empty }
                WarningGenerator.lines(document.warnings).exists(_.contains(reason)) shouldBe true
              case None =>
                if problems.nonEmpty then
                  fail(
                    problems.mkString(", ") + "\nExpected:\n" + expected.spaces2 +
                      "\nFramed:\n" + framed.mapObject(_.remove("@context")).spaces2,
                  )
            }
          }
      }
  }
}

object JsonLdFrameIntegrationSpec {

  /** Instances that don't frame back to their JSON, with the warning that explains it. */
  val expectedDifferences: Map[(String, String), String] = {
    val fullIri = "framed as a full IRI"
    val curie = "URI, framed as a CURIE"
    val number = "Float, double or decimal"
    val noLanguage = "Text without a language"
    val documentDict = "Tree root that is a dict"
    Map(
      ("anything", "complex") -> "Value of range Any",
      ("anyOfEnums", "integer") -> "Number or boolean in a slot with coerced strings",
      ("constraints", "example1") -> number,
      ("constraints", "example2") -> number,
      ("constraints", "example3") -> number,
      ("typed", "001") -> number,
      ("typed", "002") -> number,
      ("identifiedInteger", "full") -> "Number or boolean identifier",
      ("identifiedInteger", "minimal") -> "Number or boolean identifier",
      ("referenceInteger", "instance") -> "Number or boolean reference",
      ("identifiedLangString", "plain") -> noLanguage,
      ("langString", "plain") -> noLanguage,
      ("langString", "mixedList") -> "List of language maps",
      ("identifiedString", "minimal") -> fullIri,
      ("identifiedString", "slash") -> fullIri,
      ("explicitInlineImplicitlyAsCompactDict", "multiple") -> fullIri,
      ("explicitInlineImplicitlyAsCompactDict", "provided") -> fullIri,
      ("identifierAlias", "compact") -> fullIri,
      ("recursiveTree", "leaf") -> fullIri,
      ("recursiveTree", "nested") -> fullIri,
      ("multivaluedReference", "multiple") -> fullIri,
      ("multivaluedReference", "single") -> fullIri,
      ("reference", "present") -> fullIri,
      ("inheritance", "subclassReference") -> fullIri,
      ("explicitInlineImplicitlyAsSimpleDict", "multiple") -> "SimpleDict",
      ("explicitInlineImplicitlyAsSimpleDict", "provided") -> "SimpleDict",
      ("mutualRecursion", "nested") -> "Tree root class inside other objects",
      ("treeRootAsCompactDict", "empty") -> documentDict,
      ("treeRootAsCompactDict", "provided") -> documentDict,
      ("treeRootAsSimpleDict", "empty") -> documentDict,
      ("treeRootAsSimpleDict", "provided") -> documentDict,
      ("uri", "example") -> curie,
      ("uri", "reference") -> curie,
      ("uriOrCurie", "full") -> curie,
      ("uriOrCurie", "fullReference") -> curie,
    )
  }

  def frameRdf(rdf: Model, frame: String): Json = {
    val nQuads = StringWriter()
    Rio.write(rdf, nQuads, RDFFormat.NQUADS)
    val bytes = ByteArrayInputStream(nQuads.toString.getBytes(StandardCharsets.UTF_8))
    val expanded = JsonLd.fromRdf(RdfDocument.of(bytes)).nativeTypes().get()
    val framed = JsonLd.frame(JsonDocument.of(expanded), JsonDocument.of(StringReader(frame))).get()
    parse(framed.toString).fold(throw _, identity)
  }

  /** The objects of an instance: none for null, one object, or a list. */
  def documentObjects(json: Json): Seq[Json] =
    if json.isNull then Nil else json.asArray.map(_.toSeq).getOrElse(Seq(json))

  /** The objects of a frame's output: its `@graph`, none, or the output itself. */
  def framedObjects(json: Json): Seq[Json] = {
    val obj = json.asObject.get.remove("@context")
    obj("@graph").flatMap(_.asArray).map(_.toSeq)
      .getOrElse(if obj.isEmpty then Nil else Seq(Json.fromJsonObject(obj)))
  }

  def withoutTypes(objects: Seq[Json]): Seq[Json] = {
    def strip(json: Json): Json = json.fold(
      json,
      _ => json,
      _ => json,
      _ => json,
      array => Json.fromValues(array.map(strip)),
      obj => Json.fromJsonObject(obj.remove("@type").mapValues(strip)),
    )
    objects.map(strip)
  }

  /** Equal JSON, with object keys and array elements in any order. */
  def sameJson(a: Seq[Json], b: Seq[Json]): Boolean = {
    def canonical(json: Json): String = json.fold(
      "null",
      _.toString,
      n => n.toBigDecimal.map(_.bigDecimal.stripTrailingZeros.toPlainString).getOrElse(n.toString),
      s => Json.fromString(s).noSpaces,
      array => array.map(canonical).sorted.mkString("[", ",", "]"),
      obj =>
        obj.toList.sortBy(_._1).map((k, v) => Json.fromString(k).noSpaces + ":" + canonical(v))
          .mkString("{", ",", "}"),
    )
    a.map(canonical).sorted == b.map(canonical).sorted
  }
}
