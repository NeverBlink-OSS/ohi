package eu.neverblink.linkml.generator.owl

import eu.neverblink.linkml.generator.options.{
  OwlGeneratorOptions,
  OwlMetadataProfile,
  RdfsGeneratorOptions,
  ShaclGeneratorOptions,
}
import eu.neverblink.linkml.generator.owl.Axiom.*
import eu.neverblink.linkml.generator.owl.ClassExpr.*
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.shacl.ShaclGenerator
import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.FullIri
import eu.neverblink.linkml.schemaview.SchemaView
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class OwlGeneratorSpec extends AnyWordSpec, Matchers, OwlFixtures {

  private inline val xsd = "http://www.w3.org/2001/XMLSchema#"
  private def c(local: String) = Named(FullIri(ns + local))

  /** The `Age` type, which has no `uri` of its own, as a datatype of the schema. */
  private val ageRange = DataRange.Datatype(ns + "Age")

  private def datatypesIn(axiom: Axiom): Seq[String] = {
    def range(r: Filler): Seq[String] = r match {
      case DataRange.Datatype(iri) => Seq(iri)
      case DataRange.Restriction(iri, _) => Seq(iri)
      case DataRange.UnionOf(ops) => ops.flatMap(range)
      case DataRange.IntersectionOf(ops) => ops.flatMap(range)
      case AllValuesFrom(_, f) => range(f)
      case SomeValuesFrom(_, f) => range(f)
      case _ => Nil
    }
    axiom match {
      case Declaration(EntityKind.Datatype, iri, _) => Seq(iri)
      case Range(_, r, _) => range(r)
      case SubClassOf(_, sup, _) => range(sup)
      case DatatypeDefinition(_, r, _) => range(r)
      case _ => Nil
    }
  }

  private val personinfo = """
    |classes:
    |  NamedThing:
    |    abstract: true
    |    description: Anything with a name.
    |    attributes:
    |      id:
    |        identifier: true
    |      name:
    |        required: true
    |  Person:
    |    is_a: NamedThing
    |    title: A person
    |    slots:
    |      - age
    |      - friends
    |      - status
    |  Organisation:
    |    is_a: NamedThing
    |    slots:
    |      - members
    |slots:
    |  age:
    |    range: Age
    |  friends:
    |    range: Person
    |    multivalued: true
    |    symmetric: true
    |  members:
    |    range: Person
    |    multivalued: true
    |    minimum_cardinality: 1
    |  status:
    |    range: Status
    |types:
    |  Age:
    |    typeof: integer
    |    minimum_value: 0
    |enums:
    |  Status:
    |    permissible_values:
    |      ALIVE:
    |        description: Living.
    |      DEAD:
    """

  "OwlGenerator" should {

    "declare classes with their parents and restrictions" in {
      val axioms = ontologyOf(personinfo).axioms
      axioms should contain allOf (
        Declaration(EntityKind.Class, ns + "Person"),
        SubClassOf(c("Person"), c("NamedThing")),
        SubClassOf(c("Person"), AllValuesFrom(PropertyRef(ns + "age"), ageRange)),
        SubClassOf(c("Person"), Cardinality(Bound.Max, 1, PropertyRef(ns + "age"))),
        SubClassOf(c("Person"), AllValuesFrom(PropertyRef(ns + "friends"), c("Person"))),
        SubClassOf(c("Organisation"), Cardinality(Bound.Min, 1, PropertyRef(ns + "members"))),
        SubClassOf(c("NamedThing"), Cardinality(Bound.Exact, 1, PropertyRef(ns + "name"))),
        SubClassOf(c("NamedThing"), UnionOf(Seq(c("Person"), c("Organisation")))),
      )
      axioms.collect { case SubClassOf(_, Cardinality(Bound.Min, 0, _, _), _) => () } shouldBe empty
    }

    "make a slot_uri that a slot_usage sets a subproperty of the parent's property" in {
      val axioms = ontologyOf("""
        |classes:
        |  Base:
        |    slots:
        |      - label
        |  Item:
        |    is_a: Base
        |    slot_usage:
        |      label:
        |        slot_uri: https://example.org/alt/newLabel
        |  Alone:
        |    attributes:
        |      note:
        |        slot_uri: https://example.org/alt/note
        |slots:
        |  label:
        |    range: string
        |    required: true
        |""").axioms
      // Item's values of the new property count as values of `label`, which Base requires
      axioms should contain(SubPropertyOf("https://example.org/alt/newLabel", ns + "label"))
      axioms.collect { case s: SubPropertyOf => s } should have size 1
    }

    "state an attribute's domain only when every use of its property has one" in {
      val schema = """
        |classes:
        |  A:
        |    attributes:
        |      label: {domain: A}
        |  B:
        |    attributes:
        |      label: {domain: B}
        |  C:
        |    attributes:
        |      code: {domain: C}
        |  D:
        |    attributes:
        |      code: {}
        """
      val domains = ontologyOf(schema).axioms.collect { case d: Domain => d }
      domains should contain only Domain(ns + "label", UnionOf(Seq(c("A"), c("B"))))
    }

    "describe a built-in datatype only with a type named after it" in {
      val subjects = ontologyOf("""
        |types:
        |  Isbn:
        |    uri: xsd:string
        |    typeof: string
        |    description: The identifier of a book.
        |  dateTimeStamp:
        |    uri: xsd:dateTimeStamp
        |    typeof: datetime
        |    description: A date and time with a time zone.
        """).axioms.collect { case a: AnnotationAssertion => a.subject }
      subjects should contain(xsd + "dateTimeStamp")
      subjects should not contain (xsd + "string")
    }

    "declare a literal identifier as a required property" in {
      val axioms = ontologyOf(personinfo).axioms
      axioms should contain allOf (
        Declaration(EntityKind.DataProperty, ns + "id"),
        SubClassOf(c("NamedThing"), Cardinality(Bound.Exact, 1, PropertyRef(ns + "id"))),
      )
    }

    "declare an IRI identifier as an optional property" in {
      val axioms = ontologyOf("""
        |classes:
        |  Thing:
        |    attributes:
        |      id:
        |        identifier: true
        |        range: uri
        """).axioms
      axioms should contain allOf (
        Declaration(EntityKind.ObjectProperty, ns + "id"),
        SubClassOf(c("Thing"), Cardinality(Bound.Max, 1, PropertyRef(ns + "id"))),
      )
      axioms.collect { case a @ SubClassOf(_, Cardinality(Bound.Min | Bound.Exact, _, _, _), _) =>
        a
      } shouldBe empty
    }

    "declare slots with their range, kind and characteristics" in {
      val axioms = ontologyOf(personinfo).axioms
      axioms should contain allOf (
        Declaration(EntityKind.DataProperty, ns + "age"),
        Range(ns + "age", ageRange),
        Characteristic(ns + "age", PropertyCharacteristic.Functional),
        Declaration(EntityKind.ObjectProperty, ns + "friends"),
        Characteristic(ns + "friends", PropertyCharacteristic.Symmetric),
      )
      axioms should not contain Characteristic(ns + "friends", PropertyCharacteristic.Functional)
    }

    "state no functional or cardinality axioms on transitive slots, their parents and inverses" in {
      val axioms = ontologyOf("""
        |classes:
        |  Part:
        |    slots:
        |      - partOf
        |      - related
        |      - hasPart
        |      - owner
        |slots:
        |  related:
        |    range: Part
        |  partOf:
        |    is_a: related
        |    range: Part
        |    transitive: true
        |  hasPart:
        |    range: Part
        |    inverse: partOf
        |  owner:
        |    range: Part
        |""").axioms
      val nonSimple = Seq("partOf", "related", "hasPart").map(n => FullIri(ns + n))
      nonSimple.foreach { iri =>
        axioms should not contain Characteristic(iri, PropertyCharacteristic.Functional)
      }
      axioms.collect {
        case SubClassOf(_, x: Cardinality, _) if nonSimple.contains(x.property.iri) => x
      } shouldBe empty
      axioms should contain allOf (
        Characteristic(ns + "owner", PropertyCharacteristic.Functional),
        SubClassOf(c("Part"), Cardinality(Bound.Max, 1, PropertyRef(ns + "owner"))),
      )
    }

    "write lengths as xsd:minLength and xsd:maxLength facets" in {
      val axioms = ontologyOf("""
        |slots:
        |  code:
        |    range: string
        |    minimum_length: 2
        |    maximum_length: 5
        |""").axioms
      axioms should contain(
        Range(
          ns + "code",
          DataRange.Restriction(
            xsd + "string",
            Seq(
              FullIri(xsd + "minLength") -> Literal("2", XmlSchema.nonNegativeInteger),
              FullIri(xsd + "maxLength") -> Literal("5", XmlSchema.nonNegativeInteger),
            ),
          ),
        ),
      )
    }

    "use the only member of an any_of without a union, which needs two operands in OWL 2 DL" in {
      val axioms = ontologyOf("""
        |classes:
        |  Command: {}
        |  Query: {}
        |  Robot:
        |    slots:
        |      - target
        |      - level
        |    slot_usage:
        |      target:
        |        any_of:
        |          - range: Command
        |      level:
        |        any_of:
        |          - range: integer
        |slots:
        |  target:
        |    any_of:
        |      - range: Command
        |      - range: Query
        |  level:
        |    any_of:
        |      - range: integer
        |      - range: string
        |""").axioms
      axioms should contain allOf (
        SubClassOf(c("Robot"), AllValuesFrom(PropertyRef(ns + "target"), c("Command"))),
        SubClassOf(
          c("Robot"),
          AllValuesFrom(PropertyRef(ns + "level"), DataRange.Datatype(xsd + "integer")),
        ),
      )
    }

    "declare a type without a uri of its own as a datatype named after it, defined by its constraints" in {
      ontologyOf(personinfo).axioms should contain allOf (
        Declaration(EntityKind.Datatype, ns + "Age"),
        DatatypeDefinition(
          ns + "Age",
          DataRange.Restriction(
            xsd + "integer",
            Seq(FullIri(xsd + "minInclusive") -> Literal("0", XmlSchema.integer)),
          ),
        ),
      )
    }

    "define a type without a uri of its own or constraints as the type it is based on" in {
      ontologyOf("""
        |types:
        |  Code:
        |    typeof: string
        |  ProductCode:
        |    typeof: Code
        |""").axioms should contain allOf (
        DatatypeDefinition(ns + "Code", DataRange.Datatype(xsd + "string")),
        DatatypeDefinition(ns + "ProductCode", DataRange.Datatype(ns + "Code")),
      )
    }

    "declare and define a type with a uri of its own" in {
      ontologyOf("""
        |types:
        |  Percentage:
        |    typeof: float
        |    uri: ex:Percentage
        |    maximum_value: 100
        |""").axioms should contain allOf (
        Declaration(EntityKind.Datatype, ns + "Percentage"),
        DatatypeDefinition(
          ns + "Percentage",
          DataRange.Restriction(
            xsd + "float",
            Seq(FullIri(xsd + "maxInclusive") -> Literal("100", XmlSchema.float)),
          ),
        ),
      )
    }

    "use the title as the label, and write no label without a title" in {
      val axioms = ontologyOf(personinfo).axioms
      val label: FullIri = "http://www.w3.org/2000/01/rdf-schema#label"
      axioms should contain(AnnotationAssertion(ns + "Person", Annotation.text(label, "A person")))
      axioms.collect {
        case a @ AnnotationAssertion(s, Annotation(`label`, _), _) if s == ns + "Organisation" => a
      } shouldBe empty
    }

    "write an annotation value as an IRI only if it is a full IRI" in {
      val axioms = ontologyOf(
        """classes:
          |  Person:
          |    annotations:
          |      ex:related: https://example.org/test/Other
          |      ex:status: ex:draft
          |      ex:sameEntity: did:web:example.com
          |      ex:source: info:doi/10.1000/182
          |      ex:tagged: tag:example.org,2020:a
          |      ex:book: urn:isbn:0451450523
          |""",
      ).axioms
      axioms should contain(
        AnnotationAssertion(ns + "Person", Annotation(ns + "related", Iri(ns + "Other"))),
      )
      axioms should contain(
        AnnotationAssertion(ns + "Person", Annotation.text(ns + "status", "ex:draft")),
      )
      Seq(
        "sameEntity" -> "did:web:example.com",
        "source" -> "info:doi/10.1000/182",
        "tagged" -> "tag:example.org,2020:a",
        "book" -> "urn:isbn:0451450523",
      ).foreach { (property, iri) =>
        axioms should contain(
          AnnotationAssertion(ns + "Person", Annotation(FullIri(ns + property), Iri(iri))),
        )
      }
    }

    "fail on an equals_string value that should be an IRI but isn't a URI" in {
      val error = the[IllegalArgumentException] thrownBy ontologyOf(
        """classes:
          |  Book:
          |    attributes:
          |      author:
          |        range: uriorcurie
          |        equals_string: John Doe
          |""",
      )
      error.getMessage shouldBe
        "The equals_string value 'John Doe' of slot 'author' isn't a valid URI or CURIE"
    }

    "write a text equals_string of a data property with range Any as a literal" in {
      val axioms = ontologyOf(
        """slots:
          |  has_text_value:
          |    implements:
          |      - http://www.w3.org/2002/07/owl#DatatypeProperty
          |    range: Any
          |  has_address_line1:
          |    is_a: has_text_value
          |classes:
          |  Any:
          |    class_uri: linkml:Any
          |  GeneralDeliveryAddress:
          |    slots:
          |      - has_address_line1
          |    slot_usage:
          |      has_address_line1:
          |        equals_string: GENERAL DELIVERY
          |""",
      ).axioms
      val line1: FullIri = ns + "has_address_line1"
      axioms should contain(Declaration(EntityKind.DataProperty, line1))
      axioms should contain(
        SubClassOf(
          c("GeneralDeliveryAddress"),
          HasValue(PropertyRef(line1), Literal("GENERAL DELIVERY", XmlSchema.string)),
        ),
      )
    }

    "write descriptions as rdfs:comment, or as skos:definition when asked" in {
      val schema =
        """classes:
          |  Dog:
          |    description: A good boy.
          |"""
      val comment = Annotation.text("http://www.w3.org/2000/01/rdf-schema#comment", "A good boy.")
      val definition =
        Annotation.text("http://www.w3.org/2004/02/skos/core#definition", "A good boy.")
      ontologyOf(schema).axioms should contain(AnnotationAssertion(ns + "Dog", comment))
      val linkml = OwlGeneratorOptions(metadataProfile = OwlMetadataProfile.Linkml)
      val axioms = ontologyOf(schema, linkml).axioms
      axioms should contain(AnnotationAssertion(ns + "Dog", definition))
      axioms should not contain AnnotationAssertion(ns + "Dog", comment)
    }

    "make an enum a subclass of its parent enums and classes" in {
      val axioms = ontologyOf(
        """classes:
          |  Action: {}
          |enums:
          |  BaseAction:
          |    mixin: true
          |  ConsumeAction:
          |    is_a: Action
          |    mixins: [BaseAction]
          |    permissible_values:
          |      PAUSE:
          |""",
      ).axioms
      axioms should contain allOf (
        SubClassOf(c("ConsumeAction"), c("Action")),
        SubClassOf(c("ConsumeAction"), c("BaseAction")),
      )
    }

    "make an enum the class of its permissible values" in {
      val axioms = ontologyOf(personinfo).axioms
      val alive: FullIri = ns + "Status.ALIVE"
      axioms should contain allOf (
        Declaration(EntityKind.NamedIndividual, alive),
        ClassAssertion(c("Status"), alive),
        EquivalentClasses(Seq(c("Status"), OneOf(Seq(alive, ns + "Status.DEAD")))),
        AnnotationAssertion(
          alive,
          Annotation.text("http://www.w3.org/2000/01/rdf-schema#comment", "Living."),
        ),
      )
    }

    "use the same IRIs as the RDFS and SHACL generators" when {
      for entry <- ModelCatalogue.all do
        s"model '${entry.name}'" in {
          assume(
            entry.name != "anyOfEnums",
            "OWL 2 DL can't have a property that takes both literals and links, so `xsd:integer` " +
              "from SHACL is not in the OWL (not a bug)",
          )
          given SchemaView = entry.model
          val owl = OwlGenerator().ontology()
          val declared = owl.axioms.collect { case Declaration(kind, iri, _) => iri -> kind }
            .groupMap(_._1)(_._2)
          def is(iri: String, kinds: EntityKind*) =
            withClue(s"$iri: ")(
              declared.getOrElse(FullIri(iri), Nil).intersect(kinds) should not be empty,
            )
          val properties =
            Seq(EntityKind.ObjectProperty, EntityKind.DataProperty, EntityKind.AnnotationProperty)
          val linkml = "https://w3id.org/linkml/"

          val rdfs = CollectingRdfSink()
          RdfsGenerator().generate(rdfs, RdfsGeneratorOptions())
          rdfs.triples.foreach {
            case Triple(Iri(s), Rdf.`type`, Rdfs.Class) if !s.startsWith(linkml) =>
              is(s, EntityKind.Class)
            case Triple(Iri(s), Rdf.`type`, Rdf.Property) => is(s, properties*)
            case _ =>
          }

          val shacl = CollectingRdfSink()
          ShaclGenerator().generate(shacl, ShaclGeneratorOptions())
          val datatypes = owl.axioms.flatMap(datatypesIn).toSet
          shacl.triples.foreach {
            case Triple(_, Shacl.targetClass | Shacl.`class`, Iri(c)) if !c.startsWith(linkml) =>
              is(c, EntityKind.Class)
            case Triple(_, Shacl.path, Iri(p)) => is(p, properties*)
            case Triple(_, Shacl.datatype, Iri(d)) if !d.startsWith(linkml) =>
              withClue(s"$d: ") {
                // OWL writes a `langstring` range as rdf:PlainLiteral, which has both kinds of
                // values that SHACL lists for it
                if (d == XmlSchema.string.value || d == Rdf.langString.value)
                  datatypes should contain atLeastOneOf (d, Rdf.get("PlainLiteral").value)
                else datatypes should contain(d)
              }
            case _ =>
          }
          def members(cell: Node): Seq[Node] =
            if cell == Rdf.nil then Nil
            else {
              val own = shacl.triples.filter(_.subj == cell)
              own.filter(_.pred == Rdf.first).map(_.obj) ++
                own.filter(_.pred == Rdf.rest).flatMap(t => members(t.obj))
            }
          shacl.triples.filter(_.pred == Shacl.in).flatMap(t => members(t.obj)).foreach {
            case Iri(v) => is(v, EntityKind.NamedIndividual)
            case _ =>
          }
        }
    }

    "generate all catalogue models without errors" when {
      for entry <- ModelCatalogue.allOptIn do
        s"model '${entry.name}'" in {
          OwlGenerator(using entry.model).serialize() should not be empty
        }
    }
  }
}
