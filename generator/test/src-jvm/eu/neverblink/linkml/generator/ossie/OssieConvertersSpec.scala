package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.SchemaImporter
import eu.neverblink.linkml.generator.options.*
import eu.neverblink.linkml.generator.owl.{OwlCorpusSpec, OwlGenerator, OwlImporter}
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.shacl.ShaclGenerator
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.runtime.PlainText
import eu.neverblink.linkml.schemaview.{SchemaCodec, SchemaIssues, SchemaView}
import org.eclipse.rdf4j.model.util.{Models, RDFCollections}
import org.eclipse.rdf4j.model.vocabulary.{OWL, RDF, RDFS, SHACL, XSD}
import org.eclipse.rdf4j.model.{IRI, Literal, Model, Resource, Value}
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.eclipse.rdf4j.sail.shacl.ShaclValidator
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.virtuslab.yaml.parseYaml

import java.io.{ByteArrayInputStream, StringReader}
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

/** The test cases of the OWL, RDFS, SHACL and LinkML converters in apache/ossie-converters, which
  * run these conversions through the Python bindings: Ossie to LinkML and on to OWL, RDFS or SHACL,
  * and OWL, RDFS or LinkML to Ossie.
  */
class OssieConvertersSpec extends AnyWordSpec, Matchers {
  import OssieConvertersSpec.*

  private lazy val flights = OssieCorpusSpec.text("flights")
  private lazy val flightsSchema = fromOssie(flights, "https://example.org/flights")
  private lazy val flightsEntityTypes =
    decode(flights).ontology.filter(_.conceptType == ConceptType.EntityType).map(
      _.concept.verbatim,
    ).toSet

  /** The classes the importer makes for relationships with several roles. */
  private val flightsRelationships =
    Set("FlightRegistersLongitudeSeries", "FlightRegistersLatitudeSeries")

  "Ossie to LinkML" should {
    "warn about ontology mappings and derived_by rules" in {
      val warnings = OssieImporter().importWithWarnings(stream(withMappingAndRule)).warnings
      warnings.exists(_.contains("Ontology mapping, which is not read")) shouldBe true
      warnings.exists(_.contains("derived_by")) shouldBe true
    }

    "give the schema an id from the ontology's name, or the one asked for" in {
      fromOssie(flights).root.id.original shouldBe "https://example.org/flights"
      flightsSchema.root.id.original shouldBe "https://example.org/flights"
      fromOssie(flights, "https://ossie.apache.org/flights").root.id.original shouldBe
        "https://ossie.apache.org/flights"
    }

    "give a schema that loads without errors" in {
      flightsSchema.validationProblems shouldBe empty
    }

    "turn entity types into classes, value types into types, and a list of values into an enum" in {
      val schema = flightsSchema.root
      schema.name shouldBe "Flights"
      schema.description shouldBe Some(PlainText("Ontology of flights into and out of airports."))
      schema.classes.keySet should contain allOf ("Airport", "Flight", "Carrier")
      schema.types.keySet should contain("DegreesLatitude")
      schema.enums("CancelationCode").permissibleValues.keySet shouldBe Set("A", "B", "C", "D")
      schema.classes("Airport").attributes.keySet should contain("code")
    }

    "give exactly the LinkML schema of the books example" in {
      val result = OssieImporter().importWithWarnings(stream(booksOssie)).schema
      val expected = SchemaCodec.decode(parseYaml(booksLinkml).toOption.get)
      OwlCorpusSpec.yamlOf(result) shouldBe OwlCorpusSpec.yamlOf(expected)
    }
  }

  "LinkML to Ossie" should {
    lazy val back = OssieGenerator(using flightsSchema).generate()

    "keep the name, description and version" in {
      back.name shouldBe "Flights"
      back.description shouldBe Some("Ontology of flights into and out of airports.")
      back.version shouldBe "0.3.0.dev0"
    }

    "turn the minimum and maximum value back into bounds" in {
      concept(back, "DegreesLatitude").requires.sorted shouldBe
        Seq("DegreesLatitude <= 90", "DegreesLatitude >= -90")
    }

    "turn an enum into one IN over its values" in {
      concept(back, "CancelationCode").requires shouldBe
        Seq("CancelationCode IN ('A', 'B', 'C', 'D')")
    }

    "give exactly the Ossie ontology of the books example" in {
      val result = OssieGenerator(using load(booksLinkml)).generate()
      OwlCorpusSpec.differences("ontology", decode(booksOssie), result) shouldBe empty
    }

    "write IRIs in full without a prefix to shorten them" in {
      val stripped = booksLinkml
        .replace("  ex: https://example.org/books/\n", "")
        .replace("  xsd: http://www.w3.org/2001/XMLSchema#\n", "")
        .replaceAll("(?m)^ *(class_uri|slot_uri|uri): .*\n", "")
      val o = OssieGenerator(using load(stripped)).generate()
      o.prefixes shouldBe empty
      // A class without a class_uri is named by the schema's namespace and its name
      concept(o, "Book").iri shouldBe Some("https://example.org/books/Book")
      // A type without a uri of its own has the one of its base, which isn't its IRI
      concept(o, "Isbn").iri shouldBe None
      // A slot URI is built from the snake_case slot name, not the alias
      val book = relationships(o, "Book")
      book("isbn").iri shouldBe Some("https://example.org/books/isbn")
      book("writtenBy").iri shouldBe Some("https://example.org/books/written_by")
    }
  }

  "Ossie to OWL" should {
    lazy val owl = parse(OwlGenerator(using flightsSchema).serialize())

    "make an ontology with a class for each entity type and for a list of values" in {
      owl.contains(iri("https://example.org/flights"), RDF.TYPE, OWL.ONTOLOGY) shouldBe true
      // Named classes only: the class of the enumeration's `owl:oneOf` has no IRI
      owl.filter(null, RDF.TYPE, OWL.CLASS).subjects().asScala.collect { case i: IRI => i }
        .toSet shouldBe (flightsEntityTypes ++ flightsRelationships + "CancelationCode").map(flight)
    }

    "make a relationship to an entity type an object property, at most one for ManyToOne" in {
      val city = flight("Airport.city")
      owl.contains(city, RDF.TYPE, OWL.OBJECTPROPERTY) shouldBe true
      objectOf(owl, city, RDFS.DOMAIN) shouldBe Some(flight("Airport"))
      objectOf(owl, city, RDFS.RANGE) shouldBe Some(flight("City"))
      restrictions(owl, flight("Airport"), city) shouldBe Map(
        OWL.ALLVALUESFROM -> flight("City"),
        OWL.MAXCARDINALITY -> 1,
      )
    }

    "make a required relationship to a value type a functional data property with its range" in {
      val latitude = flight("Airport.latitude")
      owl.contains(latitude, RDF.TYPE, OWL.DATATYPEPROPERTY) shouldBe true
      owl.contains(latitude, RDF.TYPE, OWL.FUNCTIONALPROPERTY) shouldBe true
      // `requires: [Airport.latitude]` and ManyToOne: exactly one
      restrictions(owl, flight("Airport"), latitude)(OWL.CARDINALITY) shouldBe 1
      // DegreesLatitude is a datatype of its own, which restricts the one it is built on
      objectOf(owl, latitude, RDFS.RANGE) shouldBe Some(flight("DegreesLatitude"))
      val datatype = objectOf(owl, flight("DegreesLatitude"), OWL.EQUIVALENTCLASS).get
      objectOf(owl, datatype, OWL.ONDATATYPE) shouldBe Some(XSD.DECIMAL)
      val facets = list(owl, objectOf(owl, datatype, OWL.WITHRESTRICTIONS).get).flatMap(item =>
        owl.filter(item.asInstanceOf[Resource], null, null).asScala
          .map(t => t.getPredicate -> t.getObject.asInstanceOf[Literal].intValue),
      )
      facets.toMap shouldBe Map(
        iri(XSD.NAMESPACE + "minInclusive") -> -90,
        iri(XSD.NAMESPACE + "maxInclusive") -> 90,
      )
    }

    "make identify_by a key" in {
      list(owl, objectOf(owl, flight("City"), OWL.HASKEY).get) shouldBe
        Seq(flight("City.name"), flight("City.state"))
    }

    "make a list of values a class of individuals" in {
      val oneOf =
        objectOf(owl, objectOf(owl, flight("CancelationCode"), OWL.EQUIVALENTCLASS).get, OWL.ONEOF)
      val values = list(owl, oneOf.get)
      values shouldBe "ABCD".map(c => flight(s"CancelationCode.$c"))
      values.forall(v =>
        owl.contains(v.asInstanceOf[Resource], RDF.TYPE, OWL.NAMEDINDIVIDUAL),
      ) shouldBe
        true
    }

    "make a subtype a subclass, and put no count on a relationship without a multiplicity" in {
      val people = parse(OwlGenerator(using peopleSchema).serialize())
      people.contains(person("Employee"), RDFS.SUBCLASSOF, person("Person")) shouldBe true
      restrictions(people, person("Person"), person("Person.knows")) shouldBe
        Map(OWL.ALLVALUESFROM -> person("Person"))
    }
  }

  "OWL to Ossie" should {
    lazy val library = fromOwl(libraryOwl)

    "turn classes into entity types" in {
      library.name shouldBe "Library"
      library.prefixes shouldBe Map("lib" -> "https://example.org/library/")
      concept(library, "Person").extendsConcepts shouldBe Seq("Agent")
      concept(library, "Agent").description shouldBe Some("Someone who can write a book.")
      concept(library, "Book").iri shouldBe Some("lib:Book")
    }

    "turn properties into relationships of their domain" in {
      val book = relationships(library, "Book")
      book.keySet shouldBe Set("isbn", "author", "pages", "format")
      book.view.mapValues(_.roles.map(_.concept.verbatim)).toMap shouldBe Map(
        "isbn" -> Seq("String"),
        "author" -> Seq("Agent"),
        "pages" -> Seq("Integer"),
        "format" -> Seq("Format"),
      )
      book("author").verbalizes shouldBe Seq("{Book} is written by {Agent}")
      book("isbn").description shouldBe Some("The ISBN of the book.")
    }

    "turn cardinalities and keys into multiplicities, requires and identify_by" in {
      // A functional property and `owl:maxCardinality 1` both mean one value
      relationships(library, "Book").view.mapValues(_.multiplicity).toMap shouldBe Map(
        "isbn" -> Some(Multiplicity.OneToOne),
        "author" -> Some(Multiplicity.ManyToOne),
        "pages" -> Some(Multiplicity.ManyToOne),
        "format" -> Some(Multiplicity.ManyToOne),
      )
      // `owl:minCardinality 1` makes the relationship required, which an identifier is anyway
      concept(library, "Book").requires shouldBe empty
      concept(library, "Book").identifyBy shouldBe Seq("isbn")
    }

    "turn a datatype restriction into a bound, and a class of individuals into a list of values" in {
      relationships(library, "Book")("pages").requires shouldBe Seq("Integer >= 1")
      val format = concept(library, "Format")
      (format.conceptType, format.extendsConcepts) shouldBe
        (ConceptType.ValueType, Seq("String"))
      format.requires shouldBe Seq("Format IN ('Hardcover', 'Paperback')")
    }

    "turn a pattern into REGEXP_LIKE" in {
      relationships(fromOwl(libraryOwl + shelfMarkOwl), "Book")("shelf_mark").requires shouldBe
        Seq("REGEXP_LIKE(String, '^[A-Z]+[0-9]+$')")
    }

    "put a property without a domain on Thing" in {
      relationships(library, "Thing").keySet shouldBe Set("related")
      concept(library, "Agent").extendsConcepts shouldBe Seq("Thing")
      concept(library, "Book").extendsConcepts shouldBe Seq("Thing")
    }

    "warn about individuals" in {
      warningsOf(libraryOwl + "lib:mobyDick a lib:Book .\n")
        .exists(_.toLowerCase.contains("individual")) shouldBe true
    }

    "keep text in another language when there is none in the one asked for" in {
      val english = "\"Someone who can write a book.\""
      val italian = "\"Qualcuno che può scrivere un libro.\"@it"
      def description(document: String, language: String) =
        concept(fromOwl(document, language = language), "Agent").description
      description(libraryOwl.replace(english, italian), "en") shouldBe
        Some("Qualcuno che può scrivere un libro.")
      val both = libraryOwl.replace(english, s"$italian , $english@en")
      description(both, "it") shouldBe Some("Qualcuno che può scrivere un libro.")
      description(both, "en") shouldBe Some("Someone who can write a book.")
    }

    "read N-Triples as Turtle" in {
      fromOwl(nTriples(libraryOwl)).ontology.map(_.concept.verbatim).toSet shouldBe
        library.ontology.map(_.concept.verbatim).toSet
    }

    "name the ontology as asked" in {
      fromOwl(libraryOwl, name = Some("Books")).name shouldBe "Books"
    }
  }

  "Ossie to OWL and back" should {
    "keep the concepts, subtypes, relationships, counts and keys" in {
      val back = fromOwl(OwlGenerator(using peopleSchema).serialize())
      // Name is a datatype of its own in OWL
      back.ontology.map(_.concept.verbatim).toSet shouldBe Set("Person", "Employee", "Name")
      concept(back, "Employee").extendsConcepts shouldBe Seq("Person")
      val person = relationships(back, "Person")
      person.view.mapValues(_.roles.map(_.concept.verbatim)).toMap shouldBe
        Map("name" -> Seq("Name"), "knows" -> Seq("Person"))
      person("name").multiplicity shouldBe Some(Multiplicity.OneToOne)
      person("knows").multiplicity shouldBe None
      concept(back, "Person").identifyBy shouldBe Seq("name")
    }
  }

  "Ossie to RDFS" should {
    lazy val rdfs = parse(RdfsGenerator(using flightsSchema).serialize())

    "make a class for each entity type, and one with the values of a list as its instances" in {
      rdfs.filter(null, RDF.TYPE, RDFS.CLASS).subjects().asScala.toSet shouldBe
        (flightsEntityTypes ++ flightsRelationships + "CancelationCode").map(flight)
      rdfs.filter(null, RDF.TYPE, flight("CancelationCode")).subjects().size shouldBe 4
    }

    "make a relationship a property, with the text of its verbalization as its label" in {
      val latitude = flight("Airport.latitude")
      rdfs.contains(latitude, RDF.TYPE, RDF.PROPERTY) shouldBe true
      objectOf(rdfs, latitude, RDFS.DOMAIN) shouldBe Some(flight("Airport"))
      // RDFS gets the datatype a value type is built on
      objectOf(rdfs, latitude, RDFS.RANGE) shouldBe Some(XSD.DECIMAL)
      objectOf(rdfs, latitude, RDFS.LABEL).map(_.stringValue) shouldBe Some("centers at")
      objectOf(rdfs, flight("Airport.city"), RDFS.RANGE) shouldBe Some(flight("City"))
    }

    "make a subtype a subclass, without counts" in {
      val people = parse(RdfsGenerator(using peopleSchema).serialize())
      people.contains(person("Employee"), RDFS.SUBCLASSOF, person("Person")) shouldBe true
      objectOf(people, person("Person.name"), RDFS.RANGE) shouldBe Some(XSD.STRING)
      objectOf(people, person("Person.knows"), RDFS.RANGE) shouldBe Some(person("Person"))
      people.filter(null, RDF.TYPE, OWL.FUNCTIONALPROPERTY) shouldBe empty
    }
  }

  "RDFS to Ossie" should {
    lazy val library = fromOwl(libraryRdfs)

    "turn classes into entity types" in {
      library.ontology.map(_.concept.verbatim).toSet shouldBe Set(
        "Thing",
        "Agent",
        "Person",
        "Book",
      )
      library.ontology.map(_.conceptType).toSet shouldBe Set(ConceptType.EntityType)
      concept(library, "Person").extendsConcepts shouldBe Seq("Agent")
      concept(library, "Agent").description shouldBe Some("Someone who can write a book.")
      concept(library, "Book").iri shouldBe Some("lib:Book")
      library.prefixes shouldBe Map("lib" -> "https://example.org/library/")
    }

    "turn properties into relationships of their domain, without counts" in {
      val book = relationships(library, "Book")
      book.keySet shouldBe Set("title", "author", "pages", "note")
      // A datatype gives a built-in value type, a class its entity type, and rdfs:Literal Any
      book.view.mapValues(_.roles.map(_.concept.verbatim)).toMap shouldBe Map(
        "title" -> Seq("String"),
        "author" -> Seq("Agent"),
        "pages" -> Seq("Integer"),
        "note" -> Seq("Any"),
      )
      book("author").verbalizes shouldBe Seq("{Book} is written by {Agent}")
      book("title").description shouldBe Some("The title of the book.")
      book.values.map(_.multiplicity).toSet shouldBe Set(None)
    }

    "put a property without a domain on Thing" in {
      relationships(library, "Thing").keySet shouldBe Set("related")
      concept(library, "Agent").extendsConcepts shouldBe Seq("Thing")
      concept(library, "Book").extendsConcepts shouldBe Seq("Thing")
    }

    "warn about individuals" in {
      warningsOf(libraryRdfs + "lib:mobyDick a lib:Book .\n")
        .exists(_.toLowerCase.contains("individual")) shouldBe true
    }

    "keep text in another language when there is none in the one asked for" in {
      val english = "\"Someone who can write a book.\""
      val italian = "\"Qualcuno che può scrivere un libro.\"@it"
      def description(document: String, language: String) =
        concept(fromOwl(document, language = language), "Agent").description
      description(libraryRdfs.replace(english, italian), "en") shouldBe
        Some("Qualcuno che può scrivere un libro.")
      val both = libraryRdfs.replace(english, s"$italian , $english@en")
      description(both, "it") shouldBe Some("Qualcuno che può scrivere un libro.")
      description(both, "en") shouldBe Some("Someone who can write a book.")
    }

    "read N-Triples as Turtle" in {
      fromOwl(nTriples(libraryRdfs)).ontology.map(_.concept.verbatim).toSet shouldBe
        library.ontology.map(_.concept.verbatim).toSet
    }

    "name the ontology after the prefix of its terms, or as asked" in {
      library.name shouldBe "lib"
      fromOwl(libraryRdfs, name = Some("Books")).name shouldBe "Books"
    }
  }

  "Ossie to RDFS and back" should {
    "keep the classes, subtypes and relationships, but no counts or keys" in {
      val back = fromOwl(RdfsGenerator(using peopleSchema).serialize())
      back.ontology.map(_.concept.verbatim).toSet shouldBe Set("Person", "Employee")
      concept(back, "Employee").extendsConcepts shouldBe Seq("Person")
      val person = relationships(back, "Person")
      person.view.mapValues(_.roles.map(_.concept.verbatim)).toMap shouldBe
        Map("name" -> Seq("String"), "knows" -> Seq("Person"))
      person.values.map(_.multiplicity).toSet shouldBe Set(None)
      concept(back, "Person").identifyBy shouldBe empty
    }
  }

  "Ossie to SHACL" should {
    lazy val shapes = parse(ShaclGenerator(using flightsSchema).serialize(open))
    lazy val people = fromOssie(peopleWithSalary, "https://example.org/people")
    def peopleShapes(options: ShaclGeneratorOptions) =
      ShaclGenerator(using people).serialize(options)

    "make a node shape for each entity type, which is also its class" in {
      val nodeShapes = shapes.filter(null, RDF.TYPE, SHACL.NODE_SHAPE).subjects().asScala.toSet
      nodeShapes shouldBe (flightsEntityTypes ++ flightsRelationships).map(flight)
      nodeShapes.foreach(s => shapes.contains(s, RDF.TYPE, RDFS.CLASS) shouldBe true)
    }

    "make a relationship a property shape, with its counts and range" in {
      val latitude = propertyShape(shapes, flight("Airport"), flight("Airport.latitude"))
      objectOf(shapes, latitude, SHACL.MIN_COUNT).map(int) shouldBe Some(1)
      objectOf(shapes, latitude, SHACL.MAX_COUNT).map(int) shouldBe Some(1)
      objectOf(shapes, latitude, SHACL.DATATYPE) shouldBe Some(XSD.DECIMAL)
      objectOf(shapes, latitude, SHACL.MIN_INCLUSIVE).map(int) shouldBe Some(-90)
      objectOf(shapes, latitude, SHACL.MAX_INCLUSIVE).map(int) shouldBe Some(90)
      val city = propertyShape(shapes, flight("Airport"), flight("Airport.city"))
      objectOf(shapes, city, SHACL.CLASS) shouldBe Some(flight("City"))
    }

    "make a list of values an sh:in of IRIs" in {
      val code =
        propertyShape(shapes, flight("CancelationReason"), flight("CancelationReason.code"))
      list(shapes, objectOf(shapes, code, SHACL.IN).get) shouldBe
        "ABCD".map(c => flight(s"CancelationCode.$c"))
    }

    "make open shapes when asked" in {
      val open = parse(peopleShapes(ShaclGeneratorOptions(open = true)))
      open.filter(null, RDF.TYPE, SHACL.NODE_SHAPE).subjects().asScala
        .map(objectOf(open, _, SHACL.CLOSED)).toSet shouldBe Set(None)
    }

    "make closed shapes, except for a concept with subtypes" in {
      val closed = parse(peopleShapes(ShaclGeneratorOptions()))
      objectOf(closed, person("Employee"), SHACL.CLOSED).map(_.stringValue) shouldBe Some("true")
      // An Employee has properties Person's shape doesn't list
      objectOf(closed, person("Person"), SHACL.CLOSED) shouldBe None
    }

    "repeat the properties of the supertype in the shape of a subtype" in {
      val open = parse(peopleShapes(ShaclGeneratorOptions(open = true)))
      propertyShape(open, person("Employee"), person("Employee.earns"))
      val name = propertyShape(open, person("Employee"), person("Person.name"))
      objectOf(open, name, SHACL.MIN_COUNT).map(int) shouldBe Some(1)
    }

    "accept extra properties only in open shapes" in {
      val extra = "p:ann <https://example.org/other/nickname> \"Annie\" ."
      val open = peopleShapes(ShaclGeneratorOptions(open = true))
      val closed = peopleShapes(ShaclGeneratorOptions())
      conforms(open, ann()) shouldBe true
      conforms(open, ann(extra)) shouldBe true
      // rdf:type isn't an extra property
      conforms(closed, ann()) shouldBe true
      conforms(closed, ann(extra)) shouldBe false
    }

    "reject a missing required property" in {
      val data = "PREFIX p: <https://example.org/people/>\np:bob a p:Person ."
      conforms(peopleShapes(ShaclGeneratorOptions(open = true)), data) shouldBe false
    }

    "name the shapes after the ontology without a schema id" in {
      val shapes = parse(ShaclGenerator(using fromOssie(peopleWithSalary)).serialize(open))
      val names = shapes.filter(null, RDF.TYPE, SHACL.NODE_SHAPE).subjects().asScala
        .map(_.stringValue).toSet
      names shouldBe Set("https://example.org/people/Person", "https://example.org/people/Employee")
    }
  }
}

object OssieConvertersSpec {
  private val open = ShaclGeneratorOptions(open = true)

  /** People, with a subtype, which crosses over to OWL and RDFS in full. */
  private val peopleOssie =
    """version: 0.3.0.dev0
      |name: People
      |ontology:
      |- concept: Name
      |  type: ValueType
      |  extends: [String]
      |- concept: Person
      |  type: EntityType
      |  identify_by: [name]
      |  relationships:
      |  - name: name
      |    roles: [{concept: Name}]
      |    verbalizes: ['{Person} is called {Name}']
      |    multiplicity: OneToOne
      |  - name: knows
      |    roles: [{concept: Person}]
      |    verbalizes: ['{Person} knows {Person}']
      |- concept: Employee
      |  type: EntityType
      |  extends: [Person]
      |""".stripMargin

  /** People, with a required relationship and an optional one, for SHACL. */
  private val peopleWithSalary =
    """version: 0.3.0.dev0
      |name: People
      |ontology:
      |- concept: Name
      |  type: ValueType
      |  extends: [String]
      |- concept: Salary
      |  type: ValueType
      |  extends: [Decimal]
      |- concept: Person
      |  type: EntityType
      |  identify_by: [name]
      |  relationships:
      |  - name: name
      |    roles: [{concept: Name}]
      |    verbalizes: ['{Person} is called {Name}']
      |    multiplicity: OneToOne
      |- concept: Employee
      |  type: EntityType
      |  extends: [Person]
      |  relationships:
      |  - name: earns
      |    roles: [{concept: Salary}]
      |    verbalizes: ['{Employee} earns {Salary}']
      |    multiplicity: ManyToOne
      |""".stripMargin

  private val withMappingAndRule =
    """version: 0.3.0.dev0
      |name: Things
      |ontology:
      |- concept: Thing
      |  type: EntityType
      |  relationships:
      |  - name: big
      |    roles: [{concept: Boolean}]
      |    verbalizes: ['{Thing} is big {Boolean}']
      |    multiplicity: ManyToOne
      |    derived_by: ['Thing.big = TRUE']
      |ontology_mappings:
      |- name: things_mapping
      |""".stripMargin

  /** A subclass, a key, an enumeration, a datatype restriction, cardinalities, and a property
    * without a domain.
    */
  private val libraryOwl =
    """PREFIX owl: <http://www.w3.org/2002/07/owl#>
      |PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#>
      |PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
      |PREFIX xsd: <http://www.w3.org/2001/XMLSchema#>
      |PREFIX lib: <https://example.org/library/>
      |
      |<https://example.org/library> a owl:Ontology ;
      |  rdfs:label "Library" .
      |
      |lib:Agent a owl:Class ;
      |  rdfs:comment "Someone who can write a book." .
      |lib:Person a owl:Class ;
      |  rdfs:subClassOf lib:Agent .
      |lib:Book a owl:Class ;
      |  rdfs:subClassOf [
      |    a owl:Restriction ; owl:onProperty lib:isbn ; owl:minCardinality "1"^^xsd:nonNegativeInteger
      |  ] , [
      |    a owl:Restriction ; owl:onProperty lib:author ; owl:maxCardinality "1"^^xsd:nonNegativeInteger
      |  ] ;
      |  owl:hasKey ( lib:isbn ) .
      |
      |lib:Format a owl:Class ;
      |  owl:equivalentClass [ a owl:Class ; owl:oneOf ( lib:Hardcover lib:Paperback ) ] .
      |lib:Hardcover a owl:NamedIndividual , lib:Format .
      |lib:Paperback a owl:NamedIndividual , lib:Format .
      |
      |lib:isbn a owl:DatatypeProperty , owl:FunctionalProperty ;
      |  rdfs:label "has ISBN" ;
      |  rdfs:comment "The ISBN of the book." ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range xsd:string .
      |lib:author a owl:ObjectProperty ;
      |  rdfs:label "is written by" ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range lib:Agent .
      |lib:pages a owl:DatatypeProperty , owl:FunctionalProperty ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range [ a rdfs:Datatype ; owl:onDatatype xsd:integer ;
      |               owl:withRestrictions ( [ xsd:minInclusive 1 ] ) ] .
      |lib:format a owl:ObjectProperty , owl:FunctionalProperty ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range lib:Format .
      |lib:related a owl:ObjectProperty .
      |""".stripMargin

  /** A property whose values must match a regular expression. */
  private val shelfMarkOwl =
    """
      |lib:shelfMark a owl:DatatypeProperty ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range [ a rdfs:Datatype ; owl:onDatatype xsd:string ;
      |               owl:withRestrictions ( [ xsd:pattern "[A-Z]+[0-9]+" ] ) ] .
      |""".stripMargin

  /** Classes with a subclass, and properties with a datatype, a class, rdfs:Literal and no domain
    * at all as their range.
    */
  private val libraryRdfs =
    """PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#>
      |PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>
      |PREFIX xsd: <http://www.w3.org/2001/XMLSchema#>
      |PREFIX lib: <https://example.org/library/>
      |
      |lib:Agent a rdfs:Class ;
      |  rdfs:comment "Someone who can write a book." .
      |lib:Person a rdfs:Class ;
      |  rdfs:subClassOf lib:Agent .
      |lib:Book a rdfs:Class .
      |
      |lib:title a rdf:Property ;
      |  rdfs:label "has title" ;
      |  rdfs:comment "The title of the book." ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range xsd:string .
      |lib:author a rdf:Property ;
      |  rdfs:label "is written by" ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range lib:Agent .
      |lib:pages a rdf:Property ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range xsd:integer .
      |lib:note a rdf:Property ;
      |  rdfs:domain lib:Book ;
      |  rdfs:range rdfs:Literal .
      |lib:related a rdf:Property .
      |""".stripMargin

  /** The same ontology as [[booksLinkml]]. */
  private val booksOssie =
    """version: 0.3.0.dev0
      |name: Books
      |description: A tiny ontology of books and the people who wrote them.
      |prefixes:
      |  ex: https://example.org/books/
      |  xsd: http://www.w3.org/2001/XMLSchema#
      |ontology:
      |- concept: Author
      |  type: EntityType
      |  iri: ex:Author
      |  description: A person who wrote a book.
      |  identify_by:
      |  - name
      |  requires:
      |  - Author.name
      |  relationships:
      |  - name: name
      |    iri: ex:name
      |    roles:
      |    - concept: String
      |    verbalizes:
      |    - '{Author} is identified by {String}'
      |    multiplicity: OneToOne
      |- concept: Book
      |  type: EntityType
      |  iri: ex:Book
      |  identify_by:
      |  - isbn
      |  requires:
      |  - Book.isbn
      |  relationships:
      |  - name: isbn
      |    iri: ex:isbn
      |    roles:
      |    - concept: Isbn
      |    verbalizes:
      |    - '{Book} is identified by {Isbn}'
      |    multiplicity: OneToOne
      |  - name: pages
      |    iri: ex:pages
      |    roles:
      |    - concept: NrPages
      |    verbalizes:
      |    - '{Book} has pages- {NrPages}'
      |    multiplicity: ManyToOne
      |  - name: writtenBy
      |    iri: ex:written_by
      |    roles:
      |    - concept: Author
      |    verbalizes:
      |    - '{Book} is written by {Author}'
      |- concept: Isbn
      |  type: ValueType
      |  iri: xsd:string
      |  description: The identifier of a book.
      |  extends:
      |  - String
      |- concept: NrPages
      |  type: ValueType
      |  iri: xsd:integer
      |  extends:
      |  - Integer
      |  requires:
      |  - NrPages >= 1
      |""".stripMargin

  private val booksLinkml =
    """id: https://example.org/books
      |name: Books
      |description: A tiny ontology of books and the people who wrote them.
      |prefixes:
      |  linkml: https://w3id.org/linkml/
      |  ex: https://example.org/books/
      |  xsd: http://www.w3.org/2001/XMLSchema#
      |imports:
      |- linkml:types
      |default_range: string
      |classes:
      |  Author:
      |    class_uri: ex:Author
      |    description: A person who wrote a book.
      |    rank: 1
      |    attributes:
      |      name:
      |        slot_uri: ex:name
      |        domain: Author
      |        title: is identified by
      |        identifier: true
      |        required: true
      |        rank: 1
      |        range: string
      |  Book:
      |    class_uri: ex:Book
      |    rank: 2
      |    attributes:
      |      isbn:
      |        slot_uri: ex:isbn
      |        domain: Book
      |        title: is identified by
      |        identifier: true
      |        required: true
      |        rank: 1
      |        range: Isbn
      |      pages:
      |        slot_uri: ex:pages
      |        domain: Book
      |        title: has pages-
      |        rank: 2
      |        range: NrPages
      |      written_by:
      |        slot_uri: ex:written_by
      |        domain: Book
      |        title: is written by
      |        alias: writtenBy
      |        multivalued: true
      |        rank: 3
      |        range: Author
      |types:
      |  Isbn:
      |    uri: xsd:string
      |    description: The identifier of a book.
      |    typeof: string
      |    rank: 1
      |  NrPages:
      |    uri: xsd:integer
      |    typeof: integer
      |    rank: 2
      |    minimum_value: 1
      |""".stripMargin

  private lazy val peopleSchema = fromOssie(peopleOssie, "https://example.org/people")

  private def stream(text: String) = ByteArrayInputStream(text.getBytes(UTF_8))

  private def load(yaml: String): SchemaView =
    SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(yaml))

  private def loaded[O <: SchemaOutputOptions](
      importer: SchemaImporter[O],
      schema: SchemaDefinition,
      options: O,
  ): SchemaView =
    importer.load(schema, options).fold(e => throw AssertionError(e.mkString("\n")), identity)

  /** The schema of an Ossie ontology, as `load_ossie` of the Python bindings gives it. */
  private def fromOssie(ontology: String, schemaId: String = null): SchemaView = {
    val options = OssieImporterOptions(schemaId = Option(schemaId))
    val importer = OssieImporter()
    loaded(importer, importer.importWithWarnings(stream(ontology), options).schema, options)
  }

  private def owlOptions(name: Option[String]) =
    OwlImporterOptions(config = name.map(n => OwlImportConfig(name = Some(n))))

  /** An OWL or RDFS ontology as Ossie, as the converters make it: through `load_owl`, then `ossie`
    * with the elements of the schema only.
    */
  private def fromOwl(
      document: String,
      name: Option[String] = None,
      language: String = "en",
  ): OssieOntology = {
    val options = owlOptions(name)
    val importer = OwlImporter()
    val schema =
      loaded(importer, importer.importWithWarnings(stream(document), options).schema, options)
    OssieGenerator(using schema).generate(
      OssieGeneratorOptions(pruningMode = PruningMode.Schema, metadataLanguage = language),
    )
  }

  private def warningsOf(document: String): Seq[String] =
    OwlImporter().importWithWarnings(stream(document), owlOptions(None)).warnings

  private def decode(document: String): OssieOntology =
    OssieOntology.codec.decode(parseYaml(document).toOption.get)

  private def concept(o: OssieOntology, name: String): Concept =
    o.ontology.find(_.concept.verbatim == name).getOrElse(
      throw AssertionError(s"no concept '$name' in ${o.ontology.map(_.concept.verbatim)}"),
    )

  private def relationships(o: OssieOntology, name: String): Map[String, Relationship] =
    concept(o, name).relationships.map(r => r.name.verbatim -> r).toMap

  private def parse(turtle: String): Model = Rio.parse(StringReader(turtle), "", RDFFormat.TURTLE)

  private def nTriples(turtle: String): String = {
    val out = java.io.StringWriter()
    Rio.write(parse(turtle), out, RDFFormat.NTRIPLES)
    out.toString
  }

  private def iri(s: String): IRI = org.eclipse.rdf4j.model.util.Values.iri(s)
  private def flight(name: String): IRI = iri(s"https://example.org/flights/$name")
  private def person(name: String): IRI = iri(s"https://example.org/people/$name")

  private def objectOf(model: Model, subject: Value, predicate: IRI): Option[Value] =
    Models.`object`(model.filter(subject.asInstanceOf[Resource], predicate, null)).toScala

  private def int(v: Value): Int = v.asInstanceOf[Literal].intValue

  private def list(model: Model, head: Value): Seq[Value] =
    RDFCollections.asValues(model, head.asInstanceOf[Resource], java.util.ArrayList[Value]())
      .asScala.toSeq

  /** The restrictions [[cls]] puts on [[property]], by kind. Counts are numbers. */
  private def restrictions(model: Model, cls: IRI, property: IRI): Map[IRI, Any] =
    model.filter(cls, RDFS.SUBCLASSOF, null).objects().asScala.toSeq
      .filter(r => objectOf(model, r, OWL.ONPROPERTY).contains(property))
      .flatMap(r => model.filter(r.asInstanceOf[Resource], null, null).asScala)
      .filterNot(t => t.getPredicate == RDF.TYPE || t.getPredicate == OWL.ONPROPERTY)
      .map(t =>
        t.getPredicate -> (t.getObject match {
          case l: Literal => l.intValue
          case other => other
        }),
      )
      .toMap

  private def propertyShape(shapes: Model, nodeShape: IRI, path: IRI): Value = {
    val matching = shapes.filter(nodeShape, SHACL.PROPERTY, null).objects().asScala
      .filter(p => objectOf(shapes, p, SHACL.PATH).contains(path)).toSeq
    assert(matching.size == 1, s"expected one property shape for $path on $nodeShape")
    matching.head
  }

  /** Ann, an employee, with [[extra]] triples. */
  private def ann(extra: String = "") =
    s"""PREFIX p: <https://example.org/people/>
       |PREFIX xsd: <http://www.w3.org/2001/XMLSchema#>
       |p:ann a p:Employee ;
       |  <https://example.org/people/Person.name> "Ann" ;
       |  <https://example.org/people/Employee.earns> "1000.0"^^xsd:decimal .
       |$extra
       |""".stripMargin

  private def conforms(shapes: String, data: String): Boolean =
    ShaclValidator.builder().withShapes(shapes, RDFFormat.TURTLE).build()
      .validate(data, RDFFormat.TURTLE).conforms()
}
