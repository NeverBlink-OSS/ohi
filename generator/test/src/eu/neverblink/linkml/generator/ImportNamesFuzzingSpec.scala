package eu.neverblink.linkml.generator

import eu.neverblink.linkml.generator.neo4j.{Neo4jOntologyGenerator, Neo4jOntologyImporter}
import eu.neverblink.linkml.generator.options.{
  OwlGeneratorOptions,
  OwlImporterOptions,
  RdfFormat,
  ShaclImporterOptions,
}
import eu.neverblink.linkml.generator.ossie.{OssieGenerator, OssieImporter}
import eu.neverblink.linkml.generator.owl.{OwlGenerator, OwlImporter}
import eu.neverblink.linkml.generator.shacl.ShaclImporter
import eu.neverblink.linkml.generator.util.{SourceName, UnicodeNames}
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.runtime.SchemaConversionException
import eu.neverblink.linkml.schemaview.{Case, SchemaIssues, SchemaView}
import eu.neverblink.linkml.validation.SchemaError
import org.scalacheck.{Gen, Shrink}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8

/** Checks that importers don't lose or merge names in any script. */
class ImportNamesFuzzingSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  import ImportNamesFuzzingSpec.*
  import UnicodeNames.{letters, names, noShrink}

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 500)

  private def view(schema: SchemaDefinition): SchemaView =
    SchemaIssues.orThrow(SchemaView.loadSchemaView(schema))

  /** Fails on validation errors, such as an empty or non-ASCII name. */
  private def checkErrors(sv: SchemaView): Unit =
    sv.lintProblems.collect { case e: SchemaError => e.toString } shouldBe empty

  private def checkDistinct(elements: Iterable[String], size: Int): Unit = {
    elements.map(Case.base).toSet should have size size
    elements.exists(Case.base(_).isEmpty) shouldBe false
  }

  "The Ossie importer" should {
    "keep concepts, relationships and values apart, and give their names back" in {
      forAll(names) { all =>
        // `.` and `-` are different names, but `Type .` and `Type -` only differ in style
        val ns = all.distinctBy(letters).distinctBy(n => letters("Type " + n))
        val sv = view(OssieImporter().importSchemaFromString(ossie(ns)))
        checkErrors(sv)
        checkDistinct(sv.root.classes.keys, ns.size + 1)
        checkDistinct(sv.root.types.keys ++ sv.root.enums.keys, ns.size + 1)
        val holder = sv.root.classes("HolderClass")
        checkDistinct(holder.attributes.keys, ns.size)

        val back = OssieGenerator(using sv).generate()
        val concepts = back.ontology.map(_.concept.verbatim).toSet
        concepts should contain allElementsOf (ns ++ ns.map("Type " + _))
          .filter(SourceName(_).isEncoded)
        back.ontology.find(_.concept.verbatim == "HolderClass").get.relationships.map(
          _.name.verbatim,
        ) shouldBe ns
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
        // A label and a relationship type with properties for each name
        checkDistinct(schema.classes.keys ++ schema.enums.keys, 2 * ns.size + 2)
        // A property and a relationship type without properties for each name
        checkDistinct(schema.classes("Holder class").attributes.keys, 2 * ns.size + 1)

        val back = Neo4jOntologyGenerator(using sv).generate().model
        val labels = back.nodes.values.flatMap(_.identifierLabel).map(_.verbatim).toSet
        val types = back.relationships.values.map(_.relationshipType.verbatim).toSet
        labels should contain allElementsOf ns.filter(SourceName(_).isEncoded)
        types should contain allElementsOf (ns.map("T " + _) ++ ns.map("E " + _))
          .filter(SourceName(_).isEncoded)
        back.nodes("holder-class").properties.keySet should contain allElementsOf ns
        back.nodes("holder-class").properties("values").oneOf shouldBe enumValues(ns)
        // A second import gives the same names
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
        val encoded = ns.filter(SourceName(_).isEncoded)
        back.nodes.values.flatMap(_.identifierLabel).map(
          _.verbatim,
        ) should contain allElementsOf encoded
        back.relationships.values.map(
          _.relationshipType.verbatim,
        ) should contain allElementsOf encoded
      }
    }
  }

  "The Neo4j importer, with inheritance" should {
    "keep names apart in parents and children, and give the same schema in a round trip" in {
      given Shrink[List[Int]] = Shrink.shrinkAny
      forAll(names, Gen.listOfN(60, Gen.choose(0, 5))) { (ns, picks) =>
        val text = hierarchy(ns, picks)
        val schema = Neo4jOntologyImporter().importSchemaFromString(text)
        val sv = view(schema)
        checkErrors(sv)
        // Each class has all of its own and inherited properties and relationships
        sv.classes.values.filter(_.name.startsWith("Level")).foreach { cv =>
          val (properties, relationships) =
            cv.derivedAttributes.values.map(_.slot).partition(_.range.exists(_.value == "string"))
          val wanted = cv.ancestorsWithSelf.map(c => attributesAt(ns, picks, c.name))
          properties.map(s => s.alias.getOrElse(s.name)).toSet shouldBe wanted.flatMap(_._1).toSet
          relationships should have size wanted.flatMap(_._2).toSet.size
        }
        val generated = Neo4jOntologyGenerator(using sv).serialize()
        val again = Neo4jOntologyImporter().importSchemaFromString(generated)
        def shape(v: SchemaView) = v.classes.values.flatMap(cv =>
          (cv.name, cv.cls.isA, cv.cls.mixins) +:
            cv.derivedAttributes.values.map(a =>
              (cv.name, a.name, a.slot.alias, a.slot.range),
            ).toSeq,
        ).toSet
        val (before, after) = (shape(sv), shape(view(again)))
        (before -- after, after -- before) shouldBe (Set.empty, Set.empty)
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
    val distinct = ns.distinctBy(n => letters("C" + n)).filter(n => SourceName("C" + n).isEncoded)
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
        // Each value is also the only one that some class allows
        val out = OwlGenerator(using sv).serialize(OwlGeneratorOptions(format = RdfFormat.Nt))
        ns.foreach(n => out should include(s"<${owlNs}hasValue> <${iri("C" + n)}>"))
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

  /** An entity type and a value type for each name. `HolderClass` has a relationship for each name,
    * and `ValuesEnum` a value.
    */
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

  /** Leaves out values that only differ in naming style. The validator reports those. */
  private def enumValues(names: List[String]): List[String] =
    names.distinctBy(UnicodeNames.letters)

  /** A node for each name, and a holder node with a property for each name.
    *
    * @param classTypes
    *   Types of relationships with a property. The importer makes classes of them.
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

  /** The properties and relationship types of a class in [[hierarchy]]. A property and a type can
    * have the same name, also in different classes.
    */
  private def attributesAt(
      names: List[String],
      picks: List[Int],
      cls: String,
  ): (Set[String], Set[String]) = {
    val level = cls.last - '0'
    val picked = names.zipWithIndex.map((n, i) => n -> picks((i * 4 + level) % picks.size))
    (
      picked.collect { case (n, 0 | 1) => n }.toSet,
      picked.collect { case (n, 1 | 2) => n }.toSet,
    )
  }

  /** `Level0` to `Level3`, where `Level1` and `Level2` extend `Level0`, and `Level3` both. */
  private def hierarchy(names: List[String], picks: List[Int]): String = {
    val implied = Seq("", "Level0", "Level0", "Level0, Level1, Level2")
    val levels = implied.indices.map { i =>
      val (properties, types) = attributesAt(names, picks, s"Level$i")
      val node = s"level$i" ->
        s"""{"labels": {"identifier": "Level$i", "implied": [${implied(i)}]},
           | "properties": ${mapping(properties.map(_ -> """{"type": "STRING"}"""))}}""".stripMargin
      val relationships = types.zipWithIndex.map((t, j) =>
        s"r$i-$j" ->
          s"""{"type": ${quoted(t)}, "from": {"node": "level$i"}, "to": {"node": "target"}}""",
      )
      (node, relationships)
    }
    val nodes = levels.map(_._1) :+ "target" -> """{"label": "Target"}"""
    s"""{"version": "1", "id": "fuzz", "nodes": ${mapping(nodes)},
       | "relationships": ${mapping(levels.flatMap(_._2))}}""".stripMargin
  }

  private val nt = OwlImporterOptions(inputFormat = RdfFormat.Nt)
  private val shaclNt = ShaclImporterOptions(inputFormat = RdfFormat.Nt)

  private def iri(name: String): String =
    "https://example.org/fuzz#" + URLEncoder.encode(name, UTF_8.name).replace("+", "%20")

  private val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
  private val rdfs = "http://www.w3.org/2000/01/rdf-schema#"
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

  /** An RDF list of the IRIs. Its first node is `_:l0`. */
  private def list(names: List[String]): String =
    names.zipWithIndex.map { (n, i) =>
      val rest = if i == names.size - 1 then s"<${rdf}nil>" else s"_:l${i + 1}"
      s"_:l$i <${rdf}first> <${iri("C" + n)}> .\n_:l$i <${rdf}rest> $rest .\n"
    }.mkString

  private def owlEnum(names: List[String]): String =
    ontology + triple(iri("Values"), rdf + "type", owlNs + "Class") +
      s"<${iri("Values")}> <${owlNs}equivalentClass> _:e .\n" +
      s"_:e <${rdf}type> <${owlNs}Class> .\n_:e <${owlNs}oneOf> _:l0 .\n" + list(names) +
      triple(iri("status"), rdf + "type", owlNs + "ObjectProperty") +
      triple(iri("status"), rdfs + "range", iri("Values")) +
      names.zipWithIndex.map { (n, i) =>
        triple(iri(s"User$i"), rdf + "type", owlNs + "Class") +
          s"<${iri(s"User$i")}> <${rdfs}subClassOf> _:r$i .\n" +
          s"_:r$i <${rdf}type> <${owlNs}Restriction> .\n" +
          s"_:r$i <${owlNs}onProperty> <${iri("status")}> .\n" +
          s"_:r$i <${owlNs}hasValue> <${iri("C" + n)}> .\n"
      }.mkString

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
