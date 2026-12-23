package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.SchemaImporter
import eu.neverblink.linkml.generator.options.{RdfFormat, ShaclImporterOptions}
import eu.neverblink.linkml.generator.importwarnings.{NonShaclRdf, PathNotProperty, UnreadShacl}
import eu.neverblink.linkml.runtime.{Reference, Uri}
import eu.neverblink.linkml.schemaview.SchemaView
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Shapes written by hand, in ways that [[ShaclGenerator]] doesn't write them. */
class ShaclImporterSpec extends AnyWordSpec, Matchers {
  import ShaclImporterSpec.*

  "A node shape" should {
    "become a class with its property shapes as slots, also blank ones" in {
      val schema = importOf("""
        |ex:PersonShape a sh:NodeShape ;
        |  sh:targetClass ex:Person ;
        |  rdfs:comment "A person" ;
        |  sh:property [ sh:path ex:name ; sh:datatype xsd:string ; sh:minCount 1 ; sh:maxCount 1 ] ,
        |    [ sh:path ex:knows ; sh:class ex:Person ] .
        |""").schema
      val person = schema.classes("Person")
      person.description.map(_.plain) shouldBe Some("A person")
      person.slots shouldBe Seq(Reference("name"), Reference("knows"))
      val name = schema.slotDefinitions("name")
      (name.range, name.required, name.multivalued) shouldBe (
        Some(Reference("string")),
        true,
        false,
      )
      val knows = schema.slotDefinitions("knows")
      (knows.range, knows.multivalued) shouldBe (Some(Reference("Person")), true)
    }

    "name classes and slots with non-ASCII IRIs by their codes" in {
      val schema = importOf("""
        |ex:고객 a sh:NodeShape ; sh:property [ sh:path ex:重量 ; sh:datatype xsd:string ] .
        |""").schema
      val cls = schema.classes("uace0uac1d")
      (cls.alias, cls.classUri) shouldBe (Some("고객"), Some(Uri("https://example.org/고객")))
      cls.slots shouldBe Seq(Reference("u91cdu91cf"))
      schema.slotDefinitions("u91cdu91cf").alias shouldBe Some("重量")
    }

    "allow extra slots unless it is closed" in {
      val schema = importOf("""
        |ex:Open a sh:NodeShape ; sh:property [ sh:path ex:a ] .
        |ex:Closed a sh:NodeShape ; sh:closed true ; sh:property [ sh:path ex:b ] .
        |""").schema
      schema.classes("Open").extraSlots.flatMap(_.allowed) shouldBe Some(true)
      schema.classes("Closed").extraSlots shouldBe None
    }

    "give the class of `sh:node` as the range" in {
      val schema = importOf("""
        |ex:Person a sh:NodeShape ; sh:property [ sh:path ex:address ; sh:node ex:Address ] .
        |ex:Address a sh:NodeShape ; sh:property [ sh:path ex:city ; sh:datatype xsd:string ] .
        |""").schema
      schema.slotDefinitions("address").range shouldBe Some(Reference("Address"))
    }

    "get its parents from `rdfs:subClassOf`" in {
      val schema = importOf("""
        |ex:Agent a sh:NodeShape, rdfs:Class ; sh:property [ sh:path ex:name ] .
        |ex:Person a sh:NodeShape, rdfs:Class ; rdfs:subClassOf ex:Agent ;
        |  sh:property [ sh:path ex:age ; sh:datatype xsd:integer ] .
        |""").schema
      schema.classes("Person").isA shouldBe Some(Reference("Agent"))
    }

    "keep both ranges if the class narrows its parent's to an unrelated class" in {
      val schema = importOf("""
        |ex:Sensor a sh:NodeShape, rdfs:Class ;
        |  sh:property [ sh:path ex:reading ; sh:class ex:Observation ] .
        |ex:Thermometer a sh:NodeShape, rdfs:Class ; rdfs:subClassOf ex:Sensor ;
        |  sh:property [ sh:path ex:reading ; sh:class ex:Temperature ] .
        |ex:Observation a rdfs:Class .
        |ex:Temperature a rdfs:Class .
        |""").schema
      val usage = schema.classes("Thermometer").slotUsage("reading")
      (usage.range, usage.allOf.map(_.range)) shouldBe
        (None, Seq(Some(Reference("Temperature"))))
      SchemaView.loadSchemaView(schema).map(_.validationProblems) shouldBe Right(Nil)
    }

    "merge with the other shapes of its class" in {
      val result = importOf("""
        |ex:A a sh:NodeShape ; sh:targetClass ex:Thing ; sh:property [ sh:path ex:a ] .
        |ex:B a sh:NodeShape ; sh:targetClass ex:Thing ; sh:property [ sh:path ex:b ] .
        |""")
      result.schema.classes.keySet shouldBe Set("Thing")
      result.schema.classes("Thing").slots shouldBe Seq(Reference("a"), Reference("b"))
    }
  }

  "RDFS in the shapes graph" should {
    lazy val schema = importOf("""
      |ex:Agent a rdfs:Class ; rdfs:label "Agent" ; skos:definition "Someone who acts" .
      |ex:Person a sh:NodeShape, rdfs:Class ; rdfs:subClassOf ex:Agent ;
      |  sh:property [ sh:path ex:givenName ; sh:datatype xsd:string ] ,
      |    [ sh:path ex:name ; sh:datatype xsd:string ] .
      |ex:givenName a rdf:Property ; rdfs:subPropertyOf ex:name ; rdfs:label "given name" ;
      |  rdfs:seeAlso <https://schema.org/givenName> .
      |""")

    "give a class without a shape for a parent" in {
      schema.schema.classes("Person").isA shouldBe Some(Reference("Agent"))
      val agent = schema.schema.classes("Agent")
      (agent.title.map(_.plain), agent.description.map(_.plain)) shouldBe
        (Some("Agent"), Some("Someone who acts"))
    }

    "give a slot the property's annotations, and its parent property as `is_a`" in {
      val givenName = schema.schema.slotDefinitions("givenName")
      givenName.title.map(_.plain) shouldBe Some("given name")
      givenName.seeAlso.map(_.original) shouldBe Seq("https://schema.org/givenName")
      givenName.isA shouldBe Some(Reference("name"))
    }

    "be read in full" in {
      schema.warnings shouldBe empty
    }
  }

  "A property shape" should {
    "read a shape that only warns as a recommended slot" in {
      val result = importOf("""
        |ex:Dataset a sh:NodeShape ;
        |  sh:property [ sh:path ex:keyword ; sh:minCount 1 ; sh:severity sh:Warning ] ,
        |    [ sh:path ex:title ; sh:minCount 1 ; sh:severity sh:Violation ] .
        |""")
      val slots = result.schema.slotDefinitions
      (slots("keyword").recommended, slots("keyword").required) shouldBe (true, false)
      slots("title").required shouldBe true
      result.warnings shouldBe empty
    }

    "read a datatype in `sh:class` as a type" in {
      val schema = importOf("""
        |ex:File a sh:NodeShape ;
        |  sh:property [ sh:path ex:checksum ; sh:class xsd:hexBinary ] .
        |ex:ChecksumShape a sh:NodeShape ; sh:targetClass xsd:hexBinary .
        |""").schema
      schema.classes.keySet shouldBe Set("File")
      schema.types(schema.slotDefinitions("checksum").range.get.value).typeUri.map(
        _.original,
      ) shouldBe
        Some("http://www.w3.org/2001/XMLSchema#hexBinary")
    }

    "read `sh:in` with one integer as `equals_number`, and leave other numbers unread" in {
      val result = importOf("""
        |ex:Box a sh:NodeShape ;
        |  sh:property [ sh:path ex:sides ; sh:datatype xsd:integer ; sh:in ( 6 ) ] ,
        |    [ sh:path ex:open ; sh:datatype xsd:boolean ; sh:in ( true ) ] .
        |""")
      result.schema.slotDefinitions("sides").equalsNumber shouldBe Some(6)
      result.schema.slotDefinitions("open").equalsStringIn shouldBe empty
      result.report.warnings.collect { case w: UnreadShacl => w.predicate } shouldBe Seq("sh:in")
    }

    "read `sh:in` with literals as `equals_string_in`, and with IRIs as an enum" in {
      val schema = importOf("""
        |ex:Shirt a sh:NodeShape ;
        |  sh:property [ sh:path ex:size ; sh:in ( "S" "M" "L" ) ] ,
        |    [ sh:path ex:color ; sh:in ( ex:Red ex:Blue ) ] .
        |""").schema
      val size = schema.slotDefinitions("size")
      (size.range, size.equalsStringIn) shouldBe (Some(Reference("string")), Seq("S", "M", "L"))
      val color = schema.slotDefinitions("color")
      color.range shouldBe Some(Reference("ColorEnum"))
      schema.enums("ColorEnum").permissibleValues.values.map(v =>
        (v.text, v.meaning),
      ).toSeq shouldBe
        Seq(
          "Red" -> Some(Uri("https://example.org/Red")),
          "Blue" -> Some(Uri("https://example.org/Blue")),
        )
    }

    "read `sh:or` of ranges as `any_of`" in {
      val schema = importOf("""
        |ex:Box a sh:NodeShape ;
        |  sh:property [ sh:path ex:content ; sh:or ( [ sh:datatype xsd:integer ] [ sh:class ex:Box ] ) ] .
        |""").schema
      val content = schema.slotDefinitions("content")
      content.range shouldBe None
      content.anyOf.map(_.range) shouldBe Seq(Some(Reference("integer")), Some(Reference("Box")))
    }

    "read a bound, a pattern and lengths" in {
      val slot = importOf("""
        |ex:Code a sh:NodeShape ;
        |  sh:property [ sh:path ex:code ; sh:datatype xsd:string ; sh:pattern "^[A-Z]+$" ;
        |    sh:minLength 2 ; sh:maxLength 4 ] ,
        |    [ sh:path ex:count ; sh:datatype xsd:integer ; sh:minInclusive 0 ; sh:maxInclusive 9 ] .
        |""").schema.slotDefinitions
      (slot("code").pattern, slot("code").minimumLength, slot("code").maximumLength) shouldBe
        (Some("^[A-Z]+$"), Some(2), Some(4))
      (slot("count").minimumValue.map(_.value), slot("count").maximumValue.map(_.value)) shouldBe
        (Some("0"), Some("9"))
    }

    "give a datatype that isn't built in a type of its own" in {
      val schema = importOf("""
        |ex:Item a sh:NodeShape ;
        |  sh:property [ sh:path ex:amount ; sh:datatype xsd:nonNegativeInteger ] .
        |""").schema
      val t = schema.types(schema.slotDefinitions("amount").range.get.value)
      t.typeof shouldBe Some(Reference("integer"))
    }

    "be skipped with a warning if its path isn't one property" in {
      val result = importOf("""
        |ex:Person a sh:NodeShape ;
        |  sh:property [ sh:path [ sh:inversePath ex:parent ] ; sh:minCount 1 ] .
        |""")
      result.report.warnings.collect { case w: PathNotProperty => w }.size shouldBe 1
      result.schema.slotDefinitions shouldBe empty
    }
  }

  "What the importer doesn't read" should {
    "be reported by predicate" in {
      val result = importOf("""
        |ex:Person a sh:NodeShape ;
        |  ex:reviewed "2026-01-01" ;
        |  sh:property [ sh:path ex:age ; sh:datatype xsd:integer ; sh:minExclusive 0 ] .
        |""")
      result.report.warnings.collect { case w: UnreadShacl =>
        (w.predicate, w.tripleCount)
      } shouldBe
        Seq("sh:minExclusive" -> 1)
      result.report.warnings.collect { case w: NonShaclRdf => w.predicate } shouldBe
        Seq("ex:reviewed")
    }

    "include `sh:not` nested too deep" in {
      def chain(n: Int) = (0 until n).map(i => s"_:n$i sh:not _:n${i + 1} .").mkString("\n")
      def unread(n: Int) = importOf(s"""
        |ex:Box a sh:NodeShape ;
        |  sh:property [ sh:path ex:size ; sh:not _:n0 ] ;
        |  sh:not [ sh:property [ sh:path ex:size ; sh:not _:n0 ] ] .
        |${chain(n)}
        |""").report.warnings.collect { case w: UnreadShacl => w.predicate }
      unread(30) shouldBe empty
      unread(20_000) shouldBe Seq("sh:not")
    }
  }

  "The schema" should {
    "get its id, title and description from the `owl:Ontology`" in {
      val schema = importOf("""
        |<https://example.org/people> a owl:Ontology ; rdfs:label "People" ; rdfs:comment "Shapes" .
        |ex:Person a sh:NodeShape ; sh:property [ sh:path ex:name ] .
        |""").schema
      schema.id shouldBe Uri("https://example.org/people")
      schema.title.map(_.plain) shouldBe Some("People")
      schema.description.map(_.plain) shouldBe Some("Shapes")
    }

    "get its id and title from the IRI with the prefixes, without an `owl:Ontology`" in {
      val declared = importOf("""
        |<https://example.org/shapes> rdfs:label "Shapes" ;
        |  sh:declare [ sh:prefix "ex" ; sh:namespace "https://example.org/"^^xsd:anyURI ] .
        |ex:Person a sh:NodeShape ; sh:property [ sh:path ex:name ] .
        |""").schema
      (declared.id, declared.title.map(_.plain)) shouldBe
        (Uri("https://example.org/shapes"), Some("Shapes"))
      val used = importOf("""
        |ex:Person a sh:NodeShape ;
        |  sh:sparql [ sh:prefixes <https://example.org/shapes> ; sh:select "SELECT $this {}" ] .
        |""").schema
      used.id shouldBe Uri("https://example.org/shapes")
    }

    "get the prefixes of `sh:declare`, which N-Triples needs" in {
      val nt =
        """<https://example.org/shapes> <http://www.w3.org/ns/shacl#declare> _:d .
          |_:d <http://www.w3.org/ns/shacl#prefix> "ex" .
          |_:d <http://www.w3.org/ns/shacl#namespace> "https://example.org/vocab/" .
          |<https://example.org/vocab/Person> <http://www.w3.org/ns/shacl#property> _:p .
          |_:p <http://www.w3.org/ns/shacl#path> <https://example.org/vocab/name> .
          |""".stripMargin
      val result = ShaclImporter().importWithWarnings(
        java.io.ByteArrayInputStream(nt.getBytes("UTF-8")),
        ShaclImporterOptions(inputFormat = RdfFormat.Nt),
      )
      result.schema.prefixes.get("ex").map(_.prefixReference.original) shouldBe
        Some("https://example.org/vocab/")
      result.warnings shouldBe empty
    }

    "load without problems" in {
      val schema = importOf("""
        |ex:Person a sh:NodeShape ; sh:closed true ;
        |  sh:property [ sh:path ex:name ; sh:datatype xsd:string ; sh:maxCount 1 ] ,
        |    [ sh:path ex:pet ; sh:class ex:Animal ] .
        |ex:Employee a sh:NodeShape ;
        |  sh:property [ sh:path ex:name ; sh:datatype xsd:string ; sh:minCount 1 ; sh:maxCount 1 ] .
        |""").schema
      SchemaView.loadSchemaView(schema).map(_.validationProblems) shouldBe Right(Nil)
    }
  }
}

object ShaclImporterSpec {

  private val prefixes =
    """PREFIX ex: <https://example.org/>
      |PREFIX sh: <http://www.w3.org/ns/shacl#>
      |PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
      |PREFIX owl: <http://www.w3.org/2002/07/owl#>
      |PREFIX xsd: <http://www.w3.org/2001/XMLSchema#>
      |PREFIX dcterms: <http://purl.org/dc/terms/>
      |PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#>
      |PREFIX skos: <http://www.w3.org/2004/02/skos/core#>
      |""".stripMargin

  def importOf(shapes: String): SchemaImporter.Result =
    ShaclImporter().importWithWarnings(
      java.io.ByteArrayInputStream((prefixes + shapes.stripMargin).getBytes("UTF-8")),
    )
}
