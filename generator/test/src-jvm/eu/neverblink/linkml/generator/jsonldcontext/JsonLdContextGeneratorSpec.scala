package eu.neverblink.linkml.generator.jsonldcontext

import eu.neverblink.linkml.generator.WarningGenerator
import eu.neverblink.linkml.generator.owl.OwlImporter
import eu.neverblink.linkml.generator.options.{GeneratorWarning, JsonLdContextGeneratorOptions}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import io.circe.Json
import io.circe.parser.parse
import org.eclipse.rdf4j.model.Model
import org.eclipse.rdf4j.model.util.Models
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.{ByteArrayInputStream, StringReader}
import java.nio.charset.StandardCharsets.UTF_8

/** Cases the model catalogue doesn't cover. */
class JsonLdContextGeneratorSpec extends AnyWordSpec, Matchers {
  import JsonLdContextIntegrationSpec.{contextOf, readJsonLd}

  private def schemaOf(classes: String, prefixes: String = "", extra: String = ""): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/s/
           |name: s
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |  ex: https://example.org/s/
           |$prefixes
           |$extra
           |default_prefix: ex
           |default_range: string
           |imports:
           |  - linkml:types
           |classes:
           |$classes
           |""".stripMargin,
      ),
    )

  private def rdfOf(json: String)(using sv: SchemaView): Model =
    readJsonLd(contextOf(sv), parse(json).fold(throw _, identity))

  private def turtle(document: String): Model =
    Rio.parse(
      StringReader(
        "@prefix ex: <https://example.org/s/> .\n" +
          "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n" + document,
      ),
      "",
      RDFFormat.TURTLE,
    )

  private def warnings(using SchemaView): Seq[String] =
    WarningGenerator.lines(JsonLdContextGenerator().generate().warnings)

  // `date` differs between Order and Line
  private val orders =
    """  Order:
      |    tree_root: true
      |    attributes:
      |      date:
      |        range: date
      |      lines:
      |        range: Line
      |        multivalued: true
      |        inlined_as_list: true
      |  Line:
      |    attributes:
      |      date:
      |        slot_uri: ex:lineDate
      |      quantity:
      |        range: integer
      |      parts:
      |        range: Line
      |        multivalued: true
      |        inlined_as_list: true
      |""".stripMargin

  "JsonLdContextGenerator" should {
    "give a key a scoped context where it means something else" in {
      given SchemaView = schemaOf(orders)
      val actual = rdfOf("""{"date": "2026-01-02", "lines": [{"date": "soon", "quantity": 2}]}""")
      val expected = turtle(
        """[ ex:date "2026-01-02"^^xsd:date ;
          |  ex:lines [ ex:lineDate "soon" ; ex:quantity 2 ] ] .""".stripMargin,
      )
      Models.isomorphic(actual, expected) shouldBe true
      warnings shouldBe empty
    }

    "keep the scoped context in objects of the same class inside each other" in {
      given SchemaView = schemaOf(orders)
      val actual = rdfOf(
        """{"lines": [{"date": "soon", "parts": [{"date": "later", "quantity": 1}]}]}""",
      )
      val expected = turtle(
        """[ ex:lines [ ex:lineDate "soon" ;
          |             ex:parts [ ex:lineDate "later" ; ex:quantity 1 ] ] ] .""".stripMargin,
      )
      Models.isomorphic(actual, expected) shouldBe true
      warnings shouldBe empty
    }

    "warn when objects inside each other need their own meanings of a key" in {
      // `child` and `x` differ between A and B, which nest in each other
      given SchemaView = schemaOf(
        """  Root:
          |    tree_root: true
          |    attributes:
          |      child:
          |        range: A
          |        inlined: true
          |  A:
          |    attributes:
          |      x:
          |      child:
          |        range: B
          |        inlined: true
          |  B:
          |    attributes:
          |      x:
          |        range: date
          |      child:
          |        range: A
          |        inlined: true
          |""".stripMargin,
      )
      warnings should contain(
        "Key with different meanings in nested objects (1): A (child, x)",
      )
    }

    "warn about a key that means different things without a tree root" in {
      given SchemaView = schemaOf(
        """  A:
          |    attributes:
          |      x:
          |  B:
          |    attributes:
          |      x:
          |        range: date
          |""".stripMargin,
      )
      warnings should contain(
        "Key with different meanings at the top (1): x (A, B)",
      )
    }

    "leave out a prefix that is also a key" in {
      given SchemaView = schemaOf(
        """  Thing:
          |    tree_root: true
          |    attributes:
          |      other:
          |        range: uriorcurie
          |""".stripMargin,
        prefixes = "  other: https://example.org/other/",
      )
      warnings should contain(
        "Prefix that is also a key (1): other",
      )
      contextOf(summon[SchemaView]).hcursor.downField("other").downField("@id").as[String] shouldBe
        Right("ex:other")
    }

    "leave out a prefix that would be a keyword" in {
      given SchemaView = schemaOf(
        """  Thing:
          |    tree_root: true
          |""".stripMargin,
        prefixes = """  "@import": https://example.org/remote/
                     |  "@vocab": https://example.org/vocab/
                     |  "@base": https://example.org/base/""".stripMargin,
      )
      warnings should contain(
        "Prefix that isn't a valid term (3): @import, @vocab, @base",
      )
      contextOf(summon[SchemaView]).hcursor.keys.get.filter(_.startsWith("@")) shouldBe
        Seq("@version")
    }

    "leave out a prefix that would be a keyword from emit_prefixes, with full_uris" in {
      given SchemaView = schemaOf(
        """  Thing:
          |    tree_root: true
          |""".stripMargin,
        prefixes = """  "@import": https://example.org/remote/""",
        extra = "emit_prefixes:\n  - \"@import\"",
      )
      val serialized =
        JsonLdContextGenerator().serialize(JsonLdContextGeneratorOptions(fullUris = true))
      parse(serialized).fold(throw _, identity).hcursor.downField(
        "@context",
      ).keys.get.toSet shouldBe
        Set("@version")
    }

    "leave out a prefix that would be a keyword, read from sh:declare by the OWL importer" in {
      val ontology =
        """@prefix owl: <http://www.w3.org/2002/07/owl#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |<https://example.org/o> a owl:Ontology ;
          |  sh:declare [ sh:prefix "@import" ; sh:namespace "https://example.org/remote/"^^xsd:anyURI ] ,
          |    [ sh:prefix "@vocab" ; sh:namespace "https://example.org/vocab/"^^xsd:anyURI ] .
          |<https://example.org/remote/A> a owl:Class .
          |<https://example.org/vocab/B> a owl:Class .
          |""".stripMargin
      val imported = OwlImporter().importSchema(ByteArrayInputStream(ontology.getBytes(UTF_8)))
      imported.prefixes.keySet should contain allOf ("@import", "@vocab")
      given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaView(imported))
      warnings should contain("Prefix that isn't a valid term (2): @import, @vocab")
      contextOf(summon[SchemaView]).hcursor.keys.get.filter(_.startsWith("@")) shouldBe
        Seq("@version")
    }

    "add the prefixes from default_curi_maps that the terms use" in {
      given SchemaView = schemaOf(
        """  Person:
          |    tree_root: true
          |    attributes:
          |      id:
          |        identifier: true
          |      name:
          |        slot_uri: foaf:name
          |""".stripMargin,
        extra = "default_curi_maps:\n  - semweb_context",
      )
      val context = contextOf(summon[SchemaView]).hcursor
      context.downField("foaf").as[String] shouldBe Right("http://xmlns.com/foaf/0.1/")
      context.downField("prov").succeeded shouldBe false
      val actual = rdfOf("""{"id": "foaf:bob", "name": "Bob"}""")
      val expected = turtle(
        """<http://xmlns.com/foaf/0.1/bob> <http://xmlns.com/foaf/0.1/name> "Bob" .""",
      )
      Models.isomorphic(actual, expected) shouldBe true
    }

    "add the prefixes in emit_prefixes" in {
      given SchemaView = schemaOf(
        """  Thing:
          |    tree_root: true
          |    attributes:
          |      id:
          |        identifier: true
          |      label:
          |""".stripMargin,
        extra = "default_curi_maps:\n  - semweb_context\nemit_prefixes:\n  - prov",
      )
      val actual = rdfOf("""{"id": "prov:x", "label": "X"}""")
      contextOf(summon[SchemaView]).hcursor.downField("prov").as[String] shouldBe
        Right("http://www.w3.org/ns/prov#")
      val expected = turtle("""<http://www.w3.org/ns/prov#x> ex:label "X" .""")
      Models.isomorphic(actual, expected) shouldBe true
    }

    "warn about a key that looks like a CURIE of another IRI" in {
      given SchemaView = schemaOf(
        """  Thing:
          |    tree_root: true
          |    attributes:
          |      kept:
          |        alias: ex:kept
          |      dropped:
          |        alias: "nope:dropped"
          |""".stripMargin,
      )
      warnings shouldBe Seq(
        "Key that isn't a valid term (1): Thing.dropped ('nope:dropped')",
      )
      val actual = rdfOf("""{"ex:kept": "a", "nope:dropped": "b"}""")
      Models.isomorphic(actual, turtle("""[ ex:kept "a" ; <nope:dropped> "b" ] .""")) shouldBe true
      val generated = JsonLdContextGenerator().serializeWithWarnings()
      generated.document shouldBe JsonLdContextGenerator().serialize()
      generated.warnings shouldBe Seq(
        GeneratorWarning("Key that isn't a valid term", Seq("Thing.dropped ('nope:dropped')")),
      )
    }

    "write URIs in full and no prefixes with full_uris" in {
      given SchemaView = schemaOf(orders)
      val context =
        JsonLdContextGenerator().serialize(JsonLdContextGeneratorOptions(fullUris = true))
      context should include("\"https://example.org/s/date\"")
      context should not include "\"ex:date\""
      context should not include "\"ex\":"
      context should not include "\"xsd\":"
    }

    "keep only the prefixes in emit_prefixes with full_uris" in {
      given SchemaView = schemaOf(
        """  Person:
          |    tree_root: true
          |    attributes:
          |      id:
          |        identifier: true
          |      name:
          |        slot_uri: foaf:name
          |""".stripMargin,
        extra = "default_curi_maps:\n  - semweb_context\nemit_prefixes:\n  - prov",
      )
      val serialized =
        JsonLdContextGenerator().serialize(JsonLdContextGeneratorOptions(fullUris = true))
      val context =
        parse(serialized).fold(throw _, identity).hcursor.downField("@context").focus.get
      context.asObject.get.keys.toSet shouldBe Set("@version", "prov", "id", "name")
      context.hcursor.downField("name").as[String] shouldBe Right("http://xmlns.com/foaf/0.1/name")
      val actual = readJsonLd(context, parse("""{"id": "prov:x", "name": "X"}""").toOption.get)
      val expected = turtle(
        """<http://www.w3.org/ns/prov#x> <http://xmlns.com/foaf/0.1/name> "X" .""",
      )
      Models.isomorphic(actual, expected) shouldBe true
    }

    "write a frame that embeds inlined objects down to the first cycle" in {
      given SchemaView = schemaOf(orders)
      val frame = frameOf(JsonLdContextGeneratorOptions(frame = true))
      frame("@type") shouldBe Json.fromString("ex:Order")
      frame("@omitGraph") shouldBe Json.True
      val lines = frame("https://example.org/s/lines").hcursor
      lines.get[String]("@embed") shouldBe Right("@always")
      val parts = lines.downField("https://example.org/s/parts")
      parts.get[String]("@embed") shouldBe Right("@always")
      parts.keys.map(_.toSet) shouldBe Some(Set("@embed", "@omitDefault"))
    }

    "never embed references in a frame" in {
      given SchemaView = schemaOf(
        """  Book:
          |    tree_root: true
          |    attributes:
          |      author:
          |        range: Person
          |  Person:
          |    attributes:
          |      id:
          |        identifier: true
          |        range: uri
          |""".stripMargin,
      )
      val frame = frameOf(JsonLdContextGeneratorOptions(frame = true))
      frame("https://example.org/s/author").hcursor.get[String]("@embed") shouldBe
        Right("@never")
    }

    "embed inlined objects in a frame for a slot that also takes references" in {
      given SchemaView = schemaOf(
        """  Person:
          |    tree_root: true
          |    attributes:
          |      home:
          |        any_of:
          |          - range: uri
          |          - range: Address
          |        inlined: true
          |  Address:
          |    attributes:
          |      street:
          |""".stripMargin,
      )
      val options = JsonLdContextGeneratorOptions(frame = true)
      val framed = JsonLdFrameIntegrationSpec.frameRdf(
        turtle("""[ a ex:Person ; ex:home [ ex:street "Main" ] ] ."""),
        JsonLdContextGenerator().serialize(options),
      )
      framed.hcursor.downField("home").get[String]("street") shouldBe Right("Main")
      WarningGenerator.lines(JsonLdContextGenerator().generate(options).warnings) should contain(
        "Slot with both references and inlined objects, framed as embedded (1): home (Person)",
      )
    }

    "refer to the context by its URL in a frame" in {
      given SchemaView = schemaOf(orders)
      val url = "https://example.org/s.context.jsonld"
      val frame = frameOf(JsonLdContextGeneratorOptions(frame = true, contextUrl = Some(url)))
      frame("@context") shouldBe Json.fromString(url)
    }

    "keep the list of a list document in a frame" in {
      given SchemaView = schemaOf(
        """  Thing:
          |    tree_root: true
          |    extensions:
          |      tree_root_as: list
          |    attributes:
          |      name:
          |""".stripMargin,
      )
      frameOf(JsonLdContextGeneratorOptions(frame = true))("@omitGraph") shouldBe Json.False
    }
  }

  private def frameOf(options: JsonLdContextGeneratorOptions)(using SchemaView): Map[String, Json] =
    parse(JsonLdContextGenerator().serialize(options)).fold(throw _, identity).asObject.get.toMap
}
