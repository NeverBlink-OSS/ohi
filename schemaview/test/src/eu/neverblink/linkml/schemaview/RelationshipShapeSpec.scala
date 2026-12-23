package eu.neverblink.linkml.schemaview

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class RelationshipShapeSpec extends AnyWordSpec, Matchers {
  private def load(classes: String, slots: String = ""): SchemaView = SchemaIssues.orThrow(
    SchemaView.loadSchemaViewFromString(
      s"""id: https://example.org/rel/
         |name: rel
         |prefixes:
         |  ex: https://example.org/rel/
         |  linkml: https://w3id.org/linkml/
         |  rdf: http://www.w3.org/1999/02/22-rdf-syntax-ns#
         |imports:
         |  - linkml:types
         |default_prefix: ex
         |default_range: string
         |classes:
         |  Person:
         |    attributes:
         |      id:
         |        identifier: true
         |  Movie:
         |    attributes:
         |      id:
         |        identifier: true
         |$classes
         |slots:
         |  placeholder:
         |$slots
         |""".stripMargin,
    ),
  )

  private def shape(sv: SchemaView, name: String = "ActedIn"): RelationshipShape =
    sv.classes(ClassName(name)).relationshipShape.get

  private def names(avs: Iterable[AttributeView]): Seq[String] = avs.map(_.slotView.name).toSeq

  "RelationshipShape" should {
    "take roles from relational_role" in {
      val s = shape(load("""  ActedIn:
          |    represents_relationship: true
          |    attributes:
          |      actor:
          |        range: Person
          |        relational_role: SUBJECT
          |      film:
          |        range: Movie
          |        relational_role: OBJECT
          |      roles:
          |        multivalued: true
          |""".stripMargin))
      names(s.subject) shouldBe Seq("actor")
      names(s.obj) shouldBe Seq("film")
      names(s.properties) shouldBe Seq("roles")
      s.isBinary shouldBe true
      s.isSymmetric shouldBe false
    }

    "fall back to the slot URI, then to the slot name" in {
      val s = shape(load("""  ActedIn:
          |    represents_relationship: true
          |    attributes:
          |      object:
          |        range: Person
          |        slot_uri: rdf:subject
          |      film:
          |        range: Movie
          |        slot_uri: rdf:object
          |      predicate:
          |""".stripMargin))
      names(s.subject) shouldBe Seq("object")
      names(s.obj) shouldBe Seq("film")
      names(s.predicate) shouldBe Seq("predicate")
      s.properties shouldBe empty
    }

    "let relational_role win over the name" in {
      val s = shape(load("""  ActedIn:
          |    represents_relationship: true
          |    attributes:
          |      subject:
          |        range: Movie
          |        relational_role: OBJECT
          |      actor:
          |        range: Person
          |""".stripMargin))
      s.subject shouldBe None
      names(s.obj) shouldBe Seq("subject")
      names(s.properties) shouldBe Seq("actor")
    }

    "count a second subject as another role" in {
      val s = shape(load("""  ActedIn:
          |    represents_relationship: true
          |    attributes:
          |      a:
          |        range: Person
          |        relational_role: SUBJECT
          |      b:
          |        range: Person
          |        relational_role: SUBJECT
          |      film:
          |        range: Movie
          |        relational_role: OBJECT
          |""".stripMargin))
      names(s.subject) shouldBe Seq("a")
      names(s.others) shouldBe Seq("b")
      s.isBinary shouldBe false
    }

    "inherit represents_relationship and roles from a parent and slot_usage" in {
      val sv = load(
        """  Relationship:
          |    abstract: true
          |    represents_relationship: true
          |    slots: [source, target]
          |  ActedIn:
          |    is_a: Relationship
          |    slot_usage:
          |      source:
          |        range: Person
          |      target:
          |        range: Movie
          |        relational_role: OBJECT
          |""".stripMargin,
        """  source:
          |    relational_role: SUBJECT
          |  target:
          |""".stripMargin,
      )
      sv.classes("ActedIn").representsRelationship shouldBe true
      val s = shape(sv)
      names(s.subject) shouldBe Seq("source")
      names(s.obj) shouldBe Seq("target")
      sv.classes("ActedIn").isEdge shouldBe true
    }

    "make a NODE slot with two values a symmetric binary relationship" in {
      val s = shape(
        load("""  Friendship:
            |    represents_relationship: true
            |    attributes:
            |      friends:
            |        range: Person
            |        multivalued: true
            |        exact_cardinality: 2
            |        relational_role: NODE
            |      since:
            |        range: date
            |""".stripMargin),
        "Friendship",
      )
      names(s.nodes) shouldBe Seq("friends")
      s.isSymmetric shouldBe true
      s.isBinary shouldBe true
    }

    "not make a relationship with an OTHER_ROLE slot an edge" in {
      val sv = load("""  Nomination:
          |    represents_relationship: true
          |    attributes:
          |      nominee:
          |        range: Person
          |        relational_role: SUBJECT
          |      film:
          |        range: Movie
          |        relational_role: OBJECT
          |      award:
          |        relational_role: OTHER_ROLE
          |""".stripMargin)
      names(shape(sv, "Nomination").others) shouldBe Seq("award")
      sv.classes("Nomination").isEdge shouldBe false
    }

    "take the class a relationship is inlined in as its subject" in {
      val sv = load("""  Review:
          |    represents_relationship: true
          |    attributes:
          |      movie:
          |        range: Movie
          |        relational_role: OBJECT
          |      rating:
          |        range: integer
          |  Critic:
          |    attributes:
          |      reviews:
          |        range: Review
          |        multivalued: true
          |        inlined_as_list: true
          |""".stripMargin)
      shape(sv, "Review").isBinary shouldBe true
      sv.classes("Review").isEdge shouldBe true
      names(sv.slotsWithRange("Review")) shouldBe Seq("reviews")
    }

    "keep a relationship that a slot refers to as a node" in {
      val sv = load("""  ActedIn:
          |    represents_relationship: true
          |    attributes:
          |      id:
          |        identifier: true
          |      actor:
          |        range: Person
          |        relational_role: SUBJECT
          |      film:
          |        range: Movie
          |        relational_role: OBJECT
          |  Source:
          |    attributes:
          |      supports:
          |        range: ActedIn
          |""".stripMargin)
      sv.referencedRelationships shouldBe Set("ActedIn")
      sv.classes("ActedIn").isEdge shouldBe false
    }

    "not count a container that inlines relationships as referring to them" in {
      val sv = load("""  ActedIn:
          |    represents_relationship: true
          |    attributes:
          |      actor:
          |        range: Person
          |        relational_role: SUBJECT
          |      film:
          |        range: Movie
          |        relational_role: OBJECT
          |  Container:
          |    tree_root: true
          |    attributes:
          |      acted_in:
          |        range: ActedIn
          |        multivalued: true
          |        inlined_as_list: true
          |""".stripMargin)
      sv.classes("ActedIn").isEdge shouldBe true
    }

    "give no shape to a class that doesn't represent a relationship" in {
      load("").classes("Person").relationshipShape shouldBe None
    }
  }
}
