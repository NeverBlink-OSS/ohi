package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.generator.options.{OssieGeneratorOptions, OssieVersion, PruningMode}
import eu.neverblink.linkml.generator.ossie.OssieCases.*
import eu.neverblink.linkml.schemaview.{MapImporter, SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.virtuslab.yaml.parseYaml

/** Feature-level tests for the LinkML -> Ossie mapping, one behavior at a time.
  *
  * The schemas live in [[OssieCases]], which `OssieImporterSpec` reads back in the other direction.
  */
class OssieGeneratorSpec extends AnyWordSpec, Matchers, OssieFixtures {

  "concepts" should {
    "make an EntityType out of a class" in {
      val c = concept(ontologyOf(classWithDescription), "Book")
      c.conceptType shouldBe ConceptType.EntityType
      c.description shouldBe Some("A book.")
    }

    "make a ValueType out of an enum, constrained to its permissible values" in {
      val c = concept(ontologyOf(enumeration), "Status")
      c.conceptType shouldBe ConceptType.ValueType
      c.extendsConcepts shouldBe Seq(BuiltInConcept.string)
      c.requires shouldBe Seq("Status IN ('ALIVE', 'DEAD')")
    }

    "quote an enum value that contains an apostrophe" in {
      concept(ontologyOf(enumValueWithApostrophe), "Kind").requires shouldBe
        Seq("Kind IN ('it''s')")
    }

    "make a ValueType out of a named type, extending the built-in for its base" in {
      concept(ontologyOf(namedType), "SmallInt").extendsConcepts shouldBe Seq(
        BuiltInConcept.integer,
      )
    }

    "follow a typeof chain to find the base of a named type" in {
      val o = ontologyOf(typeofChain)
      concept(o, "PositiveInt").extendsConcepts shouldBe Seq(BuiltInConcept.integer)
      role(o, "Thing", "n").concept.verbatim shouldBe "PositiveInt"
    }

    "PascalCase a concept name" in {
      concept(ontologyOf(snakeCasedClassName), "OrderLine").concept.verbatim shouldBe "OrderLine"
    }

    "ignore a class' alias" in {
      val o = ontologyOf(aliasedClass)
      o.ontology.map(_.concept.verbatim) shouldBe Seq("HttpThing")
      relationship(o, "HttpThing", "x").verbalizes shouldBe Seq("{HttpThing} x {String}")
    }

    "refuse to emit an ontology with no concepts at all" in {
      val thrown = intercept[RuntimeException](ontologyOf(""))
      thrown.getMessage should include("at least one")
    }
  }

  "ranges" should {
    "map the primitive types onto Ossie's built-in concepts" in {
      val o = ontologyOf(primitiveRanges)
      def rangeOf(slot: String): String = role(o, "Thing", slot).concept.verbatim
      rangeOf("s") shouldBe "String"
      rangeOf("i") shouldBe "Integer"
      rangeOf("f") shouldBe "Float"
      rangeOf("d") shouldBe "Float"
      rangeOf("dec") shouldBe "Decimal"
      rangeOf("b") shouldBe "Boolean"
      rangeOf("dt") shouldBe "Date"
      rangeOf("dtt") shouldBe "DateTime"
      rangeOf("t") shouldBe "String"
      rangeOf("u") shouldBe "String"
      rangeOf("c") shouldBe "String"
    }

    "map linkml:Any onto the Any entity type" in {
      role(ontologyOf(anyRange), "Thing", "whatever").concept shouldBe BuiltInConcept.any
    }

    "fall back to Any for a named type whose base is not one we know" in {
      val o = ontologyOf(unknownBase)
      role(o, "Thing", "x").concept shouldBe BuiltInConcept.any
      o.ontology.map(_.concept.verbatim) should not contain "Weird"
    }

    "preserve an unknown base override instead of falling back to a primitive ancestor" in {
      val o = ontologyOf("""
        |types:
        |  External:
        |    typeof: integer
        |    base: SomeExternalType
        |  InheritedExternal:
        |    typeof: External
        |classes:
        |  Thing:
        |    attributes:
        |      direct:
        |        range: External
        |      inherited:
        |        range: InheritedExternal
        """)

      role(o, "Thing", "direct").concept shouldBe BuiltInConcept.any
      role(o, "Thing", "inherited").concept shouldBe BuiltInConcept.any
      o.ontology.map(_.concept.verbatim) should not contain "External"
      o.ontology.map(_.concept.verbatim) should not contain "InheritedExternal"
    }

    "point a class-ranged slot at the target concept, inlined or not" in {
      val o = ontologyOf(classRanges)
      role(o, "Book", "by").concept.verbatim shouldBe "Author"
      role(o, "Book", "inline_by").concept.verbatim shouldBe "Author"
    }
  }

  "relationships" should {
    "use the slot's title for the verbalization if it has one" in {
      relationship(
        ontologyOf("""
          |classes:
          |  Person:
          |    attributes:
          |      full_name:
          |        title: has official name
          """),
        "Person",
        "full_name",
      ).verbalizes shouldBe Seq("{Person} has official name {String}")
    }

    "verbalize as the space-cased name between the two concepts" in {
      relationship(ontologyOf(multiWordSlot), "Person", "full_name").verbalizes shouldBe
        Seq("{Person} full name {String}")
    }

    "use a slot's alias as the name but still space-case the verbalization" in {
      val r = relationship(ontologyOf(aliasedSlot), "Person", "fullName")
      r.name.verbatim shouldBe "fullName"
      r.verbalizes shouldBe Seq("{Person} full name {String}")
    }

    "name the role and disambiguate the verbalization when a slot points at its own class" in {
      val r = relationship(ontologyOf(selfReference), "Person", "parent_of")
      r.roles shouldBe Seq(Role(ConceptName("Person"), Some(SourceName("parent_of"))))
      r.verbalizes shouldBe Seq("{Person} parent of {Person:parent_of}")
    }

    "leave multiplicity off a multivalued slot and set ManyToOne on a single-valued one" in {
      val o = ontologyOf(multivalued)
      relationship(o, "Person", "one").multiplicity shouldBe Some(Multiplicity.ManyToOne)
      relationship(o, "Person", "many").multiplicity shouldBe None
    }

    "set ManyToOne when maximum_cardinality caps a multivalued slot at one value" in {
      relationship(ontologyOf(maxCardinalityOne), "Wheel", "mounts_to").multiplicity shouldBe
        Some(Multiplicity.ManyToOne)
    }

    "keep relationship classes with the same alias and subject as concepts" in {
      val edge = (name: String) => s"""
        |  $name:
        |    alias: 重量
        |    represents_relationship: true
        |    attributes:
        |      from: {range: Person, relational_role: SUBJECT}
        |      to: {range: Person, relational_role: OBJECT}
        |      since: {range: date}"""
      val o = ontologyOf(s"""
        |classes:
        |  Person: {}${edge("A")}${edge("B")}
        |""")
      names(o, "Person") shouldBe empty
      o.ontology.map(_.concept.verbatim) should contain allOf ("Person", "A", "B")
    }

    "leave braces in names out of the verbalization" in {
      val r = relationship(
        ontologyOf("""
        |classes:
        |  Box:
        |    attributes:
        |      size: {alias: "Größe {cm}"}
        |"""),
        "Box",
        "Größe {cm}",
      )
      r.verbalizes shouldBe Seq("{Box} Größe cm {String}")
    }

    "play a union range with Any rather than the schema's default_range" in {
      role(ontologyOf(unionRange), "Agreement", "party").concept shouldBe BuiltInConcept.any
    }

    "keep the declared range of a union that only narrows it" in {
      role(
        ontologyOf(unionRangeUnderDeclaredRange),
        "Expression",
        "adaption",
      ).concept.verbatim shouldBe
        "Work"
    }

    "list required slots as concept-level requires" in {
      concept(ontologyOf(requiredSlot), "Person").requires shouldBe Seq("Person.name")
    }
  }

  "relationship classes" should {
    "make an inlined class with an object and properties an n-ary relationship" in {
      val o = ontologyOf("""
        |classes:
        |  Person:
        |    attributes:
        |      knows:
        |        range: Knows
        |        multivalued: true
        |        inlined_as_list: true
        |  Knows:
        |    represents_relationship: true
        |    attributes:
        |      other:
        |        range: Person
        |        relational_role: OBJECT
        |      since:
        |        range: date
        """)
      o.ontology.map(_.concept.verbatim) shouldBe Seq("Person")
      val knows = relationship(o, "Person", "knows")
      knows.roles shouldBe Seq(
        Role(ConceptName("Person"), Some(SourceName("other"))),
        Role(ConceptName("Date"), Some(SourceName("since"))),
      )
      knows.verbalizes shouldBe Seq("{Person} knows {Person:other} and {Date:since}")
    }

    /** Person, Movie and an edge class ActedIn between them, with a `role` property. */
    def actedIn(personSlots: String = "name: {}", role: String = "{}") = s"""
      |classes:
      |  Person:
      |    attributes:
      |      $personSlots
      |  Movie:
      |    attributes:
      |      title: {}
      |  ActedIn:
      |    description: A role in a movie.
      |    represents_relationship: true
      |    attributes:
      |      person:
      |        range: Person
      |        relational_role: SUBJECT
      |      movie:
      |        range: Movie
      |        relational_role: OBJECT
      |      role: $role
      """

    "make an edge class a relationship of its subject's concept" in {
      val o = ontologyOf(actedIn())
      o.ontology.map(_.concept.verbatim) shouldBe Seq("Movie", "Person")
      val r = relationship(o, "Person", "acted_in")
      r.roles shouldBe Seq(
        Role(ConceptName("Movie")),
        Role(ConceptName("String"), Some(SourceName("role"))),
      )
      r.verbalizes shouldBe Seq("{Person} acted in {Movie} and {String:role}")
      r.description shouldBe Some("A role in a movie.")
    }

    "keep an edge class a concept if a property is multivalued" in {
      ontologyOf(actedIn(role = "{multivalued: true}")).ontology.map(_.concept.verbatim) should
        contain("ActedIn")
    }

    "keep an edge class a concept if a slot has it as range" in {
      ontologyOf(actedIn(personSlots = "favourite: {range: ActedIn}")).ontology.map(
        _.concept,
      ) should
        contain("ActedIn")
    }

    "keep an edge class a concept if its name clashes with a slot of its subject" in {
      ontologyOf(actedIn(personSlots = "acted_in: {}")).ontology.map(_.concept.verbatim) should
        contain("ActedIn")
    }

    "keep an edge class a concept if its name clashes with the alias of a slot" in {
      ontologyOf(actedIn(personSlots = "credit: {alias: acted_in}")).ontology.map(
        _.concept,
      ) should
        contain("ActedIn")
    }

    "keep an inlined class a concept if a property is another relationship class" in {
      val o = ontologyOf("""
        |classes:
        |  Person:
        |    attributes:
        |      outer:
        |        range: Outer
        |  Outer:
        |    represents_relationship: true
        |    attributes:
        |      person:
        |        range: Person
        |        relational_role: OBJECT
        |      detail:
        |        range: Detail
        |  Detail:
        |    represents_relationship: true
        |    attributes:
        |      person:
        |        range: Person
        |        relational_role: OBJECT
        |      weight:
        |        range: integer
        |        relational_role: OTHER_ROLE
        """)
      o.ontology.map(_.concept.verbatim) shouldBe Seq("Outer", "Person")
      relationship(o, "Outer", "detail").roles shouldBe
        Seq(Role(ConceptName("Integer"), Some(SourceName("weight"))), Role(ConceptName("Person")))
    }
  }

  "constraints" should {
    "put a slot's own bounds on the relationship, as expressions over the role" in {
      relationship(ontologyOf(numericBounds), "Thing", "n").requires shouldBe
        Seq("Integer >= -1", "Integer <= 10")
    }

    "turn a pattern into a REGEXP_LIKE call over the role" in {
      relationship(ontologyOf(pattern), "Thing", "code").requires shouldBe
        Seq("REGEXP_LIKE(String, '^[A-Z]{3}$')")
    }

    "double an apostrophe inside a pattern rather than ending the literal early" in {
      relationship(ontologyOf(patternWithApostrophe), "Thing", "code").requires shouldBe
        Seq("REGEXP_LIKE(String, 'it''s')")
    }

    "quote a bound that is not a number, and leave a number bare" in {
      val o = ontologyOf(nonNumericBound)
      relationship(o, "Thing", "when").requires shouldBe Seq("Date >= '2020-01-01'")
      relationship(o, "Thing", "n").requires shouldBe Seq("Integer >= 5")
    }

    "see through the quotes in the original YAML, so a quoted number still goes in bare" in {
      relationship(ontologyOf(quotedNumberBound), "Thing", "n").requires shouldBe
        Seq("Integer >= 5")
    }

    "keep a named type's own constraints on the value type, not on every relationship" in {
      val o = ontologyOf(typeConstraints)
      concept(o, "SmallInt").requires shouldBe Seq("SmallInt >= 1")
      relationship(o, "Thing", "n").requires shouldBe empty
    }

    "make a derived value type extend its parent's, with only the constraints it adds" in {
      val o = ontologyOf("""
        |types:
        |  BoundedInt:
        |    typeof: integer
        |    minimum_value: 1
        |    maximum_value: 10
        |  SmallInt:
        |    typeof: BoundedInt
        |    maximum_value: 5
        |  Code:
        |    typeof: string
        |    pattern: '^[A-Z]{3}$'
        |  ProductCode:
        |    typeof: Code
        |classes:
        |  Thing:
        |    attributes:
        |      n:
        |        range: SmallInt
        |      code:
        |        range: ProductCode
        """)

      concept(o, "SmallInt").extendsConcepts shouldBe Seq("BoundedInt")
      concept(o, "SmallInt").requires shouldBe Seq("SmallInt <= 5")
      concept(o, "ProductCode").extendsConcepts shouldBe Seq("Code")
      concept(o, "ProductCode").requires shouldBe empty
      relationship(o, "Thing", "n").requires shouldBe empty
      relationship(o, "Thing", "code").requires shouldBe empty
    }
  }

  "inheritance" should {
    "extend is_a and mixins alike" in {
      concept(ontologyOf(inheritance), "Sub").extendsConcepts should contain theSameElementsAs
        Seq("Mixed", "Base")
    }

    "leave a relationship off a subtype that inherits it unchanged" in {
      names(ontologyOf(inheritedUnchanged), "Sub") shouldBe Seq("b")
    }

    "keep a relationship the subtype narrows" in {
      val o = ontologyOf(narrowedRange)
      role(o, "Sub", "pet").concept.verbatim shouldBe "Cat"
      role(o, "Base", "pet").concept.verbatim shouldBe "String"
    }

    "keep a relationship the subtype only makes required, so the requires survives" in {
      val o = ontologyOf(narrowedRequired)
      names(o, "Sub") shouldBe Seq("name")
      concept(o, "Sub").requires shouldBe Seq("Sub.name")
      concept(o, "Base").requires shouldBe empty
    }

    "leave off relationships inherited from a grandparent or a mixin" in {
      names(ontologyOf(inheritedFromAfar), "Sub") shouldBe Seq("c")
    }

    "keep an inherited relationship that the subtype names differently" in {
      // The slot's IRI is `<Sub's URI>.kind`, so Sub names it after that.
      val o = ontologyOf(memberOfSubtype)
      names(o, "Base") shouldBe Seq("k")
      names(o, "Sub") shouldBe Seq("kind")
    }

    "keep an inherited key that does not identify the subtype" in {
      val o = ontologyOf("""
        |slots:
        |  code:
        |    key: true
        |classes:
        |  Base:
        |    slots: [code]
        |  Sub:
        |    is_a: Base
        |    attributes:
        |      id:
        |        identifier: true
        |""")
      relationship(o, "Base", "code").multiplicity shouldBe Some(Multiplicity.OneToOne)
      relationship(o, "Sub", "code").multiplicity shouldBe Some(Multiplicity.ManyToOne)
    }
  }

  "slots not used by any class" should {
    "go on a Thing concept that root classes extend" in {
      val o = ontologyOf(slotsWithoutClass)
      o.ontology.head.concept.verbatim shouldBe "Thing"
      concept(o, "Thing").iri shouldBe Some("http://www.w3.org/2002/07/owl#Thing")
      names(o, "Thing") shouldBe Seq("label", "parent")
      role(o, "Thing", "parent").concept.verbatim shouldBe "Base"
      concept(o, "Base").extendsConcepts shouldBe Seq("Thing")
      concept(o, "Sub").extendsConcepts shouldBe Seq("Base")
    }

    "leave Thing out when all slots are used" in {
      ontologyOf(inheritance).ontology.map(_.concept.verbatim) should not contain "Thing"
    }

    "avoid a clash with an existing Thing" in {
      val o = ontologyOf(slotWithoutClassAndThing)
      names(o, "Thing2") shouldBe Seq("label")
      concept(o, "Thing").extendsConcepts shouldBe Seq("Thing2")
    }
  }

  "identifiers" should {
    "identify by an identifier slot, one-to-one" in {
      val o = ontologyOf(identifierSlot)
      concept(o, "Person").identifyBy shouldBe Seq("id")
      relationship(o, "Person", "id").multiplicity shouldBe Some(Multiplicity.OneToOne)
    }

    "identify by a key slot too" in {
      val o = ontologyOf(keySlot)
      concept(o, "Person").identifyBy shouldBe Seq("code")
      relationship(o, "Person", "code").multiplicity shouldBe Some(Multiplicity.OneToOne)
    }

    "identify by a compound unique_key, but leave its slots many-to-one" in {
      val o = ontologyOf(compoundKey)
      concept(o, "OrderLine").identifyBy shouldBe Seq("order", "nr")
      // Only the tuple is unique - neither slot identifies a line on its own.
      relationship(o, "OrderLine", "order").multiplicity shouldBe Some(Multiplicity.ManyToOne)
      relationship(o, "OrderLine", "nr").multiplicity shouldBe Some(Multiplicity.ManyToOne)
    }
  }

  "global identifiers" should {
    "give each class, slot and enum its URI, as a QName where a declared prefix covers it" in {
      val o = ontologyOf(globalIdentifiers)
      concept(o, "Agent").iri shouldBe Some("foaf:Agent")
      relationship(o, "Agent", "homepage").iri shouldBe Some("foaf:homepage")
      relationship(o, "Agent", "status").iri shouldBe Some("ex:status")
      concept(o, "Status").iri shouldBe Some("http://www.w3.org/ns/org#Status")
    }

    "give a class without a class_uri the URI LinkML derives for it" in {
      concept(ontologyOf(globalIdentifiers), "Person").iri shouldBe Some("ex:Person")
    }

    "give a relationship no IRI where the Ossie importer would give the same one without it" in {
      // The importer's namespace for an ontology named `spec`
      val sv = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString("""
        |id: https://example.org/spec
        |name: spec
        |prefixes:
        |  spec: https://example.org/spec/
        |default_prefix: spec
        |enums:
        |  Genre:
        |    permissible_values:
        |      poetry: {}
        |classes:
        |  Book:
        |    attributes:
        |      kind:
        |        slot_uri: spec:Book.kind
        |        range: Genre
        |      genre:
        |        range: Genre
        |""".stripMargin))
      val o = OssieGenerator(using sv).generate()
      concept(o, "Book").iri shouldBe Some("spec:Book")
      concept(o, "Genre").iri shouldBe Some("spec:Genre")
      relationship(o, "Book", "kind").iri shouldBe None
      relationship(o, "Book", "genre").iri shouldBe Some("spec:genre")
    }

    "keep a relationship IRI of the form `<class URI>.<name>` in another namespace" in {
      val o = ontologyOf("""
        |classes:
        |  Book:
        |    attributes:
        |      kind:
        |        slot_uri: ex:Book.kind
        |""")
      relationship(o, "Book", "kind").iri shouldBe Some("ex:Book.kind")
    }

    "declare only the prefixes the IRIs use, in the schema's order" in {
      ontologyOf(globalIdentifiers).prefixes.toSeq shouldBe Seq(
        "xsd" -> "http://www.w3.org/2001/XMLSchema#",
        "ex" -> "https://example.org/",
        "foaf" -> "http://xmlns.com/foaf/0.1/",
      )
    }

    "give a named type its own uri, and no IRI when it inherits one" in {
      concept(ontologyOf(globalIdentifiers), "Year").iri shouldBe Some("xsd:gYear")
      concept(ontologyOf(typeofChain), "PositiveInt").iri shouldBe None
    }

    "use the longest namespace when several cover an IRI" in {
      val sv = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString("""
        |id: https://example.org/spec
        |name: spec
        |prefixes:
        |  ex: https://example.org/
        |  exv: https://example.org/vocab/
        |classes:
        |  Thing:
        |    class_uri: exv:Thing
        |""".stripMargin))
      val o = OssieGenerator(using sv).generate()
      concept(o, "Thing").iri shouldBe Some("exv:Thing")
      o.prefixes.keys.toSeq shouldBe Seq("exv")
    }

    "fail on an IRI that would be read back as a QName" in {
      // `ex` isn't declared in `other`, so the class URI of `Imported` is the IRI `ex:Imported`
      val other =
        """id: https://example.org/other
          |name: other
          |classes:
          |  Imported:
          |    class_uri: ex:Imported
          |""".stripMargin
      def generate(root: String): OssieOntology =
        OssieGenerator(using
          SchemaIssues.orThrow(
            SchemaView.loadSchemaViewFromString(root, MapImporter("other" -> other)),
          ),
        ).generate()
      val root =
        """id: https://example.org/root
          |name: root
          |prefixes:
          |  ex: https://root.org/
          |imports:
          |  - other
          |classes:
          |  Local:
          |    class_uri: ex:Local
          |    is_a: Imported
          |""".stripMargin
      (the[IllegalArgumentException] thrownBy generate(root)).getMessage should include(
        "The URI 'ex:Imported' can't be written",
      )
    }
  }

  "the document" should {
    "include the schema name, description and the pinned spec version" in {
      val o = ontologyOf(describedSchema)
      o.version shouldBe OssieOntology.specVersion
      o.name shouldBe "spec"
      o.description shouldBe Some("A demo schema.")
    }

    "take descriptions in the language the caller asked for" in {
      val sv = schemaOf(multilingualDescriptions)
      def descriptions(language: String): (Option[String], Option[String]) = {
        val o = OssieGenerator(using sv).generate(
          OssieGeneratorOptions(metadataLanguage = language),
        )
        val c = concept(o, "Book")
        (c.description, c.relationships.head.description)
      }
      descriptions("en") shouldBe (Some("A book."), Some("Its title."))
      descriptions("pl") shouldBe (Some("Książka."), Some("Jej tytuł."))
      // A language the schema does not carry falls back to English.
      descriptions("de") shouldBe (Some("A book."), Some("Its title."))
    }

    "pass an object-valued ai_context extension through" in {
      yamlOf(aiContextObject) should include("instructions: Prefer the full name.")
    }

    "leave ai_context out when the schema declares no such extension" in {
      ontologyOf(plain).aiContext shouldBe None
    }

    "drop the classes that pruning puts out of reach" in {
      val sv = schemaOf(treeRoot)
      def concepts(mode: PruningMode): Seq[String] =
        OssieGenerator(using sv).generate(OssieGeneratorOptions(pruningMode = mode))
          .ontology.map(_.concept.verbatim)

      concepts(PruningMode.Skip) should contain("Orphan")
      concepts(PruningMode.TreeRoot) should not contain "Orphan"
    }

    "read back into the model it was written from, in either version" in {
      val generator = OssieGenerator(using schemaOf(severalKinds))
      for version <- Seq(OssieVersion.V0_3_0Dev0, OssieVersion.V0_3_0Dev0_2) do
        val written = generator.serialize(OssieGeneratorOptions(ossieVersion = version))
        OssieOntology.decode(parseYaml(written).toOption.get) shouldBe generator.generate()
    }

    "list the concepts under `concepts` and name them with `name` in v0_3_0_dev0_2" in {
      val written = OssieGenerator(using schemaOf(severalKinds))
        .serialize(OssieGeneratorOptions(ossieVersion = OssieVersion.V0_3_0Dev0_2))
      written should include(s"version: ${OssieOntology.specVersion}\n")
      written should include("\nconcepts:\n")
      written should include("- name: Person\n")
      written should not include "\nontology:"
      // A role still refers to its concept with `concept`
      written should include("- concept: Person\n")
    }
  }
}
