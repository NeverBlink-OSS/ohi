package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.options.ShaclGeneratorOptions
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.rdf.{CollectingRdfSink, RdfUtils}
import eu.neverblink.linkml.schemaview.SchemaIssues
import eu.neverblink.linkml.schemaview.SchemaView
import eu.neverblink.linkml.tests.ModelCatalogue
import org.eclipse.rdf4j.model.{BNode, IRI, Model, Value, ValueFactory}
import org.eclipse.rdf4j.model.impl.{LinkedHashModel, SimpleValueFactory}
import org.eclipse.rdf4j.model.util.Models
import org.eclipse.rdf4j.model.vocabulary.{RDF, RDFS, SHACL}
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.eclipse.rdf4j.sail.shacl.ShaclValidator
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.StringReader
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

class ShaclGeneratorSpec extends AnyWordSpec, Matchers {
  import ShaclGeneratorSpec.skipModels
  given vf: ValueFactory = SimpleValueFactory.getInstance()

  /** Checks that `actual` is `expected`, apart from the IRIs of PropertyShapes, which `expected`
    * can write as blank nodes. The IRIs are checked in their own tests.
    */
  def ttlIsomorphic(actual: String, expected: String): Unit = {
    val ac = withBlankPropertyShapes(Rio.parse(StringReader(actual), RDFFormat.TURTLE))
    val ex = Rio.parse(StringReader(expected), RDFFormat.TURTLE)
    withClue(s"$actual\n\nis not isomorphic to the expected\n\n$expected") {
      Models.isomorphic(ac, ex) shouldBe true
    }
  }

  private def withBlankPropertyShapes(model: Model): Model = {
    val blank = model.filter(null, SHACL.PROPERTY, null).objects().asScala.collect {
      case iri: IRI => iri -> vf.createBNode()
    }.toMap[Value, BNode]
    def swap[A <: Value](v: A): A = blank.getOrElse(v, v).asInstanceOf[A]
    val out = LinkedHashModel()
    model.forEach(st => out.add(swap(st.getSubject), st.getPredicate, swap(st.getObject)))
    out
  }

  "ShaclGenerator" should {
    def loadWithImports(schemaYaml: String): SchemaView =
      SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schemaYaml))

    // Shared part of the schema
    val schemaShared =
      """id: https://neverblink.eu/linkml/shacl/test/
        |name: test
        |imports:
        |  - linkml:types"""

    "classes with basic types" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    tree_root: true
           |    slots:
           |    - some_slot
           |    - some_other_slot
           |    - some_yet_another_slot
           |slots:
           |  some_slot:
           |    range: string
           |  some_other_slot:
           |    range: integer
           |  some_yet_another_slot:
           |    range: boolean
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:integer;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_other_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:boolean;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_yet_another_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "generate counts from the explicit cardinality metaslots" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - exact_slot
           |    - bounded_slot
           |    - overridden_slot
           |slots:
           |  exact_slot:
           |    range: string
           |    multivalued: true
           |    exact_cardinality: 3
           |  bounded_slot:
           |    range: string
           |    multivalued: true
           |    minimum_cardinality: 1
           |    maximum_cardinality: 5
           |  overridden_slot:
           |    range: string
           |    required: true
           |    multivalued: false
           |    minimum_cardinality: 2
           |    maximum_cardinality: 4
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 3;
          |      sh:minCount 3;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/exact_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 5;
          |      sh:minCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/bounded_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 4;
          |      sh:minCount 2;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/overridden_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "generate sh:pattern and inclusive bounds from slots" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - int_slot
           |    - string_slot
           |slots:
           |  int_slot:
           |    range: integer
           |    minimum_value: -1
           |    maximum_value: 10
           |  string_slot:
           |    range: string
           |    pattern: "^[0-9]{3}-[0-9]{4}$$"
           |    minimum_length: 8
           |    maximum_length: 11
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:integer;
          |      sh:maxCount 1;
          |      sh:maxInclusive 10;
          |      sh:minInclusive -1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/int_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:maxLength 11;
          |      sh:minLength 8;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/string_slot>;
          |      sh:pattern "^[0-9]{3}-[0-9]{4}$"
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "take sh:pattern and inclusive bounds from the range type" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - int_slot
           |    - string_slot
           |slots:
           |  int_slot:
           |    range: small_int
           |  string_slot:
           |    range: patterned_string
           |types:
           |  small_int:
           |    base: int
           |    minimum_value: -1
           |    maximum_value: 10
           |  patterned_string:
           |    base: str
           |    pattern: "^[0-9]{3}-[0-9]{4}$$"
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      // The bounds are tagged with the XSD type the base maps to, not the synthetic URI of the
      // custom type, so that a validator can actually compare them.
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype <https://neverblink.eu/linkml/shacl/test/small_int>;
          |      sh:maxCount 1;
          |      sh:maxInclusive 10;
          |      sh:minInclusive -1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/int_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype <https://neverblink.eu/linkml/shacl/test/patterned_string>;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/string_slot>;
          |      sh:pattern "^[0-9]{3}-[0-9]{4}$"
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "prefer the slot's own constraints over the range type's" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - int_slot
           |slots:
           |  int_slot:
           |    range: small_int
           |    minimum_value: 5
           |types:
           |  small_int:
           |    base: int
           |    minimum_value: -1
           |    maximum_value: 10
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      turtle should include("sh:minInclusive 5")
      turtle should not include "sh:minInclusive -1"
      // the type still supplies the bound the slot doesn't override
      turtle should include("sh:maxInclusive 10")
    }

    "not emit bounds for ranges that have no ordering" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - uri_slot
           |slots:
           |  uri_slot:
           |    range: uriorcurie
           |    minimum_value: 1
           |    maximum_value: 10
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      turtle should not include "sh:minInclusive"
      turtle should not include "sh:maxInclusive"
    }

    "generate sh:name, sh:group and rank-based sh:order" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - some_slot
           |    - some_other_slot
           |slots:
           |  contact_info:
           |    title: Contact information
           |    description: Slots describing how to reach someone.
           |    rank: 5
           |  some_slot:
           |    range: string
           |    title: Some Slot
           |    slot_group: contact_info
           |    rank: 2
           |  some_other_slot:
           |    range: integer
           |    rank: 1
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:group <https://neverblink.eu/linkml/shacl/test/contact_info>;
          |      sh:maxCount 1;
          |      sh:name "Some Slot";
          |      sh:nodeKind sh:Literal;
          |      sh:order 2;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:integer;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:order 1;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_other_slot>
          |    ] .
          |
          |<https://neverblink.eu/linkml/shacl/test/contact_info> a sh:PropertyGroup;
          |  rdfs:label "Contact information";
          |  rdfs:comment "Slots describing how to reach someone.";
          |  sh:order 5 .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "order unranked slots after ranked ones" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - unranked_slot
           |    - ranked_slot
           |    - another_unranked_slot
           |slots:
           |  unranked_slot:
           |    range: string
           |  ranked_slot:
           |    range: string
           |    rank: 10
           |  another_unranked_slot:
           |    range: string
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:order 11;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/unranked_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:order 10;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/ranked_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:order 12;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/another_unranked_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "order unranked slots by declaration, own slots first, and only in a class with a rank" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Base:
           |    attributes:
           |      z: {}
           |  Sub:
           |    is_a: Base
           |    attributes:
           |      e: {}
           |      d: {}
           |      c:
           |        rank: 1
           |      b: {}
           |      a: {}
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val model = Rio.parse(StringReader(turtle), RDFFormat.TURTLE)
      def orders(cls: String): Map[String, Option[Int]] =
        model.filter(
          vf.createIRI(s"https://neverblink.eu/linkml/shacl/test/$cls"),
          SHACL.PROPERTY,
          null,
        )
          .objects().asScala.map { shape =>
            val s = shape.asInstanceOf[IRI]
            val path = Models.objectIRI(model.filter(s, SHACL.PATH, null)).get.getLocalName
            path -> Models.objectLiteral(model.filter(s, SHACL.ORDER, null)).toScala.map(_.intValue)
          }.toMap

      orders("Sub") shouldBe Map(
        "c" -> Some(1),
        "e" -> Some(2),
        "d" -> Some(3),
        "b" -> Some(4),
        "a" -> Some(5),
        "z" -> Some(6),
      )
      orders("Base") shouldBe Map("z" -> None)
    }

    "leave out a NodeShape that checks nothing" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Empty: {}
           |  Abstract:
           |    abstract: true
           |  AbstractChild:
           |    abstract: true
           |    is_a: Abstract
           |  WithSlot:
           |    attributes:
           |      a: {}
           |""".stripMargin
      def model(open: Boolean): Model = Rio.parse(
        StringReader(
          RdfUtils.toTurtle(
            ShaclGenerator(using loadWithImports(input)).generate(
              _,
              ShaclGeneratorOptions(open = open),
            ),
          ),
        ),
        RDFFormat.TURTLE,
      )
      def shapes(open: Boolean): Set[String] =
        model(open).filter(null, RDF.TYPE, SHACL.NODE_SHAPE).subjects().asScala
          .map(_.asInstanceOf[IRI].getLocalName).toSet
      // A closed shape with no properties still rejects every property
      shapes(open = false) shouldBe Set("Empty", "WithSlot")
      shapes(open = true) shouldBe Set("WithSlot")
      // A class without a shape still gets its `rdfs:subClassOf`
      val t = "https://neverblink.eu/linkml/shacl/test/"
      model(open = false).contains(
        vf.createIRI(s"${t}AbstractChild"),
        RDFS.SUBCLASSOF,
        vf.createIRI(s"${t}Abstract"),
      ) shouldBe true
    }

    "give no sh:class for classes that data does not state as types" in {
      val input =
        s"""$schemaShared
           |prefixes:
           |  rdf: http://www.w3.org/1999/02/22-rdf-syntax-ns#
           |  rdfs: http://www.w3.org/2000/01/rdf-schema#
           |  owl: http://www.w3.org/2002/07/owl#
           |classes:
           |  List:
           |    class_uri: rdf:List
           |  Resource:
           |    class_uri: rdfs:Resource
           |  Thing:
           |    class_uri: owl:Thing
           |  Literal:
           |    class_uri: rdfs:Literal
           |  Other: {}
           |  Holder:
           |    attributes:
           |      list:
           |        range: List
           |      resource:
           |        range: Resource
           |      thing:
           |        range: Thing
           |      literal:
           |        range: Literal
           |      other:
           |        range: Other
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val model = Rio.parse(StringReader(turtle), RDFFormat.TURTLE)
      def checks(slot: String): Set[String] = {
        val shape = vf.createIRI(s"https://neverblink.eu/linkml/shacl/test/Holder-$slot")
        Set(SHACL.CLASS, SHACL.NODE_KIND_PROP).filter(model.contains(shape, _, null)).map(
          _.getLocalName,
        )
      }
      checks("list") shouldBe Set("nodeKind")
      checks("resource") shouldBe empty
      checks("thing") shouldBe empty
      checks("literal") shouldBe empty
      checks("other") shouldBe Set("class", "nodeKind")
    }

    "declare a shared sh:PropertyGroup only once" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    slots:
           |    - some_slot
           |  SomeOtherClass:
           |    slots:
           |    - some_slot
           |slots:
           |  contact_info: {}
           |  some_slot:
           |    range: string
           |    slot_group: contact_info
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val sink = new CollectingRdfSink
      ShaclGenerator(using schemaView).generate(sink)
      withClue("duplicate triples in the output:") {
        sink.triples.diff(sink.triples.distinct) shouldBe empty
      }
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      "sh:PropertyGroup".r.findAllMatchIn(turtle).size shouldBe 1
      "sh:group ".r.findAllMatchIn(turtle).size shouldBe 2
      // falls back to the slot name when the group slot has no title
      turtle should include("rdfs:label \"contact_info\"")
    }

    "open shapes of classes whose extra_slots allows extra data" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Open:
           |    extra_slots:
           |      allowed: true
           |    attributes:
           |      a: {}
           |  Typed:
           |    extra_slots:
           |      range_expression:
           |        range: string
           |    attributes:
           |      a: {}
           |  ClosedTyped:
           |    extra_slots:
           |      allowed: false
           |      range_expression:
           |        range: string
           |    attributes:
           |      a: {}
           |  OpenChild:
           |    is_a: Open
           |  Plain:
           |    attributes:
           |      a: {}
           |""".stripMargin
      val turtle =
        RdfUtils.toTurtle(
          ShaclGenerator(using loadWithImports(input)).generate(_, ShaclGeneratorOptions()),
        )
      val model = Rio.parse(StringReader(turtle), RDFFormat.TURTLE)
      def closed(cls: String): Option[Boolean] = Models.objectLiteral(
        model.filter(
          vf.createIRI(s"https://neverblink.eu/linkml/shacl/test/$cls"),
          vf.createIRI("http://www.w3.org/ns/shacl#closed"),
          null,
        ),
      ).toScala.map(_.booleanValue)

      closed("Open") shouldBe None
      closed("Typed") shouldBe None
      closed("ClosedTyped") shouldBe Some(true)
      closed("OpenChild") shouldBe Some(true)
      closed("Plain") shouldBe Some(true)
    }

    "name PropertyShapes after the class and the local name of the path" in {
      val input =
        s"""$schemaShared
           |prefixes:
           |  dcterms: http://purl.org/dc/terms/
           |classes:
           |  Base:
           |    attributes:
           |      name: {}
           |  Sub:
           |    is_a: Base
           |  Changed:
           |    is_a: Base
           |    slot_usage:
           |      name:
           |        required: true
           |  Book:
           |    attributes:
           |      title: {}
           |      dc_title:
           |        slot_uri: dcterms:title
           |      label: {}
           |  Other:
           |    class_uri: https://neverblink.eu/linkml/shacl/test/Book-label
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val model = Rio.parse(StringReader(turtle), RDFFormat.TURTLE)
      def shapes(cls: String): Map[String, String] =
        model.filter(
          vf.createIRI(s"https://neverblink.eu/linkml/shacl/test/$cls"),
          SHACL.PROPERTY,
          null,
        )
          .objects().asScala.map { shape =>
            val path = Models.objectIRI(model.filter(shape.asInstanceOf[IRI], SHACL.PATH, null))
            path.get.stringValue -> shape.stringValue
          }.toMap
      val t = "https://neverblink.eu/linkml/shacl/test/"

      shapes("Base") shouldBe Map(s"${t}name" -> s"${t}Base-name")
      // Sub has the slot as Base has it, so it uses Base's PropertyShape
      shapes("Sub") shouldBe Map(s"${t}name" -> s"${t}Base-name")
      shapes("Changed") shouldBe Map(s"${t}name" -> s"${t}Changed-name")
      // Two paths with the same local name are numbered in IRI order, and so is a taken IRI
      shapes("Book") shouldBe Map(
        "http://purl.org/dc/terms/title" -> s"${t}Book-title-1",
        s"${t}title" -> s"${t}Book-title-2",
        s"${t}label" -> s"${t}Book-label-1",
      )
    }

    "open shapes of classes with subclasses" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Container:
           |    tree_root: true
           |    attributes:
           |      vehicles:
           |        range: Vehicle
           |        multivalued: true
           |        inlined: true
           |  Vehicle:
           |    attributes:
           |      name: {}
           |  Car:
           |    is_a: Vehicle
           |    attributes:
           |      doors:
           |        range: integer
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val model = Rio.parse(StringReader(turtle), RDFFormat.TURTLE)
      def closed(cls: String): Option[Boolean] = Models.objectLiteral(
        model.filter(
          vf.createIRI(s"https://neverblink.eu/linkml/shacl/test/$cls"),
          vf.createIRI("http://www.w3.org/ns/shacl#closed"),
          null,
        ),
      ).toScala.map(_.booleanValue)

      closed("Vehicle") shouldBe None
      closed("Car") shouldBe Some(true)
      // With the class hierarchy in the data graph, the Vehicle shape also checks a Car
      val rdfs = RdfUtils.toTurtle(RdfsGenerator(using schemaView).generate(_))
      val validator = ShaclValidator.builder().withShapes(turtle, RDFFormat.TURTLE).build()
      def conforms(car: String): Boolean = {
        val data =
          s"""@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
             |t:c a t:Container; t:vehicles [ a t:Car; $car ] .
             |""".stripMargin
        validator.validate(rdfs + data, RDFFormat.TURTLE).conforms()
      }
      conforms("t:name \"car\"; t:doors 4") shouldBe true
      conforms("t:name \"car\"; t:doors 4; t:wheels 4") shouldBe false
    }

    "make each shape the class, with its title and parents" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Named:
           |    mixin: true
           |    attributes:
           |      name:
           |        required: true
           |  Vehicle:
           |    title: Vehicle
           |    mixins: [Named]
           |    attributes:
           |      towing:
           |        range: Vehicle
           |  Car:
           |    is_a: Vehicle
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
          |
          |t:Named a sh:NodeShape, rdfs:Class;
          |  sh:property _:name .
          |
          |_:name a sh:PropertyShape;
          |  sh:datatype xsd:string;
          |  sh:maxCount 1;
          |  sh:minCount 1;
          |  sh:nodeKind sh:Literal;
          |  sh:path t:name .
          |
          |t:Vehicle a sh:NodeShape, rdfs:Class;
          |  rdfs:label "Vehicle";
          |  rdfs:subClassOf t:Named;
          |  sh:property _:name, _:towing .
          |
          |_:towing a sh:PropertyShape;
          |  sh:class t:Vehicle;
          |  sh:maxCount 1;
          |  sh:nodeKind sh:BlankNodeOrIRI;
          |  sh:path t:towing .
          |
          |t:Car a sh:NodeShape, rdfs:Class;
          |  rdfs:subClassOf t:Vehicle;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property _:name, _:towing .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)

      // RDF4J also reads `rdfs:subClassOf` from the shapes, which SHACL 1.2 allows. So
      // `sh:class t:Vehicle` accepts a Car without the class hierarchy in the data graph.
      val targeted = RdfUtils.toTurtle(
        ShaclGenerator(using schemaView)
          .generate(_, ShaclGeneratorOptions(declareClasses = false)),
      )
      def conforms(shapes: String, towing: String): Boolean = {
        val data =
          s"""@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
             |t:c a t:Car; t:name "car"; t:towing $towing .
             |""".stripMargin
        ShaclValidator.builder().withShapes(shapes, RDFFormat.TURTLE).build()
          .validate(data, RDFFormat.TURTLE).conforms()
      }
      conforms(turtle, "[ a t:Car; t:name \"other car\" ]") shouldBe true
      conforms(turtle, "[ a t:Car ]") shouldBe false
      conforms(turtle, "[ a t:Named; t:name \"other car\" ]") shouldBe false
      conforms(targeted, "[ a t:Car; t:name \"other car\" ]") shouldBe false

      targeted should include("sh:targetClass")
      targeted should include("rdfs:label \"Vehicle\"")
      targeted should not include "rdfs:Class"
      targeted should not include "rdfs:subClassOf"
    }

    "warn about a slot with another slot_uri, and drop a parent that requires it" in {
      val input =
        s"""$schemaShared
           |prefixes:
           |  alt: https://example.org/alt/
           |classes:
           |  WithUri:
           |    mixin: true
           |    slots: [value]
           |    slot_usage:
           |      value:
           |        slot_uri: alt:number
           |  WithRequired:
           |    mixin: true
           |    slots: [value]
           |    slot_usage:
           |      value:
           |        required: true
           |  Labelled:
           |    slots: [value]
           |  Thing:
           |    is_a: Labelled
           |    mixins: [WithUri, WithRequired]
           |slots:
           |  value:
           |    range: integer
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val generated = ShaclGenerator(using schemaView).serializeWithWarnings()
      generated.warnings.map(w => w.kind -> w.places) shouldBe Seq(
        ShaclGenerator.ChangedSlotUri -> Seq("Thing.value"),
        ShaclGenerator.ConflictingParent -> Seq("Thing (WithRequired)"),
      )
      val model = Rio.parse(StringReader(generated.document), RDFFormat.TURTLE)
      val t = "https://neverblink.eu/linkml/shacl/test/"
      // Labelled doesn't require the slot, so it stays a parent
      model.filter(vf.createIRI(s"${t}Thing"), RDFS.SUBCLASSOF, null).objects().asScala
        .map(_.stringValue).toSet shouldBe Set(s"${t}Labelled", s"${t}WithUri")
      val data =
        s"""@prefix t: <$t> .
           |t:x a t:Thing; <https://example.org/alt/number> 5 .
           |""".stripMargin
      ShaclValidator.builder().withShapes(generated.document, RDFFormat.TURTLE).build()
        .validate(data, RDFFormat.TURTLE).conforms() shouldBe true

      // With `declare_classes: false`, only the slot gets a warning
      ShaclGenerator(using schemaView)
        .serializeWithWarnings(ShaclGeneratorOptions(declareClasses = false))
        .warnings.map(_.kind) shouldBe Seq(ShaclGenerator.ChangedSlotUri)
    }

    "enforce open shapes" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    tree_root: true
           |    slots:
           |    - some_slot
           |slots:
           |  some_slot:
           |    range: string
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle =
        RdfUtils.toTurtle(
          ShaclGenerator(using schemaView).generate(_, ShaclGeneratorOptions(open = true)),
        )
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "all classes in $defs" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeOtherClass:
           |    slots:
           |    - some_slot
           |  SomeClass:
           |    slots:
           |    - some_slot
           |    - some_other_slot
           |slots:
           |  some_slot:
           |    range: double
           |  some_other_slot:
           |    range: float
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeOtherClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:double;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ] .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:double;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:float;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_other_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "reference other classes" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeOtherClass:
           |    attributes:
           |      id:
           |        identifier: true
           |  SomeClass:
           |    slots:
           |    - some_slot
           |slots:
           |  some_slot:
           |    range: SomeOtherClass
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeOtherClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:minCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/id>
          |    ] .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:class <https://neverblink.eu/linkml/shacl/test/SomeOtherClass>;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:BlankNodeOrIRI;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "handle required references" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeOtherClass:
           |    attributes:
           |      id:
           |        identifier: true
           |  SomeClass:
           |    slots:
           |    - some_slot
           |    - some_other_slot
           |slots:
           |  some_slot:
           |    range: SomeOtherClass
           |    required: true
           |  some_other_slot:
           |    range: decimal
           |    required: true
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeOtherClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:string;
          |      sh:maxCount 1;
          |      sh:minCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/id>
          |    ] .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:class <https://neverblink.eu/linkml/shacl/test/SomeOtherClass>;
          |      sh:maxCount 1;
          |      sh:minCount 1;
          |      sh:nodeKind sh:BlankNodeOrIRI;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:decimal;
          |      sh:maxCount 1;
          |      sh:minCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_other_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "work for recursive ADT" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Node:
           |    tree_root: true
           |    attributes:
           |      name:
           |        key: true
           |        range: time
           |      children:
           |        # SimpleDict form = { name1: Node1, name2: Node2 }
           |        range: Node
           |        multivalued: true
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/Node> a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:time;
          |      sh:maxCount 1;
          |      sh:minCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/name>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:class <https://neverblink.eu/linkml/shacl/test/Node>;
          |      sh:nodeKind sh:BlankNodeOrIRI;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/children>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "works for abstract classes" in {
      val input =
        s"""$schemaShared
           |classes:
           |  SomeClass:
           |    abstract: true
           |    slots:
           |    - some_slot
           |    - some_other_slot
           |slots:
           |  some_slot:
           |    range: date
           |  some_other_slot:
           |    range: time
           |    required: true
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |<https://neverblink.eu/linkml/shacl/test/SomeClass> a sh:NodeShape, rdfs:Class;
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:date;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_slot>
          |    ], [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:time;
          |      sh:maxCount 1;
          |      sh:minCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path <https://neverblink.eu/linkml/shacl/test/some_other_slot>
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "works for enums" in {
      val input =
        """id: https://neverblink.eu/example/model/IncidentReport
           |name: IncidentReport
           |description: Data model for a structured incident report from the shop floor.
           |imports:
           |  - linkml:types
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |  schema: http://schema.org/
           |  nb: https://neverblink.eu/example/
           |  brick: https://brickschema.org/schema/Brick#
           |default_prefix: nb
           |emit_prefixes:
           |  - brick
           |classes:
           |  IncidentReport:
           |    class_uri: nb:IncidentReport
           |    description: A structured incident report from the shop floor.
           |    slots:
           |      - time
           |      - machine
           |      - incidentType
           |  Machine:
           |    class_uri: brick:Equipment
           |enums:
           |  IncidentType:
           |    permissible_values:
           |      calibrationRequired:
           |        meaning: nb:calibrationRequired
           |        description: The machine requires calibration.
           |      maintenanceRequired:
           |        meaning: nb:maintenanceRequired
           |        description: The machine requires maintenance.
           |      qualityIssue:
           |        meaning: nb:qualityIssue
           |        description: A quality issue has been detected.
           |      abnormalNoise:
           |        meaning: nb:abnormalNoise
           |        description: Abnormal noise detected from the machine.
           |      oilChangeRequired:
           |        meaning: nb:oilChangeRequired
           |        description: The machine requires an oil change.
           |slots:
           |  time:
           |    slot_uri: brick:timestamp
           |    range: datetime
           |    description: The timestamp of the observation.
           |  machine:
           |    slot_uri: nb:machine
           |    range: Machine
           |    description: The machine involved in the incident.
           |  incidentType:
           |    slot_uri: nb:incidentType
           |    range: IncidentType
           |    description: The type of the incident.
           |""".stripMargin
      val schemaView = loadWithImports(input)
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix brick: <https://brickschema.org/schema/Brick#> .
          |@prefix nb: <https://neverblink.eu/example/> .
          |@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |nb:IncidentReport a sh:NodeShape, rdfs:Class;
          |  rdfs:comment "A structured incident report from the shop floor.";
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:dateTime;
          |      sh:description "The timestamp of the observation.";
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path brick:timestamp
          |    ], [
          |      a sh:PropertyShape;
          |      sh:class brick:Equipment;
          |      sh:description "The machine involved in the incident.";
          |      sh:maxCount 1;
          |      sh:nodeKind sh:BlankNodeOrIRI;
          |      sh:path nb:machine
          |    ], [
          |      a sh:PropertyShape;
          |      sh:description "The type of the incident.";
          |      sh:in (nb:calibrationRequired nb:maintenanceRequired nb:qualityIssue nb:abnormalNoise
          |          nb:oilChangeRequired);
          |      sh:maxCount 1;
          |      sh:path nb:incidentType
          |    ] .
          |
          |brick:Equipment a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type) .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "include imported classes by default" in {
      val sv = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromUri("https://w3id.org/linkml/annotations"),
      )
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using sv).generate(_))
      turtle should include("linkml:Annotatable a sh:NodeShape")
      turtle should include("linkml:Annotation a sh:NodeShape")
      // imported from linkml:extensions
      turtle should include("linkml:Any a sh:NodeShape")
      turtle should include("linkml:Extension a sh:NodeShape")
      turtle should include("linkml:Extensible a sh:NodeShape")
      "sh:NodeShape".r.findAllMatchIn(turtle).size shouldBe 5
    }

    "not include imported classes when onlyClassesFromRootSchema=true" in {
      val sv = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromUri("https://w3id.org/linkml/annotations"),
      )
      val turtle =
        RdfUtils.toTurtle(
          ShaclGenerator(using sv)
            .generate(_, ShaclGeneratorOptions(onlyClassesFromRootSchema = true)),
        )
      turtle should include("linkml:Annotatable a sh:NodeShape")
      turtle should include("linkml:Annotation a sh:NodeShape")
      turtle should not include "linkml:Any a sh:NodeShape"
      turtle should not include "linkml:Extension a sh:NodeShape"
      turtle should not include "linkml:Extensible a sh:NodeShape"
      "sh:NodeShape".r.findAllMatchIn(turtle).size shouldBe 2
    }

    "works for the metamodel annotations and extensions" in {
      val schemaView = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromUri("https://w3id.org/linkml/annotations"),
      )
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      val expected =
        """@prefix linkml: <https://w3id.org/linkml/> .
          |@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |
          |# A class shares the PropertyShape of a slot it has as it is in a parent.
          |linkml:Annotatable a sh:NodeShape, rdfs:Class;
          |  rdfs:comment "mixin for classes that support annotations";
          |  sh:property _:annotations .
          |
          |_:annotations a sh:PropertyShape;
          |  sh:class linkml:Annotation;
          |  sh:description "a collection of tag/text tuples with the semantics of OWL Annotation";
          |  sh:nodeKind sh:BlankNodeOrIRI;
          |  sh:order 199;
          |  sh:path linkml:annotations .
          |
          |linkml:Annotation a sh:NodeShape, rdfs:Class;
          |  rdfs:subClassOf linkml:Annotatable, linkml:Extension;
          |  rdfs:comment "a tag/value pair with the semantics of OWL Annotation";
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property _:annotations, _:extension_tag, _:extension_value, _:extensions .
          |
          |linkml:Any a sh:NodeShape, rdfs:Class;
          |  rdfs:comment "An unconstrained type or object";
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type) .
          |
          |linkml:Extension a sh:NodeShape, rdfs:Class;
          |  rdfs:comment "a tag/value pair used to add non-model information to an entry";
          |  sh:property _:extension_tag, _:extension_value, _:extensions .
          |
          |_:extension_tag a sh:PropertyShape;
          |  sh:description "a tag associated with an extension";
          |  sh:maxCount 1;
          |  sh:minCount 1;
          |  sh:nodeKind sh:IRI;
          |  sh:order 200;
          |  sh:path linkml:extension_tag .
          |
          |_:extension_value a sh:PropertyShape;
          |  sh:description "the actual annotation";
          |  sh:maxCount 1;
          |  sh:minCount 1;
          |  sh:order 201;
          |  sh:path linkml:extension_value .
          |
          |_:extensions a sh:PropertyShape;
          |  sh:class linkml:Extension;
          |  sh:description "a tag/text tuple attached to an arbitrary element";
          |  sh:nodeKind sh:BlankNodeOrIRI;
          |  sh:order 199;
          |  sh:path linkml:extensions .
          |
          |linkml:Extensible a sh:NodeShape, rdfs:Class;
          |  rdfs:comment "mixin for classes that support extension";
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:class linkml:Extension;
          |      sh:description "a tag/text tuple attached to an arbitrary element";
          |      sh:nodeKind sh:BlankNodeOrIRI;
          |      sh:order 199;
          |      sh:path linkml:extensions
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "generate IRI nodeKind constraints for CURIE types" in {
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.curie.model).generate(_))
      turtle should include("sh:nodeKind sh:IRI")
    }

    "generate IRI nodeKind constraints for URI types" in {
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.uri.model).generate(_))
      turtle should include("sh:nodeKind sh:IRI")
    }

    "generate IRI nodeKind constraints for URI or CURIE types" in {
      val turtle =
        RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.uriOrCurie.model).generate(_))
      turtle should include("sh:nodeKind sh:IRI")
    }

    "generate IRI nodeKind constraints for implicitly prefixed slots" in {
      val turtle =
        RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.implicitPrefix.model).generate(_))
      turtle should include("sh:nodeKind sh:IRI")
    }

    /** The `sh:minCount` values of the property shapes for `path`, one per shape. */
    def minCountsOf(model: SchemaView, path: String): Seq[Option[String]] = {
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using model).generate(_))
      val shapes = Rio.parse(StringReader(turtle), RDFFormat.TURTLE)
      val sh = "http://www.w3.org/ns/shacl#"
      shapes.filter(null, vf.createIRI(sh + "path"), vf.createIRI(path)).subjects().asScala
        .map(shape =>
          shapes.filter(shape, vf.createIRI(sh + "minCount"), null).objects().asScala
            .headOption.map(_.stringValue()),
        ).toSeq
    }

    "require identifiers that are literals" in {
      minCountsOf(ModelCatalogue.reference.model, "https://neverblink.eu/linkml/tests/reference/id")
        .shouldBe(Seq(Some("1")))
    }

    "make identifiers that are IRIs optional" in {
      for (model, path) <- Seq(
          ModelCatalogue.identifiedUri.model -> "identifiedUri/id",
          ModelCatalogue.curie.model -> "curie/id",
          ModelCatalogue.implicitPrefix.model -> "implicitPrefix/id",
        )
      do {
        val counts = minCountsOf(model, s"https://neverblink.eu/linkml/tests/$path")
        counts should not be empty
        counts.foreach(_ shouldBe None)
      }
    }

    "use rdf:type for type designators, with no PropertyShape for the designator slot" in {
      val turtle =
        RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.typeDesignator2.model).generate(_))
      turtle should not include "typeDesignator2/shape_type"
    }

    "use sh:class for a range with a type designator" in {
      val turtle =
        RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.typeDesignator2.model).generate(_))
      val prefix = "https://neverblink.eu/linkml/tests/typeDesignator2"
      // Subclasses are found by the rdfs:subClassOf triples in the data graph, not listed here
      turtle should include(s"sh:class <$prefix/Shape>")
      turtle should not include s"sh:class <$prefix/Circle>"
    }

    "generate sh:or for any_of" in {
      val turtle =
        RdfUtils.toTurtle(ShaclGenerator(using ModelCatalogue.unionRange.model).generate(_))
      turtle should include("sh:or ")
    }

    "not generate the main range when the any_of members set ranges" in {
      // Members set ranges, so BaseClass is skipped (members without ranges: see sh:xone test)
      val turtle = RdfUtils.toTurtle(
        ShaclGenerator(using ModelCatalogue.unionRangeReference.model).generate(_),
      )
      turtle should include("sh:or ")
      turtle should not include "sh:class <https://neverblink.eu/linkml/tests/unionRangeReference/BaseClass>"
    }

    "narrow down any_of ranges with slot_usage" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Service:
           |    slots:
           |    - represents
           |    slot_usage:
           |      represents:
           |        any_of:
           |        - range: Function
           |        - range: FunctionOfInterest
           |  Operation:
           |    slots:
           |    - represents
           |    slot_usage:
           |      represents:
           |        any_of:
           |        - range: Command
           |  Function:
           |  FunctionOfInterest:
           |  Command:
           |slots:
           |  represents:
           |    multivalued: true
           |    any_of:
           |    - range: Function
           |    - range: FunctionOfInterest
           |    - range: Command
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
          |
          |t:Service a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:or (
          |        [ sh:class t:Function; sh:nodeKind sh:BlankNodeOrIRI ]
          |        [ sh:class t:FunctionOfInterest; sh:nodeKind sh:BlankNodeOrIRI ]
          |      );
          |      sh:path t:represents
          |    ] .
          |
          |t:Operation a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:or ( [ sh:class t:Command; sh:nodeKind sh:BlankNodeOrIRI ] );
          |      sh:path t:represents
          |    ] .
          |
          |t:Function a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type) .
          |
          |t:FunctionOfInterest a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type) .
          |
          |t:Command a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type) .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "map the boolean slots to SHACL logical constraints" when {
      val input =
        s"""$schemaShared
           |prefixes:
           |  t: https://neverblink.eu/linkml/shacl/test/
           |default_prefix: t
           |classes:
           |  Container:
           |    slots:
           |    - id
           |    - code
           |    - num
           |    - label
           |    - nested
           |    - pair_or_single
           |    - few
           |    - nested_counts
           |slots:
           |  id:
           |    identifier: true
           |    range: uriorcurie
           |  code:
           |    all_of:
           |    - pattern: "^A"
           |    - pattern: "Z$$"
           |  num:
           |    range: integer
           |    exactly_one_of:
           |    - minimum_value: 0
           |      maximum_value: 10
           |    - minimum_value: 5
           |      maximum_value: 20
           |  label:
           |    none_of:
           |    - pattern: "^forbidden"
           |    - pattern: "^banned"
           |  nested:
           |    range: integer
           |    any_of:
           |    - range: integer
           |      none_of:
           |      - minimum_value: 10
           |    - range: string
           |      all_of:
           |      - pattern: "^x"
           |  pair_or_single:
           |    multivalued: true
           |    any_of:
           |    - range: integer
           |      exact_cardinality: 2
           |    - range: string
           |      maximum_cardinality: 1
           |  few:
           |    multivalued: true
           |    range: integer
           |    none_of:
           |    - minimum_cardinality: 3
           |  nested_counts:
           |    multivalued: true
           |    any_of:
           |    - range: integer
           |      exact_cardinality: 2
           |      none_of:
           |      - minimum_value: 10
           |    - range: string
           |      any_of:
           |      - maximum_cardinality: 1
           |        pattern: "^a"
           |      - minimum_cardinality: 3
           |""".stripMargin
      lazy val turtle =
        RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      lazy val validator = ShaclValidator.builder().withShapes(turtle, RDFFormat.TURTLE).build()

      def conforms(properties: String): Boolean = {
        val data =
          s"""@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
             |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
             |t:c a t:Container; $properties .
             |""".stripMargin
        validator.validate(data, RDFFormat.TURTLE).conforms()
      }

      "emitting the right constraints" in {
        Seq("sh:and", "sh:xone", "sh:not", "sh:or").foreach { snippet =>
          turtle should include(snippet)
        }
        Rio.parse(StringReader(turtle), RDFFormat.TURTLE) should not be empty
      }

      "all_of" in {
        conforms("""t:code "AbcZ"""") shouldBe true
        conforms("""t:code "Abc"""") shouldBe false
        conforms("""t:code "bcZ"""") shouldBe false
      }

      "exactly_one_of" in {
        // RDF4J ignores sh:xone, so only check valid values here. The shape is checked below.
        conforms("t:num 3") shouldBe true
        conforms("t:num 15") shouldBe true
      }

      "none_of" in {
        conforms("""t:label "fine"""") shouldBe true
        conforms("""t:label "forbidden fruit"""") shouldBe false
        conforms("""t:label "banned book"""") shouldBe false
      }

      "nested boolean slots" in {
        conforms("t:nested 3") shouldBe true
        conforms("t:nested 12") shouldBe false
        conforms("""t:nested "xyz"""") shouldBe true
        conforms("""t:nested "abc"""") shouldBe false
      }

      "any_of with cardinalities" in {
        conforms("t:pair_or_single 1, 2") shouldBe true
        conforms("""t:pair_or_single "a"""") shouldBe true
        conforms("t:pair_or_single 1") shouldBe false
        conforms("t:pair_or_single 1, 2, 3") shouldBe false
        conforms("""t:pair_or_single "a", "b"""") shouldBe false
        conforms("""t:pair_or_single 1, "a"""") shouldBe false
      }

      "none_of with cardinalities" in {
        conforms("t:few 1, 2") shouldBe true
        conforms("t:few 1, 2, 3") shouldBe false
      }

      "nested boolean slots with cardinalities" in {
        // Two integers below 10
        conforms("t:nested_counts 1, 2") shouldBe true
        conforms("t:nested_counts 1, 12") shouldBe false
        conforms("t:nested_counts 1") shouldBe false
        // One string starting with "a", or at least three strings
        conforms("""t:nested_counts "abc"""") shouldBe true
        conforms("""t:nested_counts "xyz"""") shouldBe false
        conforms("""t:nested_counts "abc", "aaa"""") shouldBe false
        conforms("""t:nested_counts "x", "y", "z"""") shouldBe true
        conforms("""t:nested_counts 1, "a"""") shouldBe false
      }
    }

    "accept plain and language strings for langstring slots" in {
      val input =
        s"""$schemaShared
           |prefixes:
           |  t: https://neverblink.eu/linkml/shacl/test/
           |default_prefix: t
           |classes:
           |  Book:
           |    slots:
           |    - title
           |    - keywords
           |slots:
           |  title:
           |    range: langstring
           |    required: true
           |  keywords:
           |    range: langstring
           |    multivalued: true
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val validator = ShaclValidator.builder().withShapes(turtle, RDFFormat.TURTLE).build()

      def conforms(properties: String): Boolean = {
        val data =
          s"""@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
             |t:b a t:Book; $properties .
             |""".stripMargin
        validator.validate(data, RDFFormat.TURTLE).conforms()
      }

      withClue(turtle) {
        conforms("""t:title "Book"""") shouldBe true
        conforms("""t:title "Book"@en, "Buch"@de""") shouldBe true
        conforms("""t:title "Book"; t:keywords "a", "b"@en, "c"@en""") shouldBe true
        conforms("""t:title "Book", "Buch"""") shouldBe false
        conforms("""t:title "Book"@en, "Novel"@en""") shouldBe false
        conforms("""t:title "Book", "Buch"@de""") shouldBe false
        conforms("t:title 1") shouldBe false
        conforms("""t:keywords "a"""") shouldBe false
      }
    }

    "map exactly_one_of to sh:xone" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Container:
           |    slots:
           |    - num
           |slots:
           |  num:
           |    range: integer
           |    exactly_one_of:
           |    - minimum_value: 0
           |      maximum_value: 10
           |    - minimum_value: 5
           |      maximum_value: 20
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
          |
          |t:Container a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:datatype xsd:integer;
          |      sh:maxCount 1;
          |      sh:nodeKind sh:Literal;
          |      sh:path t:num;
          |      sh:xone (
          |        [ sh:minInclusive 0; sh:maxInclusive 10 ]
          |        [ sh:minInclusive 5; sh:maxInclusive 20 ]
          |      )
          |    ] .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "type nested value bounds with the nearest enclosing range" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Container:
           |    slots:
           |    - num
           |slots:
           |  num:
           |    any_of:
           |    - range: integer
           |      none_of:
           |      - minimum_value: 10
           |    - range: string
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      // Typed by the member's `integer`, not by the default range `string`
      turtle should include("sh:minInclusive 10")
      turtle should not include "sh:minInclusive \"10\""
    }

    "put boolean slots with cardinalities on the class shape" in {
      val input =
        s"""$schemaShared
           |classes:
           |  Container:
           |    slots:
           |    - items
           |slots:
           |  items:
           |    multivalued: true
           |    any_of:
           |    - range: integer
           |      exact_cardinality: 2
           |    - range: string
           |      required: true
           |      any_of:
           |      - pattern: "^a"
           |      - pattern: "^b"
           |""".stripMargin
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using loadWithImports(input)).generate(_))
      val expected =
        """@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |@prefix sh: <http://www.w3.org/ns/shacl#> .
          |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
          |@prefix t: <https://neverblink.eu/linkml/shacl/test/> .
          |
          |t:Container a sh:NodeShape, rdfs:Class;
          |  sh:closed true;
          |  sh:ignoredProperties (rdf:type);
          |  sh:property [
          |      a sh:PropertyShape;
          |      sh:path t:items
          |    ];
          |  sh:or (
          |    [ sh:property [
          |        sh:path t:items;
          |        sh:minCount 2;
          |        sh:maxCount 2;
          |        sh:datatype xsd:integer;
          |        sh:nodeKind sh:Literal
          |      ] ]
          |    [ sh:property [
          |        sh:path t:items;
          |        sh:minCount 1;
          |        sh:datatype xsd:string;
          |        sh:nodeKind sh:Literal;
          |        sh:or ( [ sh:pattern "^a" ] [ sh:pattern "^b" ] )
          |      ] ]
          |  ) .
          |""".stripMargin
      ttlIsomorphic(turtle, expected)
    }

    "emit valid, mangled URIs" in {
      val sv = ModelCatalogue.syntheticUris.model
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using sv).generate(_))

      Seq(
        "CzonyClass",
        "czony_typ",
        "czony_slot",
        "inny_czony_slot",
        "CzonyEnum",
        "CZONY_VALUE",
        "INNY_CZONY_VALUE",
      ).foreach { snippet =>
        turtle should include(snippet)
      }

      Rio.parse(StringReader(turtle), RDFFormat.TURTLE).isEmpty shouldBe false
    }

    "use a CURIE with an undeclared prefix as a URI with that prefix as its scheme" in {
      val sv = loadWithImports(
        s"""$schemaShared
           |classes:
           |  Person:
           |    class_uri: acme:Person
           |""".stripMargin,
      )
      sv.classes("Person").uriStr shouldBe "acme:Person"
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using sv).generate(_))
      turtle should include("<acme:Person>")
      Rio.parse(StringReader(turtle), RDFFormat.TURTLE).isEmpty shouldBe false
    }

    "works for the metamodel without runtime exceptions" in {
      val schemaView =
        SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("https://w3id.org/linkml/meta"))
      val turtle = RdfUtils.toTurtle(ShaclGenerator(using schemaView).generate(_))
      turtle.isEmpty shouldBe false
    }

    "work with imported prefixes" in {
      val sv = ModelCatalogue.uriImports.model
      val ttl = RdfUtils.toTurtle(ShaclGenerator(using sv).generate(_))
      Seq(
        "https://neverblink.eu/linkml/tests/uriImports/Class",
        "https://neverblink.eu/linkml/tests/uriImports/slot",
        "https://neverblink.eu/linkml/tests/uriImports/imported/Class",
        "https://neverblink.eu/linkml/tests/uriImports/imported/slot",
      ).foreach { snippet =>
        ttl should include(snippet)
      }
    }

    "generate all catalogue models without errors" when {
      for entry <- ModelCatalogue.all do
        s"model '${entry.model.root.name}'" in {
          skipModels.get(entry.model.root.name).foreach(cancel(_))
          val sink = new CollectingRdfSink
          ShaclGenerator(using entry.model).generate(sink)
          sink.triples should not be empty
          withClue("duplicate triples in the output:") {
            sink.triples.diff(sink.triples.distinct) shouldBe empty
          }
          // Turtle too, which has some extra edge cases around blank nodes and lists
          val turtle = RdfUtils.toTurtle(ShaclGenerator(using entry.model).generate(_))
          Rio.parse(StringReader(turtle), RDFFormat.TURTLE) should not be empty
        }
    }
  }
}

object ShaclGeneratorSpec {
  val skipModels: Map[String, String] = Map.empty
}
