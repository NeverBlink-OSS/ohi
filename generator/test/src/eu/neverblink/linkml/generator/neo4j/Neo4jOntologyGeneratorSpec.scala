package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.options.{
  JsonOutputFormat,
  Neo4jOntologyGeneratorOptions,
  Neo4jSpecVersion,
}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class Neo4jOntologyGeneratorSpec extends AnyWordSpec, Matchers {
  import Neo4jOntologyGeneratorSpec.*

  "nodes" should {
    "be the concrete classes, labelled with their name and their ancestors' names" in {
      val m = modelOf("""
        |  Agent:
        |    abstract: true
        |  Person:
        |    is_a: Agent
        |  Actor:
        |    is_a: Person
        |""")
      m.nodes.keySet shouldBe Set("person", "actor")
      m.nodes("person").label shouldBe None
      m.nodes("actor").labels shouldBe Some(
        Labels(Some(Label("Actor")), implied = Seq(Label("Person"), Label("Agent"))),
      )
    }

    "keep a class without a node in the model's custom data" in {
      val custom = LinkmlCustom.read[ModelCustom](
        modelOf("""
          |  Agent:
          |    abstract: true
          |    description: Someone.
          |  Person:
          |    is_a: Agent
          |""").extensions.flatMap(_.custom),
      ).get
      custom.classes("Agent") shouldBe ClassCustom(
        isAbstract = true,
        description = Some("Someone."),
      )
    }
  }

  "properties" should {
    lazy val person = modelOf("""
      |  Person:
      |    unique_keys:
      |      email_key:
      |        unique_key_slots: [email]
      |      name_key:
      |        unique_key_slots: [first, last]
      |    attributes:
      |      id:
      |        identifier: true
      |      first:
      |        required: true
      |      last:
      |      email:
      |        pattern: "^.+@.+$"
      |      born:
      |        range: datetime
      |      height:
      |        range: decimal
      |        minimum_value: 0
      |      nicknames:
      |        multivalued: true
      |      status:
      |        range: Status
      |""").nodes("person")

    "be the slots with a type or an enum as their range" in {
      person.properties.keySet shouldBe
        Set("id", "first", "last", "email", "born", "height", "nicknames", "status")
    }

    "write the shorthand for an identifier, a required slot and a unique key of one slot" in {
      person.properties("id").key shouldBe Some(true)
      person.properties("first").mustExist shouldBe Some(true)
      person.properties("email").unique shouldBe Some(true)
    }

    "write a unique key of several slots as a constraint" in {
      person.constraints shouldBe Map(
        "name_key" -> Constraint(ConstraintType.UNIQUE, Seq("first", "last")),
      )
    }

    "map the type of the range, and a list of it for a multivalued slot" in {
      person.properties.view.mapValues(_.propertyType.get).toMap.removedAll(Seq("id")) shouldBe Map(
        "first" -> "STRING",
        "last" -> "STRING",
        "email" -> "STRING",
        "born" -> "ZONED DATETIME",
        "height" -> "FLOAT",
        "nicknames" -> "LIST<STRING>",
        "status" -> "STRING",
      )
    }

    "list the values of an enum" in {
      person.properties("status").oneOf shouldBe Seq("ACTIVE", "RETIRED")
    }

    "put the other slot fields in custom data" in {
      def custom(p: String) = LinkmlCustom.readFrom[PropertyCustom](person.properties(p).extensions)
      custom("height") shouldBe Some(
        PropertyCustom(range = Some("decimal"), minimumValue = Some("0")),
      )
      custom("status") shouldBe Some(PropertyCustom(range = Some("Status")))
      custom("first") shouldBe None
    }

    "write a pattern" in {
      person.properties("email").pattern shouldBe Some("^.+@.+$")
    }
  }

  "relationships" should {
    "be made from a slot with a class as its range, with the counts of the slot" in {
      val m = modelOf("""
        |  Person:
        |    attributes:
        |      directed:
        |        range: Movie
        |        multivalued: true
        |        required: true
        |  Movie:
        |    attributes:
        |      id:
        |        identifier: true
        |""")
      m.relationships("directed") shouldBe m.relationships("directed").copy(
        relationshipType = RelType("DIRECTED"),
        from = RelationshipEnd(node = Some("person"), minCount = Some(1)),
        to = RelationshipEnd(node = Some("movie")),
      )
    }

    "be made once for a slot and its inverse, with the counts of both" in {
      val m = modelOf(
        """
        |  Person:
        |    slots: [directed]
        |  Movie:
        |    attributes:
        |      id:
        |        identifier: true
        |    slots: [directors]
        |""",
        slots = """
        |  directed:
        |    range: Movie
        |    multivalued: true
        |    inverse: directors
        |  directors:
        |    range: Person
        |    multivalued: true
        |    required: true
        |    inverse: directed
        |""",
      )
      m.relationships.values.map(r => (r.relationshipType, r.from, r.to)) shouldBe Seq(
        (
          "DIRECTORS",
          RelationshipEnd(node = Some("movie"), minCount = Some(1)),
          RelationshipEnd(node = Some("person")),
        ),
      )
    }

    "be one for each class of an any_of" in {
      val m = modelOf("""
        |  Person:
        |    attributes:
        |      works_for:
        |        any_of:
        |          - range: Company
        |          - range: Studio
        |  Company:
        |  Studio:
        |""")
      m.relationships.values.map(r => (r.relationshipType, r.to.node)).toSeq shouldBe
        Seq("WORKS_FOR" -> Some("company"), "WORKS_FOR" -> Some("studio"))
    }

    "go to the label of an abstract class" in {
      modelOf("""
        |  Tag:
        |    abstract: true
        |  Post:
        |    attributes:
        |      tags:
        |        range: Tag
        |        multivalued: true
        |""").relationships("tags").to shouldBe RelationshipEnd(label = Some(Label("Tag")))
    }
  }

  "classes with represents_relationship" should {
    lazy val movies = modelOf(movieClasses)

    "become a relationship with properties between the subject and the object" in {
      val actedIn = movies.relationships("acted-in")
      actedIn.relationshipType.verbatim shouldBe "ACTED_IN"
      actedIn.from shouldBe RelationshipEnd(node = Some("person"))
      actedIn.to shouldBe RelationshipEnd(node = Some("movie"))
      actedIn.properties("roles").propertyType shouldBe Some("LIST<STRING>")
      LinkmlCustom.readFrom[RelationshipCustom](actedIn.extensions) shouldBe Some(
        RelationshipCustom(
          className = Some("ActedIn"),
          subject = Some("actor"),
          obj = Some("film"),
          required = Seq("actor", "film"),
        ),
      )
    }

    "start at the class with the slot that inlines it, with the slot name as type" in {
      val review = movies.relationships("reviews")
      review.relationshipType.verbatim shouldBe "REVIEWS"
      review.from shouldBe RelationshipEnd(node = Some("person"))
      review.to shouldBe RelationshipEnd(node = Some("movie"))
      review.properties.keySet shouldBe Set("rating")
    }

    "be one relationship type for each value of an enum predicate" in {
      movies.relationships.values.filter(_.from.node.contains("person"))
        .map(_.relationshipType.verbatim).toSet should contain allOf ("WROTE", "PRODUCED")
    }

    "go both ways between the classes of a NODE slot" in {
      val friendship = movies.relationships("friendship")
      (friendship.from.node, friendship.to.node) shouldBe (Some("person"), Some("person"))
    }

    "stay a node with more than two ends, linked from its subject" in {
      movies.nodes.keySet should contain("nomination")
      movies.relationships("nominee").from shouldBe RelationshipEnd(node = Some("person"))
      movies.relationships("nominee").to shouldBe
        RelationshipEnd(node = Some("nomination"), maxCount = Some(1))
      movies.relationships("award").from.node shouldBe Some("nomination")
    }

    "stay a node when a slot refers to one" in {
      modelOf("""
        |  Person:
        |    attributes:
        |      id:
        |        identifier: true
        |  ActedIn:
        |    represents_relationship: true
        |    attributes:
        |      id:
        |        identifier: true
        |      actor:
        |        range: Person
        |        relational_role: SUBJECT
        |      film:
        |        range: Person
        |        relational_role: OBJECT
        |  Source:
        |    attributes:
        |      supports:
        |        range: ActedIn
        |""").nodes.keySet should contain("acted-in")
    }
  }

  "warnings" should {
    "list a slot that holds relationships with ends of their own" in {
      val warnings = documentOf(movieClasses + """
        |  Database:
        |    attributes:
        |      acted_in:
        |        range: ActedIn
        |        multivalued: true
        |        inlined_as_list: true
        |""").warnings
      warnings.map(w => (w.kind, w.places)) shouldBe Seq(
        "Range is a relationship class with a subject or node slots, the slot is left out" ->
          Seq("Database.acted_in"),
      )
    }

    "come with the same document as serialize" in {
      given SchemaView = schemaOf(movieClasses)
      val generator = Neo4jOntologyGenerator()
      generator.serializeWithWarnings(Neo4jOntologyGeneratorOptions()).document shouldBe
        generator.serialize(Neo4jOntologyGeneratorOptions())
    }
  }

  "the output" should {
    "be JSON when asked" in {
      given SchemaView = schemaOf(movieClasses)
      Neo4jOntologyGenerator().serialize(
        Neo4jOntologyGeneratorOptions(format = JsonOutputFormat.Json),
      )
        .trim should startWith("{")
    }

    "start with the version of the specification" in {
      given SchemaView = schemaOf(movieClasses)
      Neo4jOntologyGenerator().serialize(Neo4jOntologyGeneratorOptions()) should startWith(
        "schema: https://neo4j.com/docs/ontology-graph-spec/3.0.0/schema.json",
      )
      Neo4jOntologyGenerator().serialize(
        Neo4jOntologyGeneratorOptions(specVersion = Neo4jSpecVersion.V1_1_0),
      ) should startWith("schema: https://neo4j.com/docs/ontology-graph-spec/1.1.0/schema.json")
    }
  }

  "a slot with an alias" should {
    val classes = """
      |  Person:
      |    attributes:
      |      first_name:
      |        alias: firstName
      |      last_name:
      |        alias: lastName
      |    unique_keys:
      |      full_name:
      |        unique_key_slots: [first_name, last_name]
      |"""
    def person(version: Neo4jSpecVersion) =
      Neo4jOntologyGenerator(using schemaOf(classes)).generate(version).model.nodes("person")
    def custom(p: Property) = LinkmlCustom.readFrom[PropertyCustom](p.extensions)

    "have the slot name as its key in OGS 1.1.0, and the alias as its name" in {
      val properties = person(Neo4jSpecVersion.V1_1_0).properties
      properties.keySet shouldBe Set("first_name", "last_name")
      properties("first_name").name shouldBe Some("firstName")
      custom(properties("first_name")) shouldBe Some(PropertyCustom(slot = Some("first_name")))
    }

    "have the alias as its key in OGS 3.0.0, and the slot name in custom data" in {
      val node = person(Neo4jSpecVersion.V3_0_0)
      node.properties.keySet shouldBe Set("firstName", "lastName")
      node.properties("firstName").name shouldBe None
      custom(node.properties("firstName")) shouldBe Some(PropertyCustom(slot = Some("first_name")))
      node.constraints shouldBe Map(
        "full_name" -> Constraint(ConstraintType.UNIQUE, Seq("firstName", "lastName")),
      )
    }

    "keep its name in OGS 3.0.0 when the alias is the name of another slot" in {
      val document = Neo4jOntologyGenerator(using schemaOf("""
        |  Person:
        |    attributes:
        |      name:
        |      full_name:
        |        alias: name
        |""")).generate(Neo4jSpecVersion.V3_0_0)
      document.model.nodes("person").properties.keySet shouldBe Set("name", "full_name")
      document.warnings.flatMap(_.places) shouldBe Seq("Person.full_name")
    }
  }

  "a multivalued slot of any type" should {
    val classes = """
      |  Thing:
      |    attributes:
      |      values:
      |        range: Any
      |        multivalued: true
      |  Any:
      |    class_uri: linkml:Any
      |"""
    def values(version: Neo4jSpecVersion) =
      Neo4jOntologyGenerator(using schemaOf(classes)).generate(version).model.nodes("thing")
        .properties("values")

    "be LIST<ANY> in OGS 1.1.0 and ANY in OGS 3.0.0, with multivalued in custom data" in {
      values(Neo4jSpecVersion.V1_1_0).propertyType shouldBe Some("LIST<ANY>")
      values(Neo4jSpecVersion.V3_0_0).propertyType shouldBe Some("ANY")
      for version <- Seq(Neo4jSpecVersion.V1_1_0, Neo4jSpecVersion.V3_0_0) do
        LinkmlCustom.readFrom[PropertyCustom](values(version).extensions)
          .map(_.multivalued) shouldBe Some(true)
    }
  }

  "the OGS 1.1.0 and 3.0.0 output" should {
    "be imported as the same schema" in {
      val generator = Neo4jOntologyGenerator(using schemaOf(movieClasses + """
        |  Thing:
        |    attributes:
        |      first_name:
        |        alias: firstName
        |      values:
        |        range: Any
        |        multivalued: true
        |  Any:
        |    class_uri: linkml:Any
        |"""))
      def imported(version: Neo4jSpecVersion) = Neo4jOntologyImporter().serializeFromString(
        generator.serialize(Neo4jOntologyGeneratorOptions(specVersion = version)),
      )
      imported(Neo4jSpecVersion.V3_0_0) shouldBe imported(Neo4jSpecVersion.V1_1_0)
      imported(Neo4jSpecVersion.V3_0_0) should include("alias: firstName")
    }
  }
}

object Neo4jOntologyGeneratorSpec {

  /** One relationship class of each shape, between people and movies. */
  val movieClasses: String = """
    |  Person:
    |    attributes:
    |      id:
    |        identifier: true
    |      reviews:
    |        range: Review
    |        multivalued: true
    |        inlined_as_list: true
    |  Movie:
    |    attributes:
    |      id:
    |        identifier: true
    |  Award:
    |    attributes:
    |      id:
    |        identifier: true
    |  ActedIn:
    |    represents_relationship: true
    |    attributes:
    |      actor:
    |        range: Person
    |        relational_role: SUBJECT
    |        required: true
    |      film:
    |        range: Movie
    |        relational_role: OBJECT
    |        required: true
    |      roles:
    |        multivalued: true
    |  Review:
    |    represents_relationship: true
    |    attributes:
    |      movie:
    |        range: Movie
    |        relational_role: OBJECT
    |      rating:
    |        range: integer
    |  Credit:
    |    represents_relationship: true
    |    attributes:
    |      person:
    |        range: Person
    |        relational_role: SUBJECT
    |      credit_type:
    |        range: CreditType
    |        relational_role: PREDICATE
    |      movie:
    |        range: Movie
    |        relational_role: OBJECT
    |  Friendship:
    |    represents_relationship: true
    |    attributes:
    |      friends:
    |        range: Person
    |        multivalued: true
    |        exact_cardinality: 2
    |        relational_role: NODE
    |  Nomination:
    |    represents_relationship: true
    |    attributes:
    |      nominee:
    |        range: Person
    |        relational_role: SUBJECT
    |      film:
    |        range: Movie
    |        relational_role: OBJECT
    |      award:
    |        range: Award
    |        relational_role: OTHER_ROLE
    |""".stripMargin

  def schemaOf(classes: String, slots: String = "", enums: String = ""): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/movies/
           |name: movies
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |  ex: https://example.org/movies/
           |default_prefix: ex
           |default_range: string
           |imports:
           |  - linkml:types
           |enums:
           |  Status:
           |    permissible_values:
           |      ACTIVE:
           |      RETIRED:
           |  CreditType:
           |    permissible_values:
           |      WROTE:
           |      PRODUCED:
           |${enums.stripMargin.stripPrefix("\n")}
           |classes:
           |${classes.stripMargin.stripPrefix("\n")}
           |slots:
           |  placeholder:
           |${slots.stripMargin.stripPrefix("\n")}
           |""".stripMargin,
      ),
    )

  def documentOf(classes: String, slots: String = ""): Neo4jOntologyDocument =
    Neo4jOntologyGenerator(using schemaOf(classes, slots)).generate()

  def modelOf(classes: String, slots: String = ""): Neo4jOntology = documentOf(classes, slots).model
}
