package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.generator.options.{
  JsonOutputFormat,
  OssieGeneratorOptions,
  OssieImporterOptions,
  OssieVersion,
}
import eu.neverblink.linkml.generator.ossie.OssieCases.*
import eu.neverblink.linkml.generator.ossie.expression.{Expression, Literal}
import eu.neverblink.linkml.metamodel.{RelationalRoleEnum, SchemaDefinition, SlotDefinition}
import eu.neverblink.linkml.runtime.{PlainText, Reference, SchemaConversionException, Uri}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.{ByteArrayInputStream, InputStream}
import java.nio.charset.StandardCharsets

/** Tests for the Ossie -> LinkML mapping, and for the two directions agreeing with each other. */
class OssieImporterSpec extends AnyWordSpec, Matchers, OssieFixtures {

  import OssieImporterSpec.*

  "round-tripping" should {
    "preserve the original Ossie ontology (ossie->linkml->ossie)" when {
      "Ossie has non-LinkML names" in {
        val original = OssieCases.nonStandardLibrary
        val roundTripped = OssieGenerator(using reimport(original)).serialize()
        roundTripped shouldBe original
      }

      for c <- OssieCases.all do
        s"Ossie test case: ${c.label}" in {
          val original = yamlOf(c)
          OssieGenerator(using reimport(original)).serialize() shouldBe original
        }

      for entry <- ModelCatalogue.all :+ ModelCatalogue.kitchenSink do
        s"Model catalogue: ${entry.name}" in {
          assume(entry.name != "mixinFacets", "LNK-250: Fix Ossie naming properly")
          val original = OssieGenerator(using entry.model)
            .serialize(OssieGeneratorOptions(format = JsonOutputFormat.Json))
          OssieGenerator(using reimport(original))
            .serialize(
              OssieGeneratorOptions(format = JsonOutputFormat.Json),
            ) shouldBe original
        }
    }

    "be able to parse expressions written by the Ossie generator" when {
      for c <- OssieCases.all do
        c.label in {
          val o = ontologyOf(c)
          val requires = o.ontology.flatMap(concept =>
            concept.requires ++ concept.relationships.flatMap(_.requires),
          )
          requires.filter(Expression.parse(_).isEmpty) shouldBe empty
        }
    }

    "survive being written and read as JSON" in {
      val original = OssieGenerator(using schemaOf(severalKinds))
        .serialize(OssieGeneratorOptions(format = JsonOutputFormat.Json))
      OssieGenerator(using reimport(original))
        .serialize(OssieGeneratorOptions(format = JsonOutputFormat.Json)) shouldBe original
    }
  }

  "the document" should {
    "carry over the name and description" in {
      val schema = importOf(ossie("""
        |description: A demo ontology.
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """))
      schema.name shouldBe "spec"
      schema.description shouldBe Some(PlainText("A demo ontology."))
    }

    "keep the order of the concepts" in {
      val sv = reimport(ossie("""
        |ontology:
        |  - concept: Zebra
        |    type: EntityType
        |  - concept: Apple
        |    type: EntityType
        """))
      sv.sortedClasses.map(_.name) shouldBe Seq("Zebra", "Apple")
    }

    "read the keys of either Ossie version the same way" in {
      val generator = OssieGenerator(using schemaOf(severalKinds))
      def imported(version: OssieVersion) =
        importOf(generator.serialize(OssieGeneratorOptions(ossieVersion = version)))
      imported(OssieVersion.V0_3_0Dev0_2) shouldBe imported(OssieVersion.V0_3_0Dev0)
    }

    "refuse a document with both `ontology` and `concepts`" in {
      val thrown = intercept[RuntimeException](importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |concepts:
        |  - name: Other
        |    type: EntityType
        """)))
      thrown.getMessage should include("either `ontology` or `concepts`, not both")
    }

    "invent a schema id, since an Ossie ontology has none" in {
      importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)).id.original shouldBe "https://example.org/spec"
    }

    "use the schema id the caller asked for instead" in {
      val schema = OssieImporter().importSchemaFromString(
        ossie("""
          |ontology:
          |  - concept: Thing
          |    type: EntityType
          """),
        OssieImporterOptions(schemaId = Some("https://example.com/mine")),
      )
      schema.id.original shouldBe "https://example.com/mine"
    }

    "import the LinkML types, so that the ranges it writes resolve" in {
      val schema = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """))
      schema.imports.map(_.original) shouldBe Seq("https://w3id.org/linkml/types")
      schema.prefixes.keys should contain("linkml")
    }

    "put ai_context back where the generator reads it from" in {
      val schema = importOf(ossie("""
        |ai_context:
        |  instructions: Prefer the full name.
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """))
      val extension = schema.extensions("ai_context")
      extension.extensionTag shouldBe Uri("https://example.org/spec/ai_context")
      extension.extensionValue.value should include("instructions: Prefer the full name.")
    }

    "build a schema with ai_context that is valid without writing it first" in {
      val schema = importOf(ossie("""
        |ai_context:
        |  instructions: Prefer the full name.
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """))
      val imports = SchemaView.loadImports(schema).fold(e => fail(e.toString), identity)
      SchemaView(imports.prepended(schema)).validationProblems shouldBe empty
    }

    "load as it was imported, with the LinkML types" in {
      val schema = OssieImporter().importSchema(stream(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)))
      val sv = OssieImporter().load(schema).fold(e => fail(e.toString), identity)
      sv.root shouldBe schema
      sv.types.keySet should contain("string")
    }

    "serialize as JSON when asked to" in {
      val json = OssieImporter().serialize(
        stream(ossie("""
          |ontology:
          |  - concept: Thing
          |    type: EntityType
          """)),
        OssieImporterOptions(format = JsonOutputFormat.Json),
      )
      json should startWith("{")
      json should include("\"name\": \"spec\"")
    }

    "produce a schema that has nothing wrong with it" in {
      reimport(yamlOf(severalKinds)).validationProblems shouldBe empty
    }
  }

  "reading from a stream" should {
    "decode UTF-8 across the read buffer" in {
      val long = "łąka🎸" * 2000
      val schema = OssieImporter().importSchema(stream(ossie(s"""
        |description: "$long"
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)))
      schema.description shouldBe Some(PlainText(long))
    }

    "not close the stream it was handed" in {
      var closed = false
      val document = ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)
      val in = new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)) {
        override def close(): Unit = closed = true
      }
      OssieImporter().importSchema(in)
      closed shouldBe false
    }
  }

  "concepts" should {
    "make a class out of an EntityType" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Book
        |    type: EntityType
        |    description: A book.
        """)).classes("Book")
      cls.description shouldBe Some(PlainText("A book."))
    }

    "make an enum out of a ValueType that lists the values it allows" in {
      val e = importOf(ossie("""
        |ontology:
        |  - concept: Status
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - Status IN ('ALIVE', 'DEAD')
        """)).enums("Status")
      e.permissibleValues.keys.toSeq shouldBe Seq("ALIVE", "DEAD")
      e.permissibleValues("ALIVE").text shouldBe "ALIVE"
    }

    "make an enum out of a ValueType that allows values with == and OR" in {
      importOf(ossie("""
        |ontology:
        |  - concept: CancelationCode
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - CancelationCode == 'A' OR CancelationCode == 'B' OR CancelationCode == 'C'
        """)).enums("CancelationCode").permissibleValues.keys.toSeq shouldBe Seq("A", "B", "C")
    }

    "read keywords in any case, and comparisons with = as well as ==" in {
      val enums = importOf(ossie("""
        |ontology:
        |  - concept: Lower
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - Lower in ('a', 'b')
        |  - concept: Sql
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - Sql = 'x' or Sql = 'y'
        """)).enums
      enums("Lower").permissibleValues.keys.toSeq shouldBe Seq("a", "b")
      enums("Sql").permissibleValues.keys.toSeq shouldBe Seq("x", "y")
    }

    "unescape a doubled apostrophe in a permissible value" in {
      importOf(ossie("""
        |ontology:
        |  - concept: Kind
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - Kind IN ('it''s')
        """)).enums("Kind").permissibleValues.keys.toSeq shouldBe Seq("it's")
    }

    "make a named type out of a ValueType that does not" in {
      val t = importOf(ossie("""
        |ontology:
        |  - concept: SmallInt
        |    type: ValueType
        |    extends: [Integer]
        |    requires:
        |      - SmallInt >= 1
        """)).types("SmallInt")
      t.typeof shouldBe Some(Reference("integer"))
      t.minimumValue.map(_.value) shouldBe Some("1")
    }

    "read a strict bound on an integer value type as an inclusive one" in {
      val types = importOf(ossie("""
        |ontology:
        |  - concept: NrSeats
        |    type: ValueType
        |    extends: [Integer]
        |    requires:
        |      - NrSeats > 0
        |  - concept: FewSeats
        |    type: ValueType
        |    extends: [NrSeats]
        |    requires:
        |      - 10 > FewSeats
        """)).types
      types("NrSeats").minimumValue.map(_.value) shouldBe Some("1")
      types("FewSeats").maximumValue.map(_.value) shouldBe Some("9")
    }

    "base a value type on text when it extends nothing LinkML knows" in {
      importOf(ossie("""
        |ontology:
        |  - concept: Mystery
        |    type: ValueType
        """)).types("Mystery").typeof shouldBe Some(Reference("string"))
    }

    "read the last of the extends as is_a and the rest as mixins" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Mixed
        |    type: EntityType
        |  - concept: Base
        |    type: EntityType
        |  - concept: Sub
        |    type: EntityType
        |    extends: [Mixed, Base]
        """)).classes("Sub")
      cls.isA shouldBe Some(Reference("Base"))
      cls.mixins shouldBe Seq(Reference("Mixed"))
    }

    "normalize a concept name, keeping the original spelling as the class' alias" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: HTTPThing
        |    type: EntityType
        """)).classes("HttpThing")
      cls.name shouldBe "HttpThing"
      cls.alias shouldBe Some("HTTPThing")
    }

    "leave the alias off a concept name that normalizing did not change" in {
      importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)).classes("Thing").alias shouldBe None
    }

    "not give back a concept name that normalizing changed" in {
      val ontology = ossie("""
        |ontology:
        |  - concept: HTTPThing
        |    type: EntityType
        |  - concept: HTTPStatus
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - HTTPStatus IN ('OK')
        """)
      importOf(ontology).enums.keys.toSeq shouldBe Seq("HttpStatus")
      val out = OssieGenerator(using reimport(ontology)).serialize()
      out should include("concept: HttpThing")
      out should include("concept: HttpStatus")
    }

    "give a concept with a non-ASCII name a key, and its name back" in {
      for name <- Seq("實際重量", "東京都", "고객") do {
        val ontology = ossie(s"""
          |ontology:
          |  - concept: $name
          |    type: EntityType
          |  - concept: ${name}コード
          |    type: ValueType
          |    extends: [String]
          |    requires:
          |      - ${name}コード IN ('赤', 'blue')
          """)
        val sv = reimport(ontology)
        sv.validationProblems shouldBe empty
        sv.root.classes.values.map(_.alias).toSeq shouldBe Seq(Some(name))
        sv.root.enums.values.head.permissibleValues.keys.toSeq shouldBe Seq("u8d64", "blue")
        val out = OssieGenerator(using sv).generate()
        out.ontology.map(_.concept.verbatim) shouldBe Seq(name, name + "コード")
        out.ontology.last.requires shouldBe Seq(s"\"${name}コード\" IN ('赤', 'blue')")
      }
    }

    "import and export `C`, `C++` and `C#` as different names" in {
      val names = Seq("C", "C++", "C#")
      val ontology = ossie(s"""
        |ontology:
        |${names.map(n => s"  - concept: '$n'\n    type: EntityType").mkString("\n")}
        |  - concept: Language
        |    type: ValueType
        |    extends: [String]
        |    requires:
        |      - Language IN ('C', 'C++', 'C#')
        """)
      val sv = reimport(ontology)
      sv.validationProblems shouldBe empty
      sv.root.classes.keys.toSeq shouldBe Seq("C", "Cu002bu002b", "Cu0023")
      sv.enums("Language").aliasedNames shouldBe names
      val out = OssieGenerator(using sv).generate()
      out.ontology.map(_.concept.verbatim) shouldBe names :+ "Language"
      out.ontology.last.requires shouldBe Seq("Language IN ('C', 'C++', 'C#')")
    }

    "refuse two concepts that differ only in naming style" in {
      val thrown = intercept[RuntimeException](importOf(ossie("""
        |ontology:
        |  - concept: HTTPThing
        |    type: EntityType
        |  - concept: HttpThing
        |    type: EntityType
        """)))
      thrown.getMessage should include("HttpThing")
    }
  }

  "relationships" should {
    "refuse two relationships of a concept that differ only in naming style" in {
      val thrown = intercept[RuntimeException](importOf(ossie("""
        |ontology:
        |  - concept: Order
        |    type: EntityType
        |    relationships:
        |      - name: orderDate
        |        roles: [{concept: Date}]
        |        verbalizes: ['{Order} was placed on {Date}']
        |      - name: order_date
        |        roles: [{concept: String}]
        |        verbalizes: ['{Order} has {String}']
        """)))
      thrown.getMessage should include("orderDate and order_date would both become 'order_date'")
    }

    "become attributes, with the built-in ranges mapped back" in {
      val attributes = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    relationships:
        |      - name: s
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} s {String}']
        |      - name: n
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} n {Integer}']
        |      - name: when
        |        roles: [{concept: DateTime}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} when {DateTime}']
        """)).classes("Thing").attributes
      attributes("s").range shouldBe Some(Reference("string"))
      attributes("n").range shouldBe Some(Reference("integer"))
      attributes("when").range shouldBe Some(Reference("datetime"))
    }

    "make the concept the domain, since it plays the first role" in {
      attributeOf(
        """
        |      - name: homepage
        |        iri: https://example.org/homepage
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} homepage {String}']
        """,
        "homepage",
      ).domain shouldBe Some(Reference("Thing"))
    }

    "snake_case the slot name and keep the original as an alias" in {
      val slot = attributeOf(
        """
        |      - name: fullName
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} full name {String}']
        """,
        "full_name",
      )
      slot.alias shouldBe Some("fullName")
    }

    "leave the alias off when the name needs no changing" in {
      attributeOf(
        """
        |      - name: full_name
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} full name {String}']
        """,
        "full_name",
      ).alias shouldBe None
    }

    "rank the attributes in the order the relationships were written" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    relationships:
        |      - name: zzz
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} zzz {String}']
        |      - name: aaa
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} aaa {String}']
        """)).classes("Thing")
      cls.attributes.values.map(s => s.name -> s.rank).toSeq shouldBe
        Seq("zzz" -> Some(1), "aaa" -> Some(2))
    }

    "read the verbalization's phrase as the title" in {
      attributeOf(
        """
        |      - name: full_name
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} has official name {String}']
        """,
        "full_name",
      ).title shouldBe Some(PlainText("has official name"))
    }

    "leave the title off when the phrase is just the name" in {
      attributeOf(
        """
        |      - name: full_name
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} full name {String}']
        """,
        "full_name",
      ).title shouldBe None
    }

    "read the phrase of a self-referencing relationship, past the role name" in {
      attributeOf(
        """
        |      - name: parent_of
        |        roles: [{concept: Thing, name: parent_of}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} is the parent of {Thing:parent_of}']
        """,
        "parent_of",
      ).title shouldBe Some(PlainText("is the parent of"))
    }

    "read a missing multiplicity as multivalued" in {
      attributeOf(
        """
        |      - name: many
        |        roles: [{concept: String}]
        |        verbalizes: ['{Thing} many {String}']
        """,
        "many",
      ).multivalued shouldBe true
    }

    "read the concept's requires as the slots it makes mandatory" in {
      val attributes = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    requires:
        |      - Thing.name
        |    relationships:
        |      - name: name
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} name {String}']
        |      - name: nickname
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} nickname {String}']
        """)).classes("Thing").attributes
      attributes("name").required shouldBe true
      attributes("nickname").required shouldBe false
    }

    "read the bounds and the pattern off a relationship's requires" in {
      val slot = attributeOf(
        """
        |      - name: n
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - Integer >= -1
        |          - Integer <= 10
        |          - REGEXP_LIKE(Integer, '^[0-9]+$')
        |        verbalizes: ['{Thing} n {Integer}']
        """,
        "n",
      )
      slot.minimumValue.map(_.value) shouldBe Some("-1")
      slot.maximumValue.map(_.value) shouldBe Some("10")
      slot.pattern shouldBe Some("^[0-9]+$")
    }

    "read a strict bound on an integer role as an inclusive one" in {
      attributeOf(
        """
        |      - name: n
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - Integer < 10
        |        verbalizes: ['{Thing} n {Integer}']
        """,
        "n",
      ).maximumValue.map(_.value) shouldBe Some("9")
    }

    "warn about a strict bound on anything but an integer" in {
      val result = OssieImporter().importWithWarnings(stream(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    relationships:
        |      - name: x
        |        roles: [{concept: Decimal}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - Decimal > 0
        |        verbalizes: ['{Thing} x {Decimal}']
        |""")))
      result.schema.classes("Thing").attributes("x").minimumValue shouldBe None
      result.warnings shouldBe Seq(
        "Expression that is not supported by the importer yet (1): Thing.x: Decimal > 0",
      )
    }

    "keep a bound that is not a number as the string it was" in {
      val slot = attributeOf(
        """
        |      - name: when
        |        roles: [{concept: Date}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - Date >= '2020-01-01'
        |        verbalizes: ['{Thing} when {Date}']
        """,
        "when",
      )
      slot.minimumValue.flatMap(Literal.fromLinkml) shouldBe Some(Literal.Text("2020-01-01"))
    }

    "ignore an expression in a shape it did not write" in {
      val slot = attributeOf(
        """
        |      - name: n
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - Integer <> 3
        |          - IntegerX >= 5
        |          - COUNT(Integer) > 1
        |        verbalizes: ['{Thing} n {Integer}']
        """,
        "n",
      )
      slot.minimumValue shouldBe None
      slot.maximumValue shouldBe None
      slot.pattern shouldBe None
    }

    "read the constraints over a role's name when it has one" in {
      val slot = attributeOf(
        """
        |      - name: parent_of
        |        roles: [{concept: Thing, name: parent_of}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - REGEXP_LIKE(parent_of, '^x')
        |        verbalizes: ['{Thing} parent of {Thing:parent_of}']
        """,
        "parent_of",
      )
      slot.pattern shouldBe Some("^x")
    }

    "make a relationship with two roles a class, held in a dictionary keyed by the first" in {
      val schema = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    relationships:
        |      - name: between
        |        roles: [{concept: String}, {concept: Integer}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} between {String} and {Integer}']
        |"""))
      val slot = schema.classes("Thing").attributes("between")
      slot.range shouldBe Some(Reference("ThingBetween"))
      (slot.multivalued, slot.inlined, slot.inlinedAsList) shouldBe (true, true, false)
      val cls = schema.classes("ThingBetween")
      cls.representsRelationship shouldBe true
      cls.aliases.map(_.plain) shouldBe Seq("Thing between String and Integer")
      val ends =
        cls.attributes.values.map(s => (s.name, s.range.map(_.value), s.relationalRole, s.key))
      ends shouldBe Seq(
        ("string", Some("string"), Some(RelationalRoleEnum.OtherRole), true),
        ("integer", Some("integer"), Some(RelationalRoleEnum.Object), false),
      )
    }

    "hold a relationship with more roles in a list, and warn about its multiplicity" in {
      val result = OssieImporter().importWithWarnings(stream(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    relationships:
        |      - name: sold
        |        roles: [{concept: Thing, name: buyer}, {concept: Date}, {concept: Decimal}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} sold to {Thing:buyer} on {Date} for {Decimal}']
        |""")))
      val slot = result.schema.classes("Thing").attributes("sold")
      (slot.multivalued, slot.inlinedAsList) shouldBe (true, true)
      result.schema.classes("ThingSold").attributes.keys.toSeq shouldBe
        Seq("buyer", "date", "decimal")
      result.warnings shouldBe Seq(
        "Multiplicity of a relationship with several roles (1): Thing.sold: ManyToOne",
      )
    }

    /** The relational roles of the slots of `PersonRel`. */
    def roles(rel: String): Seq[(String, Option[RelationalRoleEnum])] = {
      val schema = importOf(ossie(s"""
        |ontology:
        |  - concept: Person
        |    type: EntityType
        |    relationships:
        |      - name: rel
        |        $rel
        |  - concept: Movie
        |    type: EntityType
        |  - concept: Award
        |    type: EntityType
        |"""))
      schema.classes("PersonRel").attributes.values.map(s => s.name -> s.relationalRole).toSeq
    }

    "make the only entity role the object, and the other roles properties" in {
      roles("""roles: [{concept: Person, name: other}, {concept: Date}]
        |        verbalizes: ['{Person} knows {Person:other} since {Date}']""") shouldBe
        Seq("other" -> Some(RelationalRoleEnum.Object), "date" -> None)
    }

    "make the last role the object if two or more roles are entities" in {
      roles("""roles: [{concept: Movie}, {concept: Award}, {concept: Date}]
        |        verbalizes: ['{Person} nominated for {Movie} and {Award} in {Date}']""") shouldBe
        Seq(
          "movie" -> Some(RelationalRoleEnum.OtherRole),
          "award" -> Some(RelationalRoleEnum.OtherRole),
          "date" -> Some(RelationalRoleEnum.Object),
        )
    }

    "keep Any a role, as it can hold entities" in {
      roles("""roles: [{concept: Movie}, {concept: Any}]
        |        verbalizes: ['{Person} rel {Movie} and {Any}']""") shouldBe
        Seq(
          "movie" -> Some(RelationalRoleEnum.OtherRole),
          "any" -> Some(RelationalRoleEnum.Object),
        )
    }

    "rename a property named subject, so that it does not become the subject" in {
      val ontology = ossie("""
        |ontology:
        |  - concept: Person
        |    type: EntityType
        |    relationships:
        |      - name: rel
        |        roles: [{concept: String, name: subject}, {concept: Movie}]
        |        verbalizes: ['{Person} rel {String:subject} and {Movie}']
        |  - concept: Movie
        |    type: EntityType
        """)
      importOf(ontology).classes("PersonRel").attributes("subject_2").alias shouldBe
        Some("subject")
      val back = OssieGenerator(using reimport(ontology)).generate()
      back.ontology.map(_.concept.verbatim) shouldBe Seq("Person", "Movie")
      relationship(back, "Person", "rel").roles shouldBe
        Seq(Role(ConceptName("String"), Some(SourceName("subject"))), Role(ConceptName("Movie")))
    }

    "make a relationship with no roles at all a single yes/no value" in {
      val slot = attributeOf(
        """
        |      - name: blocked
        |        verbalizes: ['{Thing} is blocked']
        """,
        "blocked",
      )
      slot.range shouldBe Some(Reference("boolean"))
      slot.multivalued shouldBe false
      slot.title.map(_.plain) shouldBe Some("is blocked")
    }

    "keep the verbalizations after the first as aliases, without braces" in {
      attributeOf(
        """
        |      - name: owner
        |        roles: [{concept: Thing}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} is owned by {Thing:owner}', '{Thing:owner} owns {Thing}']
        """,
        "owner",
      ).aliases.map(_.plain) shouldBe Seq("Thing:owner owns Thing")
    }

    "pass an unknown concept through, so that schema validation reports it" in {
      attributeOf(
        """
        |      - name: x
        |        roles: [{concept: NeverDeclared}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} x {NeverDeclared}']
        """,
        "x",
      ).range shouldBe Some(Reference("NeverDeclared"))
    }

    "not take an unknown concept for the element that has its name" in {
      val parent = "    extends: [%s]"
      val role = """    relationships:
        |      - name: x
        |        roles: [{concept: %s}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} x {%s}']"""
      for
        (declared, unknown) <- Seq("重量" -> "U91cdu91cf", "some thing" -> "SomeThing")
        use <- Seq(parent, role)
        thingFirst <- Seq(true, false)
      do {
        val thing = "  - concept: Thing\n    type: EntityType\n" + use.replace("%s", unknown) + "\n"
        val other = s"  - concept: $declared\n    type: EntityType\n"
        val concepts = if thingFirst then thing + other else other + thing
        val error = the[SchemaConversionException] thrownBy
          importOf(ossie("\nontology:\n" + concepts))
        error.getMessage should include(s"the concept '$unknown' but doesn't declare it")
        error.getMessage should include(s"the concept '$declared'")
      }
    }
  }

  "global identifiers" should {
    "carry the prefixes over, after linkml" in {
      importOf(ossie("""
        |prefixes:
        |  foaf: http://xmlns.com/foaf/0.1/
        |  org: http://www.w3.org/ns/org#
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)).prefixes.values.toSeq.map(p => p.prefixPrefix -> p.prefixReference.original) shouldBe
        Seq(
          "linkml" -> "https://w3id.org/linkml/",
          "foaf" -> "http://xmlns.com/foaf/0.1/",
          "org" -> "http://www.w3.org/ns/org#",
        )
    }

    "give a relationship without an iri a URI with its concept in it, as Ossie names it" in {
      val classes = importOf(ossie("""
        |ontology:
        |  - concept: Person
        |    type: EntityType
        |    relationships:
        |      - name: name
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Person} has name {String}']
        |  - concept: Car
        |    type: EntityType
        |    relationships:
        |      - name: name
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Car} has name {Integer}']
        """)).classes
      classes("Person").attributes("name").slotUri shouldBe
        Some(Uri("https://example.org/spec/Person.name"))
      classes("Car").attributes("name").slotUri shouldBe
        Some(Uri("https://example.org/spec/Car.name"))
    }

    "put each iri where LinkML keeps the element's URI, expanding a QName" in {
      val schema = importOf(ossie("""
        |prefixes:
        |  foaf: http://xmlns.com/foaf/0.1/
        |ontology:
        |  - concept: Agent
        |    type: EntityType
        |    iri: foaf:Agent
        |    relationships:
        |      - name: homepage
        |        iri: foaf:homepage
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ["{Agent} homepage {String}"]
        |  - concept: Status
        |    type: ValueType
        |    iri: http://www.w3.org/ns/org#Status
        |    extends: [String]
        |    requires:
        |      - Status IN ('OK')
        """))
      schema.classes("Agent").classUri shouldBe Some(Uri("http://xmlns.com/foaf/0.1/Agent"))
      schema.classes("Agent").attributes("homepage").slotUri shouldBe
        Some(Uri("http://xmlns.com/foaf/0.1/homepage"))
      schema.enums("Status").enumUri shouldBe Some(Uri("http://www.w3.org/ns/org#Status"))
      // The schema declares `foaf`, so the URIs are written as CURIEs
      val written = OssieImporter().serializeSchema(schema, JsonOutputFormat.Yaml)
      written should include("class_uri: foaf:Agent")
      written should include("slot_uri: foaf:homepage")
    }

    "make a value type's iri the uri of the type" in {
      val t = importOf(ossie("""
        |ontology:
        |  - concept: Year
        |    type: ValueType
        |    iri: http://www.w3.org/2001/XMLSchema#gYear
        |    extends: [Integer]
        """)).types("Year")
      t.typeUri shouldBe Some(Uri("http://www.w3.org/2001/XMLSchema#gYear"))
    }

    "write out in full a QName over a linkml prefix that means something else" in {
      val schema = importOf(ossie("""
        |prefixes:
        |  linkml: http://other.org/
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    iri: linkml:Thing
        """))
      schema.classes("Thing").classUri shouldBe Some(Uri("http://other.org/Thing"))
      schema.prefixes("linkml").prefixReference.original shouldBe "https://w3id.org/linkml/"
    }

    "produce a schema that has nothing wrong with it" in {
      reimport(yamlOf(globalIdentifiers)).validationProblems shouldBe empty
    }

    "expand a QName over a prefix of the LinkML metamodel that the ontology doesn't declare" in {
      val schema = importOf(ossie("""
        |ontology:
        |  - concept: Concept
        |    type: EntityType
        |    iri: skos:Concept
        """))
      schema.classes("Concept").classUri shouldBe
        Some(Uri("http://www.w3.org/2004/02/skos/core#Concept"))
      OssieImporter().serializeSchema(schema, JsonOutputFormat.Yaml) should include(
        "class_uri: skos:Concept",
      )
    }

    "keep an iri with an undeclared prefix as a full IRI" in {
      importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    iri: acme:Thing
        """)).classes("Thing").classUri shouldBe Some(Uri("acme:Thing"))
    }

    "refuse an iri that is neither a full IRI nor a QName" in {
      Seq("Person", "John Doe", "http://example.org/d[1]").foreach { iri =>
        withClue(iri) {
          (the[RuntimeException] thrownBy importOf(ossie(s"""
            |ontology:
            |  - concept: Thing
            |    type: EntityType
            |    iri: $iri
            """))).getMessage shouldBe
            s"The iri '$iri' is neither a full IRI nor a QName with a declared prefix"
        }
      }
    }

    "refuse a prefix namespace that isn't a valid IRI" in {
      (the[RuntimeException] thrownBy importOf(ossie("""
        |prefixes:
        |  ex: http://example.org/a[1]/
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """))).getMessage shouldBe
        "The namespace 'http://example.org/a[1]/' of the prefix 'ex' isn't a valid IRI"
    }
  }

  "the Any concept" should {
    "become a linkml:Any class when something refers to it" in {
      val schema = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    relationships:
        |      - name: whatever
        |        roles: [{concept: Any}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} whatever {Any}']
        """))
      schema.classes("Any").classUri.map(_.original) shouldBe Some("https://w3id.org/linkml/Any")
      schema.classes("Thing").attributes("whatever").range shouldBe Some(Reference("Any"))
    }

    "stay out of the schema when nothing refers to it" in {
      importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        """)).classes.keys should not contain "Any"
    }

    "give a value type over it a base LinkML does not know, rather than narrowing it" in {
      val t = importOf(ossie("""
        |ontology:
        |  - concept: Whatever
        |    type: ValueType
        |    extends: [Any]
        """)).types("Whatever")
      t.typeof shouldBe None
      t.base shouldBe Some("Any")
      t.typeUri.map(_.original) shouldBe Some("https://w3id.org/linkml/Any")
    }

    "keep the iri of a value type over it" in {
      importOf(ossie("""
        |prefixes:
        |  ex: https://example.org/
        |ontology:
        |  - concept: Whatever
        |    type: ValueType
        |    extends: [Any]
        |    iri: ex:Whatever
        """)).types("Whatever").typeUri.map(_.original) shouldBe
        Some("https://example.org/Whatever")
    }

    "drop it from an entity type's extends, where it says nothing" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    extends: [Any]
        """)).classes("Thing")
      cls.isA shouldBe None
      cls.mixins shouldBe empty
    }

    "produce a schema that has nothing wrong with it" in {
      reimport(ossie("""
        |ontology:
        |  - concept: Whatever
        |    type: ValueType
        |    extends: [Any]
        |  - concept: Thing
        |    type: EntityType
        |    extends: [Any]
        |    identify_by: [key]
        |    relationships:
        |      - name: key
        |        roles: [{concept: Any}]
        |        multiplicity: OneToOne
        |        verbalizes: ['{Thing} key {Any}']
        |      - name: val
        |        roles: [{concept: Whatever}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Thing} val {Whatever}']
        """)).validationProblems shouldBe empty
    }
  }

  "identifiers" should {
    "make a single one-to-one identify_by into an identifier slot" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Person
        |    type: EntityType
        |    identify_by: [id]
        |    relationships:
        |      - name: id
        |        roles: [{concept: String}]
        |        multiplicity: OneToOne
        |        verbalizes: ['{Person} id {String}']
        """)).classes("Person")
      cls.attributes("id").identifier shouldBe true
      cls.uniqueKeys shouldBe empty
    }

    "make a compound identify_by into a unique key" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: OrderLine
        |    type: EntityType
        |    identify_by: [order, nr]
        |    relationships:
        |      - name: order
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{OrderLine} order {String}']
        |      - name: nr
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{OrderLine} nr {Integer}']
        """)).classes("OrderLine")
      cls.attributes.values.map(_.identifier) should contain only false
      cls.uniqueKeys.values.head.uniqueKeySlots shouldBe Seq(Reference("order"), Reference("nr"))
    }

    "fall back to a unique key when the identifying role is not a value" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Passport
        |    type: EntityType
        |  - concept: Person
        |    type: EntityType
        |    identify_by: [passport]
        |    relationships:
        |      - name: passport
        |        roles: [{concept: Passport}]
        |        multiplicity: OneToOne
        |        verbalizes: ['{Person} passport {Passport}']
        """)).classes("Person")
      cls.attributes("passport").identifier shouldBe false
      cls.uniqueKeys.values.head.uniqueKeySlots shouldBe Seq(Reference("passport"))
    }

    "fall back to a unique key when the identifying role is Any" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Thing
        |    type: EntityType
        |    identify_by: [key]
        |    relationships:
        |      - name: key
        |        roles: [{concept: Any}]
        |        multiplicity: OneToOne
        |        verbalizes: ['{Thing} key {Any}']
        """)).classes("Thing")
      cls.attributes("key").identifier shouldBe false
      cls.uniqueKeys.values.head.uniqueKeySlots shouldBe Seq(Reference("key"))
    }

    "leave an inherited identifier to the supertype that declares it" in {
      val cls = importOf(ossie("""
        |ontology:
        |  - concept: Base
        |    type: EntityType
        |    identify_by: [id]
        |    relationships:
        |      - name: id
        |        roles: [{concept: String}]
        |        multiplicity: OneToOne
        |        verbalizes: ['{Base} id {String}']
        |  - concept: Sub
        |    type: EntityType
        |    extends: [Base]
        |    identify_by: [id]
        """)).classes("Sub")
      cls.attributes shouldBe empty
      cls.uniqueKeys shouldBe empty
    }
  }

  "what cannot be imported" should {
    "be listed, grouped by kind" in {
      val result = OssieImporter().importWithWarnings(stream(ossie("""
        |requires:
        |  - Person.age >= 0
        |ontology_mappings:
        |  - name: warehouse
        |    semantic_model: {}
        |    concept_mappings: []
        |ontology:
        |  - concept: Person
        |    type: EntityType
        |    requires:
        |      - Person.name
        |      - Person.nickname
        |      - NOT (Person.name)
        |    derived_by:
        |      - SELECT * FROM people
        |    relationships:
        |      - name: name
        |        roles: [{concept: String}]
        |        multiplicity: ManyToOne
        |        verbalizes: ['{Person} has name {String}']
        |      - name: age
        |        roles: [{concept: Integer}]
        |        multiplicity: ManyToOne
        |        requires:
        |          - Integer >= 0
        |          - Integer >= 1
        |          - Integer <> 5
        |        verbalizes: ['{Person} has age {Integer}']
        |      - name: marriedTo
        |        roles: [{concept: Person, name: spouse}, {concept: Date}]
        |        verbalizes: ['{Person} is married to {Person:spouse}']
        |  - concept: Code
        |    type: ValueType
        |    extends: [String, Integer]
        |    requires:
        |      - Code IN ('A', 'B')
        |      - REGEXP_LIKE(Code, '^[A-Z]$')
        |""")))
      result.schema.classes("Person").attributes("name").required shouldBe true
      result.schema.classes("Person").attributes("age").minimumValue.map(_.value) shouldBe
        Some("0")
      result.warnings shouldBe Seq(
        "Ontology-wide expression that is not supported by the importer yet (1): " +
          "Person.age >= 0",
        "Ontology mapping, which is not read (1): warehouse",
        "Expression that cannot be read (2): Person: NOT (Person.name); Person.age: Integer <> 5",
        "Expression that is not supported by the importer yet (3): Person: Person.nickname; " +
          "Person.age: Integer >= 1; Code: Code IN ('A', 'B')",
        "Derivation (`derived_by`), which is not read (1): Person: SELECT * FROM people",
        "Parent of a value type after the first, inexpressible in LinkML as a type has only one " +
          "(1): Code: Integer",
      )
    }

    "be nothing for an ontology the generator wrote" in {
      for c <- OssieCases.all do
        withClue(c.label) {
          OssieImporter().importWithWarnings(stream(yamlOf(c))).warnings shouldBe empty
        }
    }

    "come with the schema in the bindings' result" in {
      val result = OssieImporter().importResult(stream(ossie("""
        |ontology:
        |  - concept: Code
        |    type: ValueType
        |    requires: [Code LIKE 'A%']
        |""")))
      result.warnings shouldBe Seq("Expression that cannot be read (1): Code: Code LIKE 'A%'")
      result.schema should include("Code")
    }
  }

  "the YAML" should {
    "allow a single-entry mapping inside a flow sequence" in {
      val schema = importOf(ossie("""
        |ontology:
        |  - concept: LineNr
        |    type: ValueType
        |    extends: [ Integer ]
        |  - concept: Line
        |    type: EntityType
        |    relationships:
        |      - name: nr
        |        roles: [ concept: LineNr ]
        |        multiplicity: ManyToOne
        |        verbalizes: [ '{Line} has nr {LineNr}' ]
        |"""))
      schema.classes("Line").attributes("nr").range shouldBe Some(Reference("LineNr"))
    }
  }

  "an unreadable document" should {
    "say so rather than producing a broken schema" in {
      val thrown = intercept[RuntimeException](importOf("name: [unclosed"))
      thrown.getMessage should include("Ossie ontology")
    }
  }
}

object OssieImporterSpec {

  private def stream(ontology: String): InputStream =
    ByteArrayInputStream(ontology.getBytes(StandardCharsets.UTF_8))

  private def importOf(ontology: String): SchemaDefinition =
    OssieImporter().importSchemaFromString(ontology)

  /** A one-off Ossie document, with [[body]] spliced in after the pinned version and a name. */
  private def ossie(body: String): String =
    s"""version: ${OssieOntology.specVersion}
       |name: spec
       |${body.stripMargin}
       |""".stripMargin

  /** The attribute a single relationship on a lone concept turns into. */
  private def attributeOf(relationship: String, name: String): SlotDefinition =
    importOf(ossie(s"""
      |ontology:
      |  - concept: Thing
      |    type: EntityType
      |    relationships:${relationship.stripMargin}
      """)).classes("Thing").attributes(name)

  /** The SchemaView an ontology imports to, by way of the LinkML the importer serializes.
    *
    * We include LinkML ser/des on purpose, because Ossie uses the LinkML metamodel in weird ways
    * that the codec might not support.
    */
  private def reimport(ontology: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(OssieImporter().serialize(stream(ontology))),
    )
}
