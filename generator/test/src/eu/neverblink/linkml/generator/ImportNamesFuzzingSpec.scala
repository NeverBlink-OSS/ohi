package eu.neverblink.linkml.generator

import eu.neverblink.linkml.generator.neo4j.{Neo4jOntologyGenerator, Neo4jOntologyImporter}
import eu.neverblink.linkml.generator.options.{OwlImporterOptions, RdfFormat, ShaclImporterOptions}
import eu.neverblink.linkml.generator.ossie.{OssieGenerator, OssieImporter}
import eu.neverblink.linkml.generator.owl.OwlImporter
import eu.neverblink.linkml.generator.shacl.ShaclImporter
import eu.neverblink.linkml.generator.util.{SourceNames, UnicodeNames}
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.runtime.SchemaConversionException
import eu.neverblink.linkml.schemaview.{Case, SchemaIssues, SchemaView}
import eu.neverblink.linkml.validation.SchemaError
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8

/** Imports names in many scripts, and checks that no two of them clash or get lost. */
class ImportNamesFuzzingSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  import ImportNamesFuzzingSpec.*
  import UnicodeNames.{letters, names, noShrink}

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 500)

  private def view(schema: SchemaDefinition): SchemaView =
    SchemaIssues.orThrow(SchemaView.loadSchemaView(schema))

  /** Fails if the validator finds an error, such as an empty, non-ASCII or repeated name. */
  private def checkErrors(sv: SchemaView): Unit =
    sv.lintProblems.collect { case e: SchemaError => e.toString } shouldBe empty

  private def checkDistinct(elements: Iterable[String], size: Int): Unit = {
    elements.map(Case.base).toSet should have size size
    elements.exists(Case.base(_).isEmpty) shouldBe false
  }

  "The Ossie importer" should {
    "keep concepts, relationships and values apart, and give their names back" in {
      forAll(names) { all =>
        // Also when prefixed, as a prefix makes a name like `+` one of a letter and a separator
        val ns = all.distinctBy(letters).distinctBy(n => letters("Type " + n))
        val sv = view(OssieImporter().importSchemaFromString(ossie(ns)))
        checkErrors(sv)
        checkDistinct(sv.root.classes.keys, ns.size + 1)
        checkDistinct(sv.root.types.keys ++ sv.root.enums.keys, ns.size + 1)
        val holder = sv.root.classes("HolderClass")
        checkDistinct(holder.attributes.keys, ns.size)

        val back = OssieGenerator(using sv).generate()
        val concepts = back.ontology.map(_.concept).toSet
        concepts should contain allElementsOf (ns ++ ns.map("Type " + _))
          .filter(SourceNames.isEncoded)
        back.ontology.find(_.concept == "HolderClass").get.relationships.map(_.name) shouldBe ns
        sv.enums("ValuesEnum").aliasedNames shouldBe ns
      }
    }

    "refuse only names that differ in naming style" in {
      forAll(names) { ns =>
        try
          checkDistinct(
            OssieImporter().importSchemaFromString(ossie(ns, holder = false)).classes.keys,
            ns.size,
          )
        catch {
          case _: SchemaConversionException =>
            ns.distinctBy(letters).size should be < ns.size
        }
      }
    }
  }

  "The Neo4j importer" should {
    "keep labels, properties and relationship types apart, and give them back" in {
      forAll(names) { ns =>
        val schema = Neo4jOntologyImporter().importSchemaFromString(
          neo4j(ns, slotTypes = ns.map("T " + _), classTypes = ns.map("E " + _)),
        )
        val sv = view(schema)
        checkErrors(sv)
        // Each name is a label, and the type of a relationship with properties
        checkDistinct(schema.classes.keys ++ schema.enums.keys, 2 * ns.size + 2)
        // Each name is a property, and the type of a relationship without properties
        checkDistinct(schema.classes("Holder class").attributes.keys, 2 * ns.size + 1)

        val back = Neo4jOntologyGenerator(using sv).generate().model
        val labels = back.nodes.values.flatMap(_.identifierLabel).toSet
        val types = back.relationships.values.map(_.relationshipType).toSet
        labels should contain allElementsOf ns.filter(SourceNames.isEncoded)
        types should contain allElementsOf (ns.map("T " + _) ++ ns.map("E " + _))
          .filter(SourceNames.isEncoded)
        back.nodes("holder-class").properties.keySet should contain allElementsOf ns
        back.nodes("holder-class").properties("values").oneOf shouldBe enumValues(ns)
        // Names stay the same in a second import
        val again = Neo4jOntologyImporter().importSchemaFromString(
          Neo4jOntologyGenerator(using sv).serialize(),
        )
        again.classes.keySet shouldBe schema.classes.keySet
        again.classes("Holder class").attributes.keySet shouldBe
          schema.classes("Holder class").attributes.keySet
      }
    }

    "keep a property and a relationship with the same name apart" in {
      forAll(names) { ns =>
        val schema = Neo4jOntologyImporter().importSchemaFromString(neo4j(ns, slotTypes = ns))
        checkErrors(view(schema))
        checkDistinct(schema.classes.keys ++ schema.enums.keys, ns.size + 2)
        checkDistinct(schema.classes("Holder class").attributes.keys, 2 * ns.size + 1)
      }
    }

    "keep a label and a relationship type with the same name apart, and give both back" in {
      forAll(names) { ns =>
        val schema = Neo4jOntologyImporter().importSchemaFromString(neo4j(ns, classTypes = ns))
        val sv = view(schema)
        checkErrors(sv)
        checkDistinct(schema.classes.keys ++ schema.enums.keys, 2 * ns.size + 2)

        val back = Neo4jOntologyGenerator(using sv).generate().model
        val encoded = ns.filter(SourceNames.isEncoded)
        back.nodes.values.flatMap(_.identifierLabel) should contain allElementsOf encoded
        back.relationships.values.map(_.relationshipType) should contain allElementsOf encoded
      }
    }
  }

  private def checkIris(ns: List[String], importOf: List[String] => SchemaDefinition): Unit = {
    val schema = importOf(ns)
    val sv = view(schema)
    checkErrors(sv)
    ns.foreach { n =>
      sv.classes.values.count(_.uriStr == iri("C" + n)) shouldBe 1
      sv.slotDefinitions.values.count(_.uriStr == iri("p" + n)) shouldBe 1
    }
    checkDistinct(schema.classes.keys, ns.size)
    checkDistinct(schema.slotDefinitions.keys, ns.size)
    // A name doesn't depend on the other names in the document
    val distinct = ns.distinctBy(n => letters("C" + n)).filter(n => SourceNames.isEncoded("C" + n))
    val classes = importOf(distinct).classes.keySet
    distinct.foreach(n => classes should contain allElementsOf importOf(List(n)).classes.keySet)
  }

  "The OWL importer" should {
    "keep classes and properties apart, with names that don't depend on each other" in {
      forAll(names)(checkIris(_, ns => OwlImporter().importSchema(stream(owl(ns)), nt)))
    }

    "keep individuals of an enum apart" in {
      forAll(names) { ns =>
        val sv = view(OwlImporter().importSchema(stream(owlEnum(ns)), nt))
        checkErrors(sv)
        val values = sv.enums("Values").derivedValues
        values.map(_.uriStr).toSet shouldBe ns.map(n => iri("C" + n)).toSet
        checkDistinct(values.map(_.pv.text), ns.size)
      }
    }
  }

  "The SHACL importer" should {
    "keep classes and properties apart, with names that don't depend on each other" in {
      forAll(names)(checkIris(_, ns => ShaclImporter().importSchema(stream(shacl(ns)), shaclNt)))
    }

    "keep the values of `sh:in` apart" in {
      forAll(names) { ns =>
        val sv = view(ShaclImporter().importSchema(stream(shaclEnum(ns)), shaclNt))
        checkErrors(sv)
        val values = sv.enums.values.flatMap(_.derivedValues).toSeq
        values.map(_.uriStr).toSet shouldBe ns.map(n => iri("C" + n)).toSet
        checkDistinct(values.map(_.pv.text), ns.size)
      }
    }
  }
}

object ImportNamesFuzzingSpec {

  private def quoted(s: String): String =
    "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

  private def mapping(entries: Iterable[(String, String)]): String =
    entries.map((k, v) => s"${quoted(k)}: $v").mkString("{", ", ", "}")

  /** An entity type and a value type for each name, and one of each that has all names in it. */
  private def ossie(names: List[String], holder: Boolean = true): String = {
    val entities = names.map(n => s"""{"name": ${quoted(n)}, "type": "EntityType"}""")
    val others =
      if !holder then Nil
      else {
        val relationships = names.map(n =>
          s"""{"name": ${quoted(n)}, "roles": [{"concept": "String"}],
             | "multiplicity": "ManyToOne", "verbalizes": ["{HolderClass} has {String}"]}"""
            .stripMargin,
        )
        val in = names.map(n => "'" + n.replace("'", "''") + "'").mkString(", ")
        names.map(n =>
          s"""{"name": ${quoted("Type " + n)}, "type": "ValueType", "extends": ["String"]}""",
        ) ++ Seq(
          s"""{"name": "HolderClass", "type": "EntityType",
             | "relationships": [${relationships.mkString(", ")}]}""".stripMargin,
          s"""{"name": "ValuesEnum", "type": "ValueType", "extends": ["String"],
             | "requires": [${quoted(s"ValuesEnum IN ($in)")}]}""".stripMargin,
        )
      }
    s"""{"version": "0.3.0.dev0", "name": "fuzz",
       | "concepts": [${(entities ++ others).mkString(", ")}]}""".stripMargin
  }

  /** Values that differ only in naming style are kept, but the validator reports them. */
  private def enumValues(names: List[String]): List[String] =
    names.distinctBy(UnicodeNames.letters)

  /** A node for each name, and one that has a property for each name, and the relationships.
    *
    * @param classTypes
    *   Types of the relationships with a property, which become classes.
    */
  private def neo4j(
      names: List[String],
      slotTypes: List[String] = Nil,
      classTypes: List[String] = Nil,
  ): String = {
    val nodes = names.zipWithIndex.map((n, i) => s"n$i" -> s"""{"label": ${quoted(n)}}""")
    val properties = names.map(_ -> """{"type": "STRING"}""") :+
      "values" -> s"""{"type": "STRING", "one_of": [${enumValues(names).map(quoted).mkString(
          ", ",
        )}]}"""
    val holder = s"""{"label": "Holder class", "properties": ${mapping(properties)}}"""
    val ends = """"from": {"node": "holder"}, "to": {"node": "n0"}"""
    val slots =
      slotTypes.zipWithIndex.map((t, i) => s"slot$i" -> s"""{"type": ${quoted(t)}, $ends}""")
    val classes =
      classTypes.zipWithIndex.map((t, i) => s"class$i" -> s"""{"type": ${quoted(t)}, $ends,
           | "properties": {"since": {"type": "DATE"}}}""".stripMargin)
    s"""{"version": "1", "id": "fuzz", "nodes": ${mapping(nodes :+ "holder" -> holder)},
       | "relationships": ${mapping(slots ++ classes)}}""".stripMargin
  }

  private val nt = OwlImporterOptions(inputFormat = RdfFormat.Nt)
  private val shaclNt = ShaclImporterOptions(inputFormat = RdfFormat.Nt)

  private def iri(name: String): String =
    "https://example.org/fuzz#" + URLEncoder.encode(name, UTF_8.name)

  private val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
  private val owlNs = "http://www.w3.org/2002/07/owl#"
  private val sh = "http://www.w3.org/ns/shacl#"

  private def triple(s: String, p: String, o: String): String = s"<$s> <$p> <$o> .\n"

  private val ontology =
    triple("https://example.org/fuzz", rdf + "type", owlNs + "Ontology")

  private def owl(names: List[String]): String =
    ontology + names.map(n =>
      triple(iri("C" + n), rdf + "type", owlNs + "Class") +
        triple(iri("p" + n), rdf + "type", owlNs + "ObjectProperty"),
    ).mkString

  /** A collection of the IRIs, as triples about `_:l0`, `_:l1` and so on. */
  private def list(names: List[String]): String =
    names.zipWithIndex.map { (n, i) =>
      val rest = if i == names.size - 1 then s"<${rdf}nil>" else s"_:l${i + 1}"
      s"_:l$i <${rdf}first> <${iri("C" + n)}> .\n_:l$i <${rdf}rest> $rest .\n"
    }.mkString

  private def owlEnum(names: List[String]): String =
    ontology + triple(iri("Values"), rdf + "type", owlNs + "Class") +
      s"<${iri("Values")}> <${owlNs}equivalentClass> _:e .\n" +
      s"_:e <${rdf}type> <${owlNs}Class> .\n_:e <${owlNs}oneOf> _:l0 .\n" + list(names)

  private def shape(name: String, property: String, i: Int, value: String): String =
    triple(iri("C" + name), rdf + "type", sh + "NodeShape") +
      triple(iri("C" + name), sh + "targetClass", iri("C" + name)) +
      s"<${iri("C" + name)}> <${sh}property> _:p$i .\n" +
      s"_:p$i <${sh}path> <${iri("p" + property)}> .\n" + s"_:p$i $value .\n"

  private def shacl(names: List[String]): String =
    names.zipWithIndex.map((n, i) =>
      shape(n, n, i, s"<${sh}datatype> <http://www.w3.org/2001/XMLSchema#string>"),
    ).mkString

  private def shaclEnum(names: List[String]): String =
    shape("Shape", "value", 0, s"<${sh}in> _:l0") + list(names)

  private def stream(text: String): ByteArrayInputStream =
    ByteArrayInputStream(text.getBytes(UTF_8))
}
