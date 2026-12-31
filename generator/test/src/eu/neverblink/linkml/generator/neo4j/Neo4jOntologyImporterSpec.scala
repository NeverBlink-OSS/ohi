package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.options.{Neo4jOntologyGeneratorOptions, Neo4jSpecVersion}
import eu.neverblink.linkml.metamodel.{RelationalRoleEnum, SchemaDefinition}
import eu.neverblink.linkml.runtime.{Reference, SchemaConversionException}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

class Neo4jOntologyImporterSpec extends AnyWordSpec, Matchers {
  import Neo4jOntologyImporterSpec.*

  "the movies example of the specification" should {
    lazy val schema = importOf(movies)

    "give a class for each node, and the model's name and description" in {
      schema.name shouldBe "movies"
      schema.title.map(_.plain) shouldBe Some("Movies")
      schema.description.map(_.plain) shouldBe Some("People and the movies they act in.")
      schema.classes.keySet shouldBe Set("Person", "Movie", "ActedIn")
      schema.classes("Movie").aliases.map(_.plain) shouldBe Seq("Film")
    }

    "read must_exist as required and unique as a unique key" in {
      schema.classes("Person").attributes("name").required shouldBe true
      schema.classes("Movie").uniqueKeys("unique_movie_title").uniqueKeySlots shouldBe
        Seq(Reference("title"))
    }

    "read a relationship with properties as a class between its two ends" in {
      val actedIn = schema.classes("ActedIn")
      actedIn.representsRelationship shouldBe true
      actedIn.attributes.values.map(s => (s.name, s.range.map(_.value), s.relationalRole)) shouldBe
        Seq(
          ("person", Some("Person"), Some(RelationalRoleEnum.Subject)),
          ("movie", Some("Movie"), Some(RelationalRoleEnum.Object)),
          ("role", Some("string"), None),
        )
    }

    "give a schema that loads without problems" in {
      load(schema).validationProblems shouldBe empty
    }
  }

  "nodes" should {
    "get the most specific implied label as is_a and the rest as mixins" in {
      val schema = importOf(model("""
        |nodes:
        |  person:
        |    labels: {identifier: Person, implied: [Agent]}
        |  actor:
        |    labels: {identifier: Actor, implied: [Person, Agent, Named]}
        |"""))
      schema.classes("Actor").isA shouldBe Some(Reference("Person"))
      schema.classes("Actor").mixins shouldBe Seq(Reference("Named"))
      schema.classes("Agent").`abstract` shouldBe true
      schema.classes("Named").`abstract` shouldBe true
    }

    "read shorthand constraints the same as full ones" in {
      val shorthand = importOf(model("""
        |nodes:
        |  person:
        |    label: Person
        |    properties:
        |      id: {type: STRING, key: true}
        |      name: {type: STRING, must_exist: true}
        |"""))
      val longhand = importOf(model("""
        |nodes:
        |  person:
        |    label: Person
        |    properties:
        |      id: {type: STRING}
        |      name: {type: STRING}
        |    constraints:
        |      key_person_id: {type: KEY, properties: [id]}
        |      exists_person_name: {type: EXISTS, properties: [name]}
        |"""))
      shorthand shouldBe longhand
      shorthand.classes("Person").attributes("id").identifier shouldBe true
    }

    "read a list type as multivalued, and the values of a string as an enum" in {
      val person = importOf(model("""
        |nodes:
        |  person:
        |    label: Person
        |    properties:
        |      nicknames: {type: LIST<STRING>}
        |      status: {type: STRING, one_of: [ACTIVE, RETIRED]}
        |"""))
      person.classes("Person").attributes("nicknames").multivalued shouldBe true
      person.classes("Person").attributes("status").range shouldBe Some(Reference("PersonStatus"))
      person.enums("PersonStatus").permissibleValues.keySet shouldBe Set("ACTIVE", "RETIRED")
    }
  }

  "relationships without properties" should {
    "be a slot of the class they start at, with the counts of that end" in {
      val slot = importOf(model("""
        |nodes:
        |  person: {label: Person}
        |  movie: {label: Movie}
        |relationships:
        |  directed:
        |    type: DIRECTED
        |    from: {node: person, min_count: 1, max_count: 3}
        |    to: {node: movie}
        |""")).classes("Person").attributes("directed")
      slot.range shouldBe Some(Reference("Movie"))
      (slot.multivalued, slot.required, slot.maximumCardinality) shouldBe (true, true, Some(3))
    }

    "be one slot with any_of for a type that goes to several classes" in {
      val slot = importOf(model("""
        |nodes:
        |  person: {label: Person}
        |  company: {label: Company}
        |  studio: {label: Studio}
        |relationships:
        |  works-for-company: {type: WORKS_FOR, from: {node: person}, to: {node: company}}
        |  works-for-studio: {type: WORKS_FOR, from: {node: person}, to: {node: studio}}
        |""")).classes("Person").attributes("works_for")
      slot.anyOf.flatMap(_.range).map(_.value) shouldBe Seq("Company", "Studio")
    }
  }

  "names" should {
    "keep a property and a relationship with the same name apart" in {
      val person = importOf(model("""
        |nodes:
        |  person:
        |    label: Person
        |    properties:
        |      friend: {type: STRING}
        |relationships:
        |  friend: {type: FRIEND, from: {node: person}, to: {node: person}}
        |""")).classes("Person")
      person.attributes.view.mapValues(_.range.map(_.value)).toMap shouldBe
        Map("friend" -> Some("string"), "friend_2" -> Some("Person"))
    }

    "in other scripts be given back, without warnings" in {
      val text = model("""
        |nodes:
        |  customer: {labels: {identifier: 고객, implied: [人]}}
        |  product: {label: Product}
        |relationships:
        |  r1: {type: 購入, from: {node: customer}, to: {node: product}}
        |  r2: {type: 販売, from: {node: customer}, to: {node: product}}
        |""")
      warningsOf(text) shouldBe empty
      val schema = importOf(text)
      load(schema).validationProblems shouldBe empty
      schema.classes("uace0uac1d").attributes.values.flatMap(_.alias).toSeq shouldBe
        Seq("購入", "販売")

      val back = Neo4jOntologyGenerator(using load(schema)).generate().model
      back.nodes.values.flatMap(_.identifierLabel).map(_.verbatim).toSet shouldBe Set(
        "고객",
        "Product",
      )
      back.nodes.values.flatMap(_.labels).flatMap(_.implied).toSeq shouldBe Seq("人")
      back.relationships.values.map(_.relationshipType.verbatim).toSet shouldBe Set("購入", "販売")
    }

    "in custom data refer to the renamed classes" in {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf("""
        |  Größe: {}
        |  Teil:
        |    is_a: Größe
        |""")
      val back =
        importOf(Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions()))
      back.classes("Teil").isA shouldBe Some(Reference("Gru00f6u00dfe"))
      load(back).validationProblems shouldBe empty
    }

    "of relationship types apply to relationships without custom data too" in {
      val schema = importOf(model("""
        |nodes: {person: {label: Person}, dog: {label: Dog}}
        |relationships:
        |  k1:
        |    type: KNOWS
        |    from: {node: person}
        |    to: {node: person}
        |    extensions: {custom: {linkml: {slot: knows}}}
        |  k2: {type: KNOWS, from: {node: person}, to: {node: dog}}
        |  w1:
        |    type: WALKED
        |    from: {node: person}
        |    to: {node: dog}
        |    extensions: {custom: {linkml: {class: Walked, subject: person, object: dog}}}
        |  w2:
        |    type: WALKED
        |    from: {node: dog}
        |    to: {node: dog}
        |    properties: {since: {type: DATE}}
        |"""))
      schema.classes.keySet shouldBe Set("Person", "Dog", "Walked")
      val person = schema.classes("Person")
      person.attributes.keySet shouldBe Set("knows")
      person.attributes("knows").anyOf.flatMap(_.range).map(_.value) shouldBe Seq("Person", "Dog")
    }

    "of a relationship class and a label for it be the same" in {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf("""
        |  Person:
        |    attributes: {about: {range: Cameo}}
        |  ActedIn:
        |    represents_relationship: true
        |    attributes:
        |      subj: {range: Person, relational_role: SUBJECT}
        |      obj: {range: Person, relational_role: OBJECT}
        |  Cameo:
        |    is_a: ActedIn
        |    attributes: {id: {identifier: true}}
        |""")
      val back =
        importOf(Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions()))
      back.classes.keySet shouldBe Set("Person", "ActedIn", "Cameo")
    }

    "be different for a property and a relationship of a parent and a child" in {
      val text = model("""
        |nodes:
        |  animal: {label: Animal, properties: {owner: {type: STRING}}}
        |  dog: {labels: {identifier: Dog, implied: [Animal]}}
        |  cat: {labels: {identifier: Cat, implied: [Animal]}, properties: {home: {type: STRING}}}
        |  person: {label: Person, properties: {home: {type: STRING}}}
        |  house: {label: House}
        |relationships:
        |  animal-owner: {type: OWNER, from: {node: animal}, to: {node: person}}
        |  dog-owner: {type: OWNER, from: {node: dog}, to: {node: person}}
        |  dog-home: {type: HOME, from: {node: dog}, to: {node: house}}
        |""")
      val schema = importOf(text)
      schema.classes("Animal").attributes.keySet shouldBe Set("owner", "owner_2")
      schema.classes("Dog").attributes.keySet shouldBe Set("owner_2", "home")
      load(schema).validationProblems shouldBe empty
      warningsOf(text).head shouldBe "Renamed to avoid a clash (2): " +
        "animal-owner is named 'owner_2'; dog-owner is named 'owner_2'"
    }

    "of a relationship type not be the alias of the slot that holds predicates" in {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf(
        """
        |  Thing: {}
        |  Order:
        |    attributes: {links: {range: Link, multivalued: true, inlined_as_list: true}}
        |  Link:
        |    represents_relationship: true
        |    attributes:
        |      kind: {range: Kind, relational_role: PREDICATE}
        |      target: {range: Thing, relational_role: OBJECT}
        |""",
        enums = """
        |  Kind: {permissible_values: {weighs: {alias: 重量}, follows: {}}}
        |""",
      )
      val text = Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions())
      warningsOf(text) shouldBe empty
      val back = importOf(text)
      back.classes("Order").attributes("links").alias shouldBe None
      back.enums("Kind").permissibleValues("weighs").alias shouldBe Some("重量")
    }

    "of labels that differ in case be reported when one is renamed" in {
      val text = model("""
        |nodes: {a: {label: Person}, b: {label: person}}
        |relationships:
        |  r:
        |    type: REVIEW
        |    from: {node: a}
        |    to: {label: Review}
        |    properties: {stars: {type: INTEGER}}
        |""")
      importOf(text).classes.keySet shouldBe Set("Person", "person_2", "Review", "Review_2")
      warningsOf(text).head shouldBe "Renamed to avoid a clash (2): " +
        "person is named 'person_2'; REVIEW is named 'Review_2'"
    }

    "of a slot and its inverse survive a round trip" in {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf(
        """
        |  Person: {slots: [employer]}
        |  Company: {slots: [employees]}
        |""",
        slots = """
        |  employer: {alias: 雇用主, range: Company, inverse: employees}
        |  employees: {alias: 従業員, range: Person, multivalued: true, inverse: employer}
        |""",
      )
      val back =
        importOf(Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions()))
      back.slotDefinitions.view.mapValues(_.alias).toMap shouldBe
        Map("employer" -> Some("雇用主"), "employees" -> Some("従業員"))
    }

    "of a class with an authored alias survive a round trip" in {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf("""
        |  Size:
        |    alias: Größe
        |  Thing:
        |    abstract: true
        |    alias: 物
        |  Item:
        |    is_a: Thing
        |""")
      val text = Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions())
      text should include("label: Größe")
      val back = importOf(text)
      back.classes.view.mapValues(_.alias).toMap shouldBe
        Map("Size" -> Some("Größe"), "Thing" -> Some("物"), "Item" -> None)
      back.classes("Item").isA shouldBe Some(Reference("Thing"))
    }
  }

  "a model the generator wrote" should {
    "give back a slot and its inverse" in {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf(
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
      val text = Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions())
      val back = importOf(text)
      val directors = back.slotDefinitions("directors")
      (directors.range, directors.required, directors.inverse) shouldBe
        (Some(Reference("Person")), true, Some(Reference("directed")))
      back.slotDefinitions("directed").inverse shouldBe Some(Reference("directors"))
      back.classes("Person").slots shouldBe Seq(Reference("directed"))
      load(back).validationProblems shouldBe empty
    }

    /** The schema imported from the model of `classes`, and the import warnings. */
    def roundTrip(classes: String): (SchemaDefinition, Seq[String]) = {
      val schema = Neo4jOntologyGeneratorSpec.schemaOf(classes)
      val text = Neo4jOntologyGenerator(using schema).serialize(Neo4jOntologyGeneratorOptions())
      (importOf(text), warningsOf(text))
    }

    "give back the titles of classes, slots and relationship classes" in {
      val (back, warnings) = roundTrip("""
        |  Person:
        |    title: Human
        |    attributes:
        |      name:
        |        title: is called
        |      likes:
        |        title: is fond of
        |        range: Movie
        |      reviews:
        |        title: wrote
        |        range: Review
        |        multivalued: true
        |        inlined_as_list: true
        |  Movie: {}
        |  Review:
        |    title: Review of a movie
        |    represents_relationship: true
        |    attributes:
        |      movie:
        |        range: Movie
        |        relational_role: OBJECT
        |      rating:
        |        title: stars
        |        range: integer
        |""")
      warnings shouldBe empty
      val (person, review) = (back.classes("Person"), back.classes("Review"))
      Seq(
        person.title,
        person.attributes("name").title,
        person.attributes("likes").title,
        person.attributes("reviews").title,
        review.title,
        review.attributes("rating").title,
      ).map(_.map(_.plain)) shouldBe
        Seq("Human", "is called", "is fond of", "wrote", "Review of a movie", "stars").map(Some(_))
    }

    "give each class that holds a relationship class its own slot" in {
      val (back, warnings) = roundTrip("""
        |  Person:
        |    attributes:
        |      reviews:
        |        title: wrote
        |        range: Review
        |        multivalued: true
        |        inlined_as_list: true
        |  Critic:
        |    attributes:
        |      critiques:
        |        title: published
        |        range: Review
        |        multivalued: true
        |        inlined_as_list: true
        |  Movie: {}
        |  Review:
        |    represents_relationship: true
        |    attributes:
        |      movie:
        |        range: Movie
        |        relational_role: OBJECT
        |      rating:
        |        range: integer
        |""")
      warnings shouldBe empty
      back.classes("Person").attributes.get("reviews").flatMap(_.title).map(_.plain) shouldBe
        Some("wrote")
      back.classes("Critic").attributes.get("critiques").flatMap(_.title).map(_.plain) shouldBe
        Some("published")
      back.classes("Critic").attributes.keySet should not contain "reviews"
    }
  }

  "a relationship class inlined in a slot" should {
    "accept the slot name or the class name as type" in {
      val (id, relationship) = (
        "reviews",
        """
        |    from:
        |      node: person
        |    to:
        |      node: movie
        |    properties:
        |      rating:
        |        type: INTEGER
        |    extensions:
        |      custom:
        |        linkml:
        |          slot: reviews
        |          class: Review
        |          object: movie
        |""",
      )
      for relType <- Seq("REVIEWS", "REVIEW") do {
        val text = model(s"""
          |nodes:
          |  person:
          |    label: Person
          |  movie:
          |    label: Movie
          |relationships:
          |  $id:
          |    type: $relType$relationship""")
        warningsOf(text) shouldBe empty
        importOf(text).classes("Person").attributes("reviews").range shouldBe
          Some(Reference("Review"))
      }
    }
  }

  "models of other versions" should {
    "use the name of a property as the slot name, up to OGS 1.2.0" in {
      val schema = importOf(model("""
        |nodes:
        |  person:
        |    label: Person
        |    properties:
        |      p0: {type: STRING, name: email}
        |      p1: {type: STRING, name: phone}
        |    constraints:
        |      contact: {type: UNIQUE, properties: [p0, p1]}
        |"""))
      val person = schema.classes("Person")
      person.attributes.keySet shouldBe Set("email", "phone")
      person.attributes("email").alias shouldBe None
      person.uniqueKeys("contact").uniqueKeySlots shouldBe Seq(
        Reference("email"),
        Reference("phone"),
      )
    }

    "read LIST<ANY> as ANY, like OGS 3.0.0 does" in {
      val schema = importOf(model("""
        |nodes:
        |  thing:
        |    label: Thing
        |    properties:
        |      value: {type: LIST<ANY>}
        |"""))
      val value = schema.classes("Thing").attributes("value")
      value.range shouldBe Some(Reference("Any"))
      value.multivalued shouldBe false
    }

    "read LIST<UUID> from OGS 3.0.0 as a list of strings" in {
      val schema = importOf(model("""
        |nodes:
        |  thing:
        |    label: Thing
        |    properties:
        |      ids: {type: LIST<UUID>}
        |"""))
      val ids = schema.classes("Thing").attributes("ids")
      ids.range shouldBe Some(Reference("string"))
      ids.multivalued shouldBe true
    }

    "warn about tools, added in OGS 2.0.0" in {
      val tool =
        "{type: CANONICAL_READ_QUERY, name: All, description: All, query: MATCH (n) RETURN n}"
      warningsOf(model(s"""
        |nodes:
        |  thing:
        |    label: Thing
        |    extensions:
        |      tools:
        |        all: $tool
        |extensions:
        |  tools:
        |    all: $tool
        |""")) shouldBe Seq("Extension, which is not read (2): test: tools; thing: tools")
    }
  }

  "warnings" should {
    "say what the importer leaves out" in {
      val warnings = warningsOf(model("""
        |nodes:
        |  person:
        |    labels: {identifier: Person, optional: [Retired]}
        |    properties:
        |      first: {type: STRING}
        |      last: {type: STRING}
        |      age: {type: INTEGER32, one_of: ["1", "2"]}
        |    constraints:
        |      full_name: {type: KEY, properties: [first, last]}
        |    extensions:
        |      indexes:
        |        by_name: {type: RANGE, labels: [Person], properties: [first]}
        |  archived:
        |    labels: {optional: [Archived]}
        |relationships:
        |  knows:
        |    type: knows
        |    from: {node: person}
        |    to: {node: person, max_count: 1}
        |  anything:
        |    type: RELATED_TO
        |    from: {}
        |    to: {}
        |"""))
      warnings shouldBe Seq(
        "Optional label inexpressible in LinkML (2): person: Retired; archived: Archived",
        "Extension, which is not read (1): person: indexes",
        "Neo4j type without an exact LinkML type, read as the closest one (1): person.age: INTEGER32",
        "Allowed values of a property that isn't a string (1): person.age: INTEGER32",
        "Key read as a unique key (1): person: full_name",
        "Node without a label, named after its id (1): archived: Archived",
        "Relationship from or to any node, left out (1): anything",
        "Relationship type that isn't its name in UPPER_SNAKE case (1): knows: knows",
        "Relationship end count inexpressible in LinkML (1): knows: to",
      )
    }

    "be nothing for a model the generator wrote" in {
      for entry <- Seq(ModelCatalogue.relationships, ModelCatalogue.kitchenSink) do
        withClue(entry.name) {
          val text =
            Neo4jOntologyGenerator(using entry.model).serialize(Neo4jOntologyGeneratorOptions())
          warningsOf(text) shouldBe empty
        }
    }
  }

  "a document that isn't a model" should {
    "be refused" in {
      val thrown = intercept[SchemaConversionException](importOf("nodes: [1, 2]"))
      thrown.getMessage should include("Not a readable Neo4j ontology")
    }
  }
}

object Neo4jOntologyImporterSpec {

  /** The example from the specification's Getting started page. */
  val movies: String =
    """schema: "https://neo4j.com/docs/ontology-graph-spec/1.0.0/schema.json"
      |version: "1.0.0"
      |id: movies
      |name: Movies
      |description: People and the movies they act in.
      |nodes:
      |  person:
      |    label: Person
      |    description: A person who acts in movies.
      |    aliases: [Actor, Performer]
      |    properties:
      |      name:
      |        type: STRING
      |        description: The person's full name.
      |        must_exist: true
      |  movie:
      |    label: Movie
      |    description: A film released to the public.
      |    aliases: [Film]
      |    properties:
      |      title:
      |        type: STRING
      |        description: The title the movie was released under.
      |        unique: true
      |relationships:
      |  acted-in:
      |    type: ACTED_IN
      |    description: The person appeared in the movie as a cast member.
      |    from:
      |      node: person
      |    to:
      |      node: movie
      |    properties:
      |      role:
      |        type: STRING
      |        description: The character the person played.
      |""".stripMargin

  def model(body: String): String =
    s"""schema: ${Neo4jOntology.specUrl(Neo4jSpecVersion.V1_1_0)}
       |version: "1"
       |id: test
       |${body.stripMargin.stripPrefix("\n")}""".stripMargin

  def importOf(text: String): SchemaDefinition =
    Neo4jOntologyImporter().importSchemaFromString(text)

  def warningsOf(text: String): Seq[String] =
    Neo4jOntologyImporter().importWithWarnings(ByteArrayInputStream(text.getBytes(UTF_8))).warnings

  def load(schema: SchemaDefinition): SchemaView =
    SchemaIssues.orThrow(Neo4jOntologyImporter().load(schema))
}
