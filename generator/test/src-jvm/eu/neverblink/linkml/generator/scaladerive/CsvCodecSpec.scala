package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.csv.CsvException
import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.net.URLClassLoader

/** Shows the files that [[CsvCodecDerivation]] makes for one schema with each kind of slot, and
  * checks the errors.
  *
  * JVM-only: it needs the Scala compiler.
  */
class CsvCodecSpec extends AnyWordSpec, Matchers {
  private val schema =
    """id: https://example.org/clinic
      |name: clinic
      |prefixes:
      |  linkml: https://w3id.org/linkml/
      |  ex: https://example.org/clinic/
      |default_prefix: ex
      |imports:
      |  - linkml:types
      |default_range: string
      |types:
      |  langstring:
      |    base: LocalizedText
      |  StringOrInteger:
      |    union_of: [string, integer]
      |enums:
      |  Status:
      |    permissible_values:
      |      active:
      |      left:
      |classes:
      |  Any:
      |    class_uri: linkml:Any
      |  Clinic:
      |    tree_root: true
      |    attributes:
      |      name: {rank: 1, required: true}
      |      title: {rank: 2, range: langstring}
      |      owners: {rank: 3, range: Owner, multivalued: true, inlined: true}
      |      topics: {rank: 4, range: Topic, multivalued: true, inlined_as_list: true}
      |      notes: {rank: 5, range: langstring, multivalued: true}
      |  Owner:
      |    attributes:
      |      id: {rank: 1, identifier: true}
      |      status: {rank: 2, range: Status}
      |      emails: {rank: 3, multivalued: true}
      |      address: {rank: 4, range: Address}
      |      pets: {rank: 5, range: Pet, multivalued: true, inlined_as_list: true}
      |      code: {rank: 6, range: StringOrInteger}
      |      extra: {rank: 7, range: Any}
      |  Address:
      |    attributes:
      |      street: {rank: 1}
      |      city: {rank: 2}
      |  Pet:
      |    abstract: true
      |    attributes:
      |      type: {rank: 1, designates_type: true}
      |      name: {rank: 2}
      |      visits: {rank: 3, range: Visit, multivalued: true, inlined_as_list: true}
      |  Cat:
      |    is_a: Pet
      |    attributes:
      |      indoor: {rank: 4, range: boolean}
      |  Dog:
      |    is_a: Pet
      |    attributes:
      |      weight: {rank: 4, range: integer}
      |  Visit:
      |    attributes:
      |      date: {rank: 1, required: true}
      |      reason: {rank: 2}
      |  Topic:
      |    attributes:
      |      label: {rank: 1, required: true}
      |      parts: {rank: 2, range: Topic, multivalued: true, inlined_as_list: true}
      |""".stripMargin

  private val document =
    """name: Vets
      |title: {en: Animal clinic, pl: Przychodnia}
      |owners:
      |  anna:
      |    status: active
      |    emails: ["a@example.org", "a|b@example.org"]
      |    address: {street: "Main St 1, flat 2", city: Lublin}
      |    code: 42
      |    pets:
      |      - {type: Cat, name: Filemon, indoor: true}
      |      - type: Dog
      |        name: Reksio
      |        weight: 20
      |        visits: [{date: 2026-01-02, reason: vaccine}, {date: 2026-03-04}]
      |  bob:
      |    status: left
      |    code: A1
      |    extra: {a: [1, 2]}
      |topics:
      |  - label: surgery
      |    parts: [{label: teeth, parts: [{label: molars}]}, {label: bones}]
      |notes: [Closed on Sundays, {en: Ring twice}]
      |""".stripMargin

  private val expected = Map(
    "Clinic.csv" ->
      """name,title,title@en,title@pl,topics
        |Vets,,Animal clinic,Przychodnia,1
        |""".stripMargin,
    "owners.csv" ->
      """id,status,emails,address.street,address.city,code,extra
        |anna,active,a@example.org|a\|b@example.org,"Main St 1, flat 2",Lublin,42,
        |bob,left,,,,A1,"a:
        |  - 1
        |  - 2"
        |""".stripMargin,
    "owners.pets.csv" ->
      """owners.id,_row,type,name,indoor,weight
        |anna,1,Cat,Filemon,true,
        |anna,2,Dog,Reksio,,20
        |""".stripMargin,
    "owners.pets.visits.csv" ->
      """owners.pets._row,date,reason
        |2,2026-01-02,vaccine
        |2,2026-03-04,
        |""".stripMargin,
    "Topic.csv" ->
      """_row,label,parts
        |1,surgery,2|4
        |2,teeth,3
        |3,molars,
        |4,bones,
        |""".stripMargin,
    "notes.csv" ->
      """value,value@en
        |Closed on Sundays,
        |,Ring twice
        |""".stripMargin,
  )

  private val pkg = "generated.clinic"

  private lazy val driver: CsvDriver = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
    val options = ScalaGeneratorOptions(`package` = pkg)
    val model = ScalaGenerator().model(options)
    val sources = ScalaGenerator().generate(options) ++
      ScalaDeriveGenerator().generate(options, Seq(CsvCodecDerivation())) ++
      Seq(
        CsvDriver.source(
          pkg,
          model.treeRoot.get.scalaType,
          CsvCodecDerivation.objectName(model),
          json = true,
        ),
      )
    val compiled = ScalaBatchCompiler.compile(Seq("clinic" -> sources))
    compiled.errors.get("clinic").foreach(e => fail(s"compiler output:\n$e"))
    CsvDriver(
      URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader),
      pkg,
    )
  }

  private def writeError(yaml: String): String =
    the[CsvException].thrownBy(driver.toCsv(driver.fromJson(yaml))).getMessage

  /** The error for the expected files with some of them replaced. */
  private def readError(files: (String, String)*): String =
    the[CsvException].thrownBy(driver.fromCsv(files.toMap)).getMessage

  private def edited(file: String, from: String, to: String): String =
    readError((expected + (file -> expected(file).replace(from, to))).toSeq*)

  "A generated CSV codec" should {
    "write each kind of slot without JSON" in {
      val files = driver.toCsv(driver.fromJson(document))
      files.foreach { (name, text) =>
        withClue(name)(text shouldBe expected(name))
      }
      files.map(_._1) should contain theSameElementsAs expected.keys
    }

    "read the files" in {
      driver.fromCsv(expected) shouldBe driver.fromJson(document)
    }

    "read columns and rows in any order" in {
      val topics = "parts,label,_row\n,bones,d\nb|d,surgery,a\nc,teeth,b\n,molars,c\n"
      // The rows that no row refers to are found from the column of the document
      val clinic = "topics,title@pl,name,title@en\na,Przychodnia,Vets,Animal clinic\n"
      driver.fromCsv(expected ++ Map("Topic.csv" -> topics, "Clinic.csv" -> clinic)) shouldBe
        driver.fromJson(document)
    }

    "refuse to write what would be lost" in {
      writeError("{name: a, owners: {x: {address: {}}}}") should
        include("'address' is an object with no values")
      writeError("{name: a, owners: {x: {code: \"42\"}}}") should
        include("'42' would be read as a value of another type")
    }

    "refuse files with something that has no place in the value" in {
      edited("owners.pets.csv", "anna,1", "eve,1") should
        include("there is no object in owners.csv for it, with owners.id = eve")
      edited("owners.pets.csv", "Filemon,true,", "Filemon,true,5") should
        include("column 'weight' has a value, but objects of this type don't have it")
      edited("owners.csv", "id,status", "id,state") should include("unknown column 'state'")
      edited("Topic.csv", "3,molars,", "3,molars,2") should include("this object holds itself")
      edited("Topic.csv", "surgery,2|4", "surgery,2") should include("no row refers to it")
      edited("Topic.csv", "surgery,2|4", "surgery,2|9") should include("refers to row '9'")
      edited("owners.csv", "bob,left", "anna,left") should include("same key, anna")
      edited("owners.csv", "bob,left", "bob,gone") should include("a value of the enum Status")
      edited("Clinic.csv", "Vets", "") should include("column 'name' is required")
      readError("pets.csv" -> "") should include("pets.csv is not one of the tables")
    }
  }
}
