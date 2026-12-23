package eu.neverblink.linkml.generator.integration

import eu.neverblink.linkml.generator.neo4j.{
  Neo4jOntology,
  Neo4jOntologyGenerator,
  Neo4jOntologyImporter,
  RelationshipEnd,
}
import eu.neverblink.linkml.generator.options.Neo4jOntologyGeneratorOptions
import eu.neverblink.linkml.generator.ossie.{OssieCases, OssieGenerator, OssieImporter}
import eu.neverblink.linkml.generator.owl.{Axiom, ClassExpr, EntityKind, OwlGenerator, PropertyRef}
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.rdf.{CollectingRdfSink, Iri, Rdfs, Triple}
import eu.neverblink.linkml.runtime.FullIri
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

/** Tests that import a schema with one converter and generate from it with another. */
class ConversionChainSpec extends AnyWordSpec, Matchers {

  private def importOssie(ontology: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        OssieImporter().serialize(ByteArrayInputStream(ontology.getBytes(UTF_8))),
      ),
    )

  /** Person and Car with a `name` each, both with `iri` or neither. */
  private def personAndCar(iri: String): String =
    s"""version: 0.3.0.dev0
       |name: names
       |ontology:
       |  - concept: Person
       |    type: EntityType
       |    relationships:
       |      - name: name$iri
       |        roles: [{concept: String}]
       |        multiplicity: ManyToOne
       |        verbalizes: ['{Person} has name {String}']
       |  - concept: Car
       |    type: EntityType
       |    relationships:
       |      - name: name$iri
       |        roles: [{concept: String}]
       |        multiplicity: ManyToOne
       |        verbalizes: ['{Car} has name {String}']
       |""".stripMargin

  private val ns = "https://example.org/names/"

  private def domainsInRdfs(ontology: String): Set[(String, String)] = {
    val sink = CollectingRdfSink()
    RdfsGenerator(using importOssie(ontology)).generate(sink)
    sink.triples.collect { case Triple(Iri(p), Rdfs.domain, Iri(c)) => p -> c }.toSet
  }

  private def domainsInOwl(ontology: String): Set[Axiom] =
    OwlGenerator(using importOssie(ontology)).ontology().axioms.collect { case d: Axiom.Domain =>
      d
    }.toSet

  "Ossie -> LinkML -> RDFS" should {
    "keep same-named relationships of two concepts apart, each with its concept as domain" in {
      domainsInRdfs(personAndCar("")) shouldBe
        Set(s"${ns}Person.name" -> s"${ns}Person", s"${ns}Car.name" -> s"${ns}Car")
    }

    "give a relationship iri that unrelated concepts share no domain" in {
      domainsInRdfs(personAndCar(s"\n        iri: ${ns}name")) shouldBe empty
    }
  }

  "Ossie -> LinkML -> OWL" should {
    "make each concept the domain of its relationships" in {
      domainsInOwl(personAndCar("")) shouldBe Set(
        Axiom.Domain(FullIri(s"${ns}Person.name"), ClassExpr.Named(FullIri(s"${ns}Person"))),
        Axiom.Domain(FullIri(s"${ns}Car.name"), ClassExpr.Named(FullIri(s"${ns}Car"))),
      )
    }

    "make the union of the concepts the domain of a relationship iri they share" in {
      domainsInOwl(personAndCar(s"\n        iri: ${ns}name")) shouldBe Set(
        Axiom.Domain(
          FullIri(s"${ns}name"),
          ClassExpr.UnionOf(
            Seq(ClassExpr.Named(FullIri(s"${ns}Person")), ClassExpr.Named(FullIri(s"${ns}Car"))),
          ),
        ),
      )
    }

    "keep a literal identifier as a required property" in {
      val axioms = OwlGenerator(using importOssie(OssieCases.nonStandardLibrary)).ontology().axioms
      inline val isbn = "https://example.org/books/isbn"
      axioms should contain allOf (
        Axiom.Declaration(EntityKind.DataProperty, isbn),
        Axiom.SubClassOf(
          ClassExpr.Named("https://example.org/books/Book"),
          ClassExpr.Cardinality(ClassExpr.Bound.Exact, 1, PropertyRef(isbn)),
        ),
      )
    }
  }

  private def neo4jOf(sv: SchemaView): Neo4jOntology = Neo4jOntologyGenerator(using
    sv,
  ).generate().model

  private def importNeo4j(model: String): SchemaView = {
    val importer = Neo4jOntologyImporter()
    SchemaIssues.orThrow(importer.load(importer.importSchemaFromString(model)))
  }

  private def ossieOf(sv: SchemaView): String = OssieGenerator(using sv).serialize()

  /** An Ossie ontology with relationships with one and two entity roles. */
  private val people =
    """version: 0.3.0.dev0
      |name: people
      |ontology:
      |  - concept: Person
      |    type: EntityType
      |    relationships:
      |      - name: name
      |        roles: [{concept: String}]
      |        multiplicity: ManyToOne
      |        verbalizes: ['{Person} is called {String}']
      |      - name: knows
      |        roles: [{concept: Person, name: other}, {concept: Date}]
      |        verbalizes: ['{Person} knows {Person:other} since {Date}']
      |      - name: nominated
      |        roles: [{concept: Movie}, {concept: Award}]
      |        verbalizes: ['{Person} is nominated for {Movie} and {Award}']
      |  - concept: Movie
      |    type: EntityType
      |  - concept: Award
      |    type: EntityType
      |""".stripMargin

  "Ossie -> LinkML -> Neo4j" should {
    lazy val model = neo4jOf(importOssie(people))

    "make a relationship with one entity role an edge with properties" in {
      val knows = model.relationships("knows")
      knows.relationshipType.verbatim shouldBe "KNOWS"
      (knows.from, knows.to) shouldBe
        (RelationshipEnd(node = Some("person")), RelationshipEnd(node = Some("person")))
      knows.properties.keySet shouldBe Set("date")
    }

    "make a relationship with two entity roles a node" in {
      model.nodes.keySet should contain("person-nominated")
    }

    "keep a short verbalization through Neo4j" in {
      val back = importOssie(
        ossieOf(
          importNeo4j(
            Neo4jOntologyGenerator(using importOssie(people))
              .serialize(Neo4jOntologyGeneratorOptions()),
          ),
        ),
      )
      back.classes("Person").attributeViews("name").slotView.slot.title.map(_.plain) shouldBe
        Some("is called")
      ossieOf(back) should include("{Person} is called {String}")
    }
  }

  "Neo4j -> LinkML -> Ossie -> LinkML -> Neo4j" should {
    "keep an edge with properties" in {
      val movies =
        """schema: https://neo4j.com/docs/ontology-graph-spec/3.0.0/schema.json
          |version: "1"
          |id: movies
          |nodes:
          |  person:
          |    label: Person
          |  movie:
          |    label: Movie
          |relationships:
          |  acted-in:
          |    type: ACTED_IN
          |    from:
          |      node: person
          |    to:
          |      node: movie
          |    properties:
          |      role:
          |        type: STRING
          |""".stripMargin
      val ossie = ossieOf(importNeo4j(movies))
      ossie should include("{Person} acted in {Movie} and {String:role}")
      val back = neo4jOf(importOssie(ossie))
      back.nodes.keySet shouldBe Set("person", "movie")
      val actedIn = back.relationships("acted-in")
      actedIn.relationshipType.verbatim shouldBe "ACTED_IN"
      (actedIn.from.node, actedIn.to.node) shouldBe (Some("person"), Some("movie"))
      actedIn.properties.keySet shouldBe Set("role")
    }
  }
}
