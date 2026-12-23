package eu.neverblink.linkml.generator.owl

import eu.neverblink.linkml.generator.SchemaImporter
import eu.neverblink.linkml.generator.options.{
  JsonOutputFormat,
  OwlGeneratorOptions,
  OwlImporterOptions,
  RdfFormat,
}
import eu.neverblink.linkml.generator.util.JsonUtil
import eu.neverblink.linkml.runtime.Reference

import eu.neverblink.linkml.schemaview.{SchemaCodec, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

class OwlImporterSpec extends AnyWordSpec, Matchers, OwlFixtures {
  import OwlImporterSpec.*

  "round-tripping" should {
    "give the same ontology again (linkml -> owl -> linkml -> owl)" when {
      for entry <- ModelCatalogue.all; format <- Seq(RdfFormat.Ttl, RdfFormat.Nt) do
        s"model '${entry.name}' goes through $format" in {
          skipModels.get(entry.name).foreach(cancel(_))
          val first = OwlGenerator(using entry.model).ontology()
          val (sv, warnings) = reimport(entry.model, format)
          val second = OwlGenerator(using sv).ontology()
          withClue(s"Warnings:\n${warnings.mkString("\n")}\n") {
            difference(first, second) shouldBe empty
          }
        }
    }
  }

  "round-tripping LinkML annotations" should {
    "keep relationship classes, roles, keys and inlining" when {
      for entry <- ModelCatalogue.all do
        s"model '${entry.name}'" in {
          skipModels.get(entry.name).foreach(cancel(_))
          unexpressed(reimport(entry.model)._1) shouldBe unexpressed(entry.model)
        }
    }
  }

  "round-tripping a langstring slot" should {
    "keep it single-valued, without warnings" in {
      val (sv, warnings) = reimport(ModelCatalogue.langString.model)
      warnings shouldBe empty
      val slots = sv.slotDefinitions
      slots("some_slot").slot.multivalued shouldBe false
      slots("some_slot").slot.maximumLength shouldBe Some(10)
      slots("many_slot").slot.multivalued shouldBe true
      sv.classes("SomeClass").cls.slotUsage("some_slot").required shouldBe true
    }
  }

  "round-tripping an enum with non-ASCII values" should {
    "keep its values and notations" in {
      val ttl =
        """@prefix ex: <https://example.org/> .
          |@prefix owl: <http://www.w3.org/2002/07/owl#> .
          |@prefix skos: <http://www.w3.org/2004/02/skos/core#> .
          |ex:色 a owl:Class ; owl:equivalentClass [ a owl:Class ; owl:oneOf ( ex:赤 ex:b ) ] .
          |ex:b skos:notation "青" .
          |""".stripMargin
      val schema = OwlImporter().importSchema(stream(ttl))
      val color = schema.enums("u8272")
      color.alias shouldBe Some("色")
      color.permissibleValues.view.mapValues(_.alias).toMap shouldBe
        Map("u8d64" -> Some("赤"), "u9752" -> Some("青"))
      val sv = SchemaView.loadSchemaView(schema).fold(e => fail(e.toString), identity)
      val out = OwlGenerator(using sv).serialize()
      out should include("notation \"青\"")
      out should not include "u8d64"
    }

    "keep a class that needs one of the values" in {
      val ttl =
        """@prefix ex: <https://example.org/> .
          |@prefix owl: <http://www.w3.org/2002/07/owl#> .
          |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
          |ex:Status a owl:Class ; owl:equivalentClass [ a owl:Class ; owl:oneOf ( ex:café ex:b ) ] .
          |ex:status a owl:ObjectProperty ; rdfs:range ex:Status .
          |ex:Thing a owl:Class ; rdfs:subClassOf
          |  [ a owl:Restriction ; owl:onProperty ex:status ; owl:hasValue ex:café ] .
          |""".stripMargin
      val schema = OwlImporter().importSchema(stream(ttl))
      schema.classes("Thing").slotUsage("status").equalsString shouldBe Some("café")
      val sv = SchemaView.loadSchemaView(schema).fold(e => fail(e.toString), identity)
      OwlGenerator(using sv).serialize() should include("owl:hasValue <https://example.org/café>")
    }
  }

  "reading a document" should {
    "read Turtle, taking its prefix names" in {
      val ttl =
        """@prefix bk: <https://example.org/library/> .
          |@prefix owl: <http://www.w3.org/2002/07/owl#> .
          |@prefix : <https://example.org/other/> .
          |bk:Book a owl:Class ; owl:equivalentClass :Volume .
          |:Volume a owl:Class .
          |""".stripMargin
      val schema = OwlImporter().importSchema(stream(ttl))
      schema.defaultPrefix shouldBe Some("bk")
      schema.classes.keySet shouldBe Set("Book", "Volume")
      // LinkML doesn't allow an empty prefix.
      schema.prefixes.keySet should not contain ""
    }

    "take the namespace of URN terms, without an ontology IRI" in {
      val ttl =
        """@prefix owl: <http://www.w3.org/2002/07/owl#> .
          |<urn:example:vocab:City> a owl:Class .
          |<urn:example:vocab:Country> a owl:Class .
          |<urn:example:vocab:name> a owl:DatatypeProperty .
          |""".stripMargin
      val schema = OwlImporter().importSchema(stream(ttl))
      schema.id.original shouldBe "urn:example:vocab"
      schema.defaultPrefix shouldBe Some("vocab")
      schema.prefixes("vocab").prefixReference.original shouldBe "urn:example:vocab:"
      schema.classes.keySet shouldBe Set("City", "Country")
    }

    "read N-Triples with either parser" in {
      val nt = "<https://example.org/library/Book> " +
        "<http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> .\n"
      for format <- Seq(RdfFormat.Ttl, RdfFormat.Nt) do
        OwlImporter().importSchema(stream(nt), OwlImporterOptions(inputFormat = format))
          .classes.keySet shouldBe Set("Book")
    }
  }

  "importing undeclared properties" should {
    "order their slots by IRI, whatever the order of the axioms" in {
      val names = Seq("f", "c", "a", "e", "b", "d")
      def slotsOf(order: Seq[String]): Seq[String] = {
        val restrictions = order.map(n =>
          s"[ a owl:Restriction ; owl:onProperty bk:$n ; owl:someValuesFrom bk:Other ]",
        )
        val ttl =
          """@prefix bk: <https://example.org/library/> .
            |@prefix owl: <http://www.w3.org/2002/07/owl#> .
            |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            |bk:Other a owl:Class .
            |bk:Book a owl:Class ; rdfs:subClassOf """.stripMargin + restrictions.mkString(", ") +
            " .\n"
        OwlImporter().importSchema(stream(ttl)).slotDefinitions.keys.toSeq
      }
      slotsOf(names) shouldBe names.sorted
      slotsOf(names.reverse) shouldBe names.sorted
      slotsOf(names.take(4)) shouldBe names.take(4).sorted
    }
  }

  "importing a property without a range" should {
    "give it `Any`, not the default range `string`" in {
      val result = importing(
        """:Book a owl:Class .
          |:relatedTo a owl:ObjectProperty .
          |:siblingOf a owl:ObjectProperty ; rdfs:subPropertyOf :relatedTo .
          |:brotherOf a owl:ObjectProperty ; rdfs:subPropertyOf :siblingOf .
          |:note a owl:AnnotationProperty .
          |:comment a owl:AnnotationProperty ; rdfs:range rdfs:Literal .
          |:title a owl:AnnotationProperty ; rdfs:range xsd:string .""",
      )
      val slots = result.schema.slotDefinitions
      def rangeOf(name: String) = slots(name).range.map(_.value)
      rangeOf("related_to") shouldBe Some("Any")
      rangeOf("sibling_of") shouldBe Some("Any")
      rangeOf("brother_of") shouldBe Some("Any")
      rangeOf("comment") shouldBe Some("Any")
      rangeOf("title") shouldBe Some("string")
    }

    "leave it empty when a parent has a range to inherit" in {
      val result = importing(
        """:Book a owl:Class .
          |:about a owl:ObjectProperty ; rdfs:range :Book .
          |:mainlyAbout a owl:ObjectProperty ; rdfs:subPropertyOf :about .""",
      )
      val slot = result.schema.slotDefinitions("mainly_about")
      slot.range shouldBe None
      slot.isA.map(_.value) shouldBe Some("about")
    }
  }

  "importing a class axiom" should {
    "make the named conjunct of a defining intersection the parent" in {
      val result = importing(
        """:Manager a owl:Class ;
          |    owl:equivalentClass [ a owl:Class ; owl:intersectionOf (
          |        :Staff [ a owl:Restriction ;
          |                 owl:onProperty :manages ; owl:someValuesFrom :Team ] ) ] .
          |:Staff a owl:Class .
          |:Team a owl:Class .
          |:manages a owl:ObjectProperty .""",
      )
      result.schema.classes("Manager").isA.map(_.value) shouldBe Some("Staff")
      // `classification_rules` could say that the conditions are also sufficient, but the
      // importer doesn't write them yet, so that half is reported.
      result.warnings should have size 1
    }

    "make the members of a defining union its children" in {
      val result = importing(
        """:Vehicle a owl:Class ;
          |    owl:equivalentClass [ a owl:Class ; owl:unionOf ( :Car :Truck ) ] .
          |:Car a owl:Class .
          |:Truck a owl:Class .""",
      )
      val classes = result.schema.classes
      classes("Vehicle").`abstract` shouldBe true
      classes("Car").isA.map(_.value) shouldBe Some("Vehicle")
      classes("Truck").isA.map(_.value) shouldBe Some("Vehicle")
      // `abstract` and the two children together say the whole axiom, so nothing is left over.
      result.warnings shouldBe empty
    }

    "make the members of a disjoint union its disjoint children" in {
      val result = importing(
        """:Colour a owl:Class ; owl:disjointUnionOf ( :Red :Green ) .
          |:Red a owl:Class .
          |:Green a owl:Class .""",
      )
      val classes = result.schema.classes
      classes("Colour").`abstract` shouldBe true
      classes("Colour").childrenAreMutuallyDisjoint shouldBe true
      classes("Red").isA.map(_.value) shouldBe Some("Colour")
      classes("Green").isA.map(_.value) shouldBe Some("Colour")
      result.warnings shouldBe empty
    }

    "skip a disjoint group that has an enum among its members" in {
      // As in D3FEND 0.16.0: `Audience` becomes an enum, because it has an individual and is used
      // as a range.
      val result = importing(
        """:UseCase a owl:Class ;
          |    rdfs:subClassOf [ a owl:Restriction ;
          |        owl:onProperty :hasAudience ; owl:someValuesFrom :Audience ] .
          |:Audience a owl:Class .
          |:Goal a owl:Class .
          |:Architects a :Audience, owl:NamedIndividual .
          |:hasAudience a owl:ObjectProperty .
          |[] a owl:AllDisjointClasses ; owl:members ( :UseCase :Audience :Goal ) .""",
      )
      result.schema.enums.keySet shouldBe Set("Audience")
      result.schema.classes("UseCase").disjointWith shouldBe empty
    }

    "number a permissible value whose base name is the same as another value's" in {
      // As in D3FEND, with `Reference_..._CymmetriaInc` and `Reference_..._Cymmetria_Inc`.
      val result = importing(
        """:UseCase a owl:Class ;
          |    rdfs:subClassOf [ a owl:Restriction ;
          |        owl:onProperty :hasVendor ; owl:someValuesFrom :Vendor ] .
          |:Vendor a owl:Class .
          |:CymmetriaInc a :Vendor, owl:NamedIndividual .
          |:Cymmetria_Inc a :Vendor, owl:NamedIndividual .
          |:hasVendor a owl:ObjectProperty .""",
      )
      val values = result.schema.enums("Vendor").permissibleValues
      values.keys.toSeq shouldBe Seq("CymmetriaInc", "Cymmetria_Inc_2")
      values("Cymmetria_Inc_2").meaning.map(_.original) shouldBe
        Some("https://example.org/test/Cymmetria_Inc")
      result.warnings.mkString should include("is the permissible value 'Cymmetria_Inc_2'")
    }
  }

  "importing a datatype" should {
    "turn a list of literal values into a pattern" in {
      val result = importing(
        """:StatusCode a rdfs:Datatype ;
          |    owl:equivalentClass [ a rdfs:Datatype ; owl:oneOf ( "Open" "Closed" ) ] .""",
      )
      val statusCode = result.schema.types("StatusCode")
      statusCode.typeof.map(_.value) shouldBe Some("string")
      statusCode.pattern shouldBe Some("^(Open|Closed)$")
    }

    "escape regular expression characters in the values" in {
      val result = importing(
        """:Code a rdfs:Datatype ;
          |    owl:equivalentClass [ a rdfs:Datatype ; owl:oneOf ( "a.b" "c+d" ) ] .""",
      )
      result.schema.types("Code").pattern shouldBe Some("^(a\\.b|c\\+d)$")
    }

    "read length facets" in {
      val result = importing(
        """:Code a rdfs:Datatype ;
          |    owl:equivalentClass [ a rdfs:Datatype ; owl:onDatatype xsd:string ;
          |        owl:withRestrictions ( [ xsd:minLength 2 ] [ xsd:maxLength 5 ] ) ] .""",
      )
      val code = result.schema.types("Code")
      (code.minimumLength, code.maximumLength) shouldBe (Some(2), Some(5))
      result.warnings shouldBe empty
    }

    "report a facet it cannot express" in {
      val result = importing(
        """:ShortString a rdfs:Datatype ;
          |    owl:equivalentClass [ a rdfs:Datatype ; owl:onDatatype xsd:string ;
          |        owl:withRestrictions ( [ xsd:length 5 ] ) ] .""",
      )
      result.schema.types("ShortString").typeof.map(_.value) shouldBe Some("string")
      result.warnings.mkString should include("ShortString: xsd:length")
    }

    "not turn a datatype that is a subclass of rdfs:Literal into a class" in {
      // As in the RDF vocabulary, for `rdf:HTML`.
      val result = importing(
        """:Html a rdfs:Datatype ; rdfs:subClassOf rdfs:Literal ; rdfs:label "HTML" .""",
      )
      result.schema.types("Html").typeof.map(_.value) shouldBe Some("string")
      result.schema.classes shouldBe empty
      result.warnings shouldBe empty
    }

    "use a parent datatype as typeof" in {
      val result = importing(""":Code a rdfs:Datatype ; rdfs:subClassOf xsd:integer .""")
      result.schema.types("Code").typeof.map(_.value) shouldBe Some("integer")
      result.schema.classes shouldBe empty
      result.warnings shouldBe empty
    }

    "leave out RDF's built-in datatypes" in {
      val result = importing(
        """<http://www.w3.org/1999/02/22-rdf-syntax-ns#langString> a rdfs:Datatype ;
          |    rdfs:subClassOf rdfs:Literal .""",
      )
      result.schema.classes shouldBe empty
      result.schema.types.keySet should not contain "langString"
      result.warnings shouldBe empty
    }
  }

  "reporting what was not imported" should {
    def warningTypes(body: String): Seq[String] =
      importing(body).report.warnings.map(_.warningType).distinct

    "tell a facet LinkML has a metaslot for from one it has none for" in {
      warningTypes(
        """:ShortString a rdfs:Datatype ;
          |    owl:equivalentClass [ a rdfs:Datatype ; owl:onDatatype xsd:string ;
          |        owl:withRestrictions ( [ xsd:length 5 ] ) ] .""",
      ) shouldBe Seq("UnimplementedDatatypeFacet")
      warningTypes(
        """:Positive a rdfs:Datatype ;
          |    owl:equivalentClass [ a rdfs:Datatype ; owl:onDatatype xsd:decimal ;
          |        owl:withRestrictions ( [ xsd:minExclusive 0 ] ) ] .""",
      ) shouldBe Seq("InexpressibleDatatypeFacet")
    }

    "say which LinkML metaslot could express a range" in {
      val result = importing(
        """:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ;
          |    rdfs:range [ a owl:Class ; owl:intersectionOf ( :A :B ) ] .""",
      )
      result.report.warnings.map(_.warningType) should contain("UnimplementedRange")
      result.warnings.mkString should include("(LinkML: `all_of`)")
    }

    "tell a superclass LinkML can express from one it can't" in {
      warningTypes(
        """:A a owl:Class ; rdfs:subClassOf [ a owl:Class ; owl:complementOf :B ] .
          |:B a owl:Class .""",
      ) shouldBe Seq("UnimplementedSuperclass")
      warningTypes(
        """:A a owl:Class ; rdfs:subClassOf [ a owl:Restriction ;
          |    owl:onProperty [ owl:inverseOf :p ] ; owl:someValuesFrom :B ] .
          |:B a owl:Class .
          |:p a owl:ObjectProperty .""",
      ) shouldBe Seq("InexpressibleSuperclass")
    }

    "report a qualified cardinality above one as inexpressible" in {
      warningTypes(
        """:A a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty :p ;
          |    owl:minQualifiedCardinality "2"^^xsd:nonNegativeInteger ; owl:onClass :B ] .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:range :C .
          |:C a owl:Class .""",
      ) shouldBe Seq("InexpressibleQualifiedCardinality")
    }

    "report disjoint properties as not implemented, and individuals as inexpressible" in {
      warningTypes(
        """:p a owl:ObjectProperty .
          |:q a owl:ObjectProperty ; owl:propertyDisjointWith :p .
          |:x owl:sameAs :y .""",
      ) shouldBe Seq("UnimplementedAxiom", "InexpressibleAxiom")
    }

    "tell a single-valued inverse functional property from a multivalued one" in {
      warningTypes(
        """:p a owl:ObjectProperty, owl:FunctionalProperty, owl:InverseFunctionalProperty .""",
      ) shouldBe Seq("UnimplementedInverseFunctionalProperty")
      warningTypes(""":p a owl:ObjectProperty, owl:InverseFunctionalProperty .""") shouldBe
        Seq("InexpressibleInverseFunctionalProperty")
    }
  }

  "importing schema:domainIncludes" should {
    "add the slot to each class it names" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; schema:domainIncludes :A, :B .""",
      ).schema
      s.classes("A").slots shouldBe Seq(Reference("p"))
      s.classes("B").slots shouldBe Seq(Reference("p"))
    }

    "be ignored when there is an rdfs:domain" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:domain :A ; schema:domainIncludes :B .""",
      ).schema
      s.classes("A").slots shouldBe Seq(Reference("p"))
      s.classes("B").slots shouldBe empty
    }
  }

  "importing schema:rangeIncludes" should {
    "give the slot the class it names as range" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:p a owl:ObjectProperty ; schema:rangeIncludes :A .""",
      ).schema
      s.slotDefinitions("p").range shouldBe Some(Reference("A"))
    }

    "give the slot any of several classes" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; schema:rangeIncludes :A, :B .""",
      ).schema
      s.slotDefinitions("p").range shouldBe None
      s.slotDefinitions("p").anyOf.flatMap(_.range) shouldBe Seq(Reference("A"), Reference("B"))
    }

    "import a class it names that isn't declared" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:p a owl:ObjectProperty ; schema:rangeIncludes <https://example.org/other/Thing> .""",
      ).schema
      s.classes.keySet should contain("Thing")
      s.slotDefinitions("p").range shouldBe Some(Reference("Thing"))
    }

    "give the slot a type for a datatype" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:p a owl:DatatypeProperty ; schema:rangeIncludes xsd:dateTime .""",
      ).schema
      s.slotDefinitions("p").range shouldBe Some(Reference("datetime"))
    }

    "replace an rdfs:range of rdfs:Resource" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:range rdfs:Resource ; schema:rangeIncludes :A .""",
      ).schema
      s.slotDefinitions("p").range shouldBe Some(Reference("A"))
    }

    "make an rdf:Property with datatypes a data property" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |@prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
          |:p a rdf:Property ; schema:rangeIncludes rdf:langString .""",
      ).schema
      s.slotDefinitions("p").range shouldBe Some(Reference("langstring"))
    }

    "be left out when it names OWL vocabulary" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:p a owl:ObjectProperty ; schema:rangeIncludes :A, owl:Ontology .""",
      ).schema
      s.slotDefinitions("p").range shouldBe Some(Reference("Any"))
      s.slotDefinitions("p").anyOf shouldBe empty
    }

    "be ignored when there is an rdfs:range" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:range :A ; schema:rangeIncludes :B .""",
      ).schema
      s.slotDefinitions("p").range shouldBe Some(Reference("A"))
      s.slotDefinitions("p").anyOf shouldBe empty
    }
  }

  "importing domainIncludes and rangeIncludes of other vocabularies" should {
    "read gist's" in {
      val s = importing(
        """@prefix gist: <https://w3id.org/semanticarts/ns/ontology/gist/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; gist:domainIncludes :A ; gist:rangeIncludes :B .""",
      ).schema
      s.classes("A").slots shouldBe Seq(Reference("p"))
      s.slotDefinitions("p").range shouldBe Some(Reference("B"))
    }

    "read DCMI's" in {
      val s = importing(
        """@prefix dcam: <http://purl.org/dc/dcam/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; dcam:domainIncludes :A ; dcam:rangeIncludes :B .""",
      ).schema
      s.classes("A").slots shouldBe Seq(Reference("p"))
      s.slotDefinitions("p").range shouldBe Some(Reference("B"))
    }
  }

  "importing a restriction LinkML can't express" should {
    "still add the slot to the class" in {
      val result = importing(
        """:A a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty :p ;
          |    owl:someValuesFrom [ a owl:Restriction ; owl:onProperty :q ; owl:hasValue :x ] ] .
          |:p a owl:ObjectProperty .
          |:q a owl:ObjectProperty .""",
      )
      result.schema.classes("A").slots shouldBe Seq(Reference("p"))
      result.schema.classes("A").notes should have length 1
      result.report.warnings.map(_.warningType) should contain("UnimplementedRestriction")
    }

    "add the slot for a qualified cardinality above one" in {
      val s = importing(
        """:A a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty :p ;
          |    owl:qualifiedCardinality "2"^^xsd:nonNegativeInteger ; owl:onClass :B ] .
          |:B a owl:Class .
          |:p a owl:ObjectProperty .""",
      ).schema
      s.classes("A").slots shouldBe Seq(Reference("p"))
    }

    "only add the slot for a qualified minimum of zero" in {
      val result = importing(
        """:A a owl:Class ; rdfs:subClassOf [ a owl:Restriction ; owl:onProperty :p ;
          |    owl:minQualifiedCardinality "0"^^xsd:nonNegativeInteger ; owl:onClass :B ] .
          |:B a owl:Class .
          |:p a owl:ObjectProperty .""",
      )
      result.schema.classes("A").slots shouldBe Seq(Reference("p"))
      result.schema.classes("A").notes shouldBe empty
      result.report.warnings shouldBe empty
    }
  }

  "importing owl:inverseOf" should {
    "add the slot to the classes in the range of its inverse" in {
      val s = importing(
        """:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:domain :A ; rdfs:range :B .
          |:q a owl:ObjectProperty ; owl:inverseOf :p .""",
      ).schema
      s.classes("B").slots shouldBe Seq(Reference("q"))
      s.slotDefinitions("q").domain shouldBe None
    }

    "give the slot the domain of its inverse as range" in {
      val s = importing(
        """:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:domain :A ; rdfs:range :B .
          |:q a owl:ObjectProperty ; owl:inverseOf :p .""",
      ).schema
      s.slotDefinitions("q").range shouldBe Some(Reference("A"))
      s.slotDefinitions("q").inverse shouldBe Some(Reference("p"))
    }

    "work in both directions" in {
      val s = importing(
        """:A a owl:Class .
          |:B a owl:Class .
          |:p a owl:ObjectProperty ; owl:inverseOf :q .
          |:q a owl:ObjectProperty ; rdfs:domain :B ; rdfs:range :A .""",
      ).schema
      s.classes("A").slots shouldBe Seq(Reference("p"))
      s.slotDefinitions("p").range shouldBe Some(Reference("B"))
    }

    "use the schema:domainIncludes and schema:rangeIncludes of its inverse" in {
      val s = importing(
        """@prefix schema: <http://schema.org/> .
          |:A a owl:Class .
          |:B a owl:Class .
          |:C a owl:Class .
          |:p a owl:ObjectProperty ; schema:domainIncludes :A, :B ; schema:rangeIncludes :C .
          |:q a owl:ObjectProperty ; owl:inverseOf :p .""",
      ).schema
      s.classes("C").slots shouldBe Seq(Reference("q"))
      s.slotDefinitions("q").anyOf.flatMap(_.range) shouldBe Seq(Reference("A"), Reference("B"))
    }

    "be ignored when the slot has its own domain and range" in {
      val s = importing(
        """:A a owl:Class .
          |:B a owl:Class .
          |:C a owl:Class .
          |:p a owl:ObjectProperty ; rdfs:domain :A ; rdfs:range :B .
          |:q a owl:ObjectProperty ; owl:inverseOf :p ; rdfs:domain :C ; rdfs:range :C .""",
      ).schema
      s.classes("B").slots shouldBe empty
      s.classes("C").slots shouldBe Seq(Reference("q"))
      s.slotDefinitions("q").range shouldBe Some(Reference("C"))
    }
  }

  "importing IRIs" should {
    "fail on an IRI that isn't a valid URI" in {
      (the[IllegalArgumentException] thrownBy importing(
        """:Person a owl:Class ; owl:equivalentClass <http://other.org/q[2]> .""",
      )).getMessage shouldBe
        "The IRI <http://other.org/q[2]> can't be imported, as it isn't a valid URI"
    }

    "fail on an IRI that would be read back as a CURIE" in {
      (the[IllegalArgumentException] thrownBy importing(
        """:Person a owl:Class .
          |:name a owl:DatatypeProperty ; rdfs:domain :Person ; rdfs:range <xsd:string> .""",
      )).getMessage shouldBe
        "The IRI <xsd:string> can't be imported, as 'xsd' is a prefix in the schema, so the IRI " +
        "would be read back as a CURIE with another meaning"
    }

    "fail on a schema id that isn't a valid URI" in {
      (the[IllegalArgumentException] thrownBy OwlImporter().importWithWarnings(
        stream(
          """@prefix owl: <http://www.w3.org/2002/07/owl#> .
            |<https://example.org/test[1]> a owl:Ontology .
            |<https://example.org/test/Person> a owl:Class .
            |""".stripMargin,
        ),
      )).getMessage should include("The schema id <https://example.org/test[1]> isn't a valid URI")
    }

    "keep a reference that can't be a URI as an annotation" in {
      val result = importing(
        """:Person a owl:Class ;
          |    rdfs:seeAlso <https://example.org/docs>, <https://example.org/a[1]>,
          |        "https://example.org/b c" .""",
      )
      val person = result.schema.classes("Person")
      person.seeAlso.map(_.original) shouldBe Seq("https://example.org/docs")
      person.annotations.values.map(_.extensionValue.toString).mkString should include(
        "https://example.org/a[1]",
      )
    }
  }
}

object OwlImporterSpec {

  private val slotUsageWithoutRange =
    "BUG: The OWL of a class with a `slot_usage` that sets neither `range` nor `any_of` gets an " +
      "extra `owl:allValuesFrom` restriction after it is imported"

  private val allowedStringsNotImported =
    "The importer does not read an `owl:allValuesFrom` with `owl:oneOf` back into " +
      "`equals_string` or `equals_string_in` yet"

  /** Models that do not give the same ontology again, with the reason. */
  private val skipModels: Map[String, String] = Map(
    "allOfInheritance" -> slotUsageWithoutRange,
    "exactlyOneOfInheritance" -> slotUsageWithoutRange,
    "noneOfInheritance" -> slotUsageWithoutRange,
    "exactlyOneOfWidening" -> slotUsageWithoutRange,
    "allOfNoneOfChain" -> slotUsageWithoutRange,
    "requiredOverride" -> slotUsageWithoutRange,
    "importedOverride" -> slotUsageWithoutRange,
    "equalsStringIn" -> allowedStringsNotImported,
  )

  private def stream(text: String) = ByteArrayInputStream(text.getBytes(UTF_8))

  /** Imports `body` as Turtle, with the usual prefixes and an ontology header in front. */
  def importing(body: String): SchemaImporter.Result =
    OwlImporter().importWithWarnings(
      stream(
        """@prefix : <https://example.org/test/> .
        |@prefix owl: <http://www.w3.org/2002/07/owl#> .
        |@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        |@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
        |<https://example.org/test> a owl:Ontology .
        |""".stripMargin + body.stripMargin + "\n",
      ),
    )

  /** Generates OWL, imports it back and loads the schema. Also returns the import warnings. */
  /** By class, `represents_relationship`, and the role, `key` and inlining of each slot that has
    * any of them. The OWL generator writes these as annotations.
    */
  def unexpressed(sv: SchemaView): Map[String, (Boolean, Map[String, Any])] =
    sv.classes.values.flatMap { cv =>
      val slots = cv.attributeViews.flatMap { (n, av) =>
        val s = av.slotView.slot
        val values = (s.relationalRole, s.key && !s.identifier, s.inlined, s.inlinedAsList)
        Option.when(values != (None, false, false, false))(n -> values)
      }
      Option.when(cv.representsRelationship || slots.nonEmpty)(
        cv.name -> (cv.representsRelationship, slots.toMap),
      )
    }.toMap

  def reimport(sv: SchemaView, format: RdfFormat = RdfFormat.Ttl): (SchemaView, Seq[String]) = {
    val text = OwlGenerator(using sv).serialize(OwlGeneratorOptions(format = format))
    val result =
      OwlImporter().importWithWarnings(stream(text), OwlImporterOptions(inputFormat = format))
    val yaml = JsonUtil.write(SchemaCodec.encode(result.schema), JsonOutputFormat.Yaml)
    val loaded = SchemaView.loadSchemaViewFromString(yaml) match {
      case Right(view) => view
      case Left(issues) => throw AssertionError(s"$issues\n$yaml")
    }
    (loaded, result.warnings)
  }

  /** One line per difference between the two ontologies, ignoring prefixes. */
  def difference(a: Ontology, b: Ontology): Seq[String] = {
    val header = Seq(
      Option.when(a.iri != b.iri)(s"iri: ${a.iri} vs ${b.iri}"),
      Option.when(a.versionIri != b.versionIri)(s"version: ${a.versionIri} vs ${b.versionIri}"),
      Option.when(a.imports.toSet != b.imports.toSet)(s"imports: ${a.imports} vs ${b.imports}"),
    ).flatten
    val annotations = (a.annotations.toSet diff b.annotations.toSet).map(x => s"- header $x") ++
      (b.annotations.toSet diff a.annotations.toSet).map(x => s"+ header $x")
    val axioms = (a.axioms.toSet diff b.axioms.toSet).map(x => s"- $x") ++
      (b.axioms.toSet diff a.axioms.toSet).map(x => s"+ $x")
    header ++ annotations.toSeq.sorted ++ axioms.toSeq.sorted
  }
}
