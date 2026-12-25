package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.net.URLClassLoader
import scala.util.{Failure, Success, Try}

/** Runs the codecs of [[CsvCodecDerivation]] on the catalogue. The value read from each valid
  * `data.json` must be the same after writing it as CSV and reading that. Each valid `data.csv`
  * must give the same value as the `data.json` next to it, and invalid ones must not be read.
  *
  * JVM-only: it needs the Scala compiler.
  */
class CsvCatalogueSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  override val skipModels: Map[String, String] = Map.empty

  override val skipInstances: Map[(String, String), String] = {
    val constraints = "Not checked: constraints on values, such as ranges, patterns and lengths"
    val otherDocument =
      "Not checked: whether a reference is to an object that exists, as it isn't in the document"
    val objectInUnion =
      "The generated class has no type for the object of an `any_of` slot, so its JSON can't be read"
    Map(
      "constraints" -> "floatAboveMaximum" -> constraints,
      "constraints" -> "intBelowMinimum" -> constraints,
      "constraints" -> "stringNotMatchingPattern" -> constraints,
      "constraintsOnTypes" -> "floatAboveMaximum" -> constraints,
      "constraintsOnTypes" -> "intBelowMinimum" -> constraints,
      "constraintsOnTypes" -> "stringNotMatchingPattern" -> constraints,
      "mixinFacets" -> "tooLarge" -> constraints,
      "typed" -> "notDate" -> "Not checked: whether a date is valid",
      "referenceInteger" -> "nonInteger" ->
        "Not checked: the type of the identifier that a reference holds",
      "reference" -> "duplicateId" -> otherDocument,
      "reference" -> "missing" -> otherDocument,
      "anyOfClassRanges" -> "command" -> objectInUnion,
      "anyOfInlinedList" -> "both" -> objectInUnion,
      "anyOfTypeOrClass" -> "object" -> objectInUnion,
    )
  }

  /** Models with a type that `LinkmlYamlCodec` has no codec for, so their JSON can't be read. */
  private val noMacro = Set("typed", "constraints", "constraintsOnTypes")

  private val models = ModelCatalogue.all

  private def packageOf(entry: ModelCatalogue.Entry) = s"generated.csv${models.indexOf(entry)}"

  /** Reads the JSON of an instance, or gives None if `LinkmlYamlCodec` can't read the model. */
  private def readJson(entry: ModelCatalogue.Entry, d: CsvDriver, json: String): Option[AnyRef] =
    Option.when(!noMacro.contains(entry.name))(d.fromJson(json))

  /** The generated sources, or why there is no codec. */
  private def sourcesFor(
      entry: ModelCatalogue.Entry,
  ): Either[String, Iterable[(String, String)]] = {
    val pkg = packageOf(entry)
    val options = ScalaGeneratorOptions(`package` = pkg)
    val generator = ScalaGenerator(using entry.model)
    val model = generator.model(options)
    val codec =
      ScalaDeriveGenerator(using entry.model).generate(options, Seq(CsvCodecDerivation()))
    codec.head._2.linesIterator.find(_.contains("// No codec: ")) match {
      case Some(line) => Left(line.trim)
      case None =>
        val root = model.document.map(_.name).getOrElse(model.treeRoot.get.scalaType)
        Right(
          generator.generate(options) ++ codec ++ Seq(
            CsvDriver.source(
              pkg,
              root,
              CsvCodecDerivation.objectName(model),
              !noMacro.contains(entry.name),
            ),
          ),
        )
    }
  }

  private lazy val sources = models.map(e => e.name -> Try(sourcesFor(e))).toMap

  private lazy val compiled = ScalaBatchCompiler.compile(
    sources.collect { case (name, Success(Right(files))) => name -> files }.toSeq,
  )

  private lazy val loader =
    URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader)

  private def driver(entry: ModelCatalogue.Entry): CsvDriver = sources(entry.name) match {
    case Failure(e) => throw e
    case Success(Left(why)) => cancel(why)
    case Success(Right(_)) =>
      compiled.errors.get(entry.name).foreach(e => fail(s"compiler output:\n$e"))
      CsvDriver(loader, packageOf(entry))
  }

  /** Whether a CSV of the catalogue has the columns that the Frictionless generator describes,
    * which differ from those of the codec: a list or a language string is JSON in a cell, and a
    * list of language strings is a column.
    */
  private def isFrictionless(entry: ModelCatalogue.Entry, csv: String): Boolean =
    entry.name == "langString" || csv.contains("\"[") || csv.contains("\"{")

  private def roundTrip(d: CsvDriver, value: AnyRef): Unit = {
    val files = d.toCsv(value)
    withClue(files.map((name, text) => s"$name\n$text").mkString("\n", "\n", "\n")) {
      d.fromCsv(files.toMap) shouldBe value
    }
  }

  "A generated CSV codec" should {
    for entry <- models do
      s"work for model '${entry.name}'" when {
        "compiled" in driver(entry)

        for valid <- entry.validInstances.distinct do {
          if valid.json.isDefined then
            s"valid JSON instance '${valid.name}'" in {
              processSkip(entry, valid)
              val d = driver(entry)
              roundTrip(
                d,
                readJson(entry, d, valid.json.get)
                  .getOrElse(cancel("LinkmlYamlCodec can't read the JSON")),
              )
            }
          if valid.csv.isDefined then
            s"valid CSV instance '${valid.name}'" in {
              processSkip(entry, valid)
              val d = driver(entry)
              if isFrictionless(entry, valid.csv.get) then
                cancel("it has the columns that the Frictionless generator describes")
              val value = d.fromCsv(Map(d.rootFile -> valid.csv.get))
              valid.json.flatMap(readJson(entry, d, _)).foreach(value shouldBe _)
              roundTrip(d, value)
            }
        }
        for invalid <- entry.invalidInstances.distinct if invalid.csv.isDefined do
          s"reject invalid CSV instance '${invalid.name}'" in {
            processSkip(entry, invalid)
            val d = driver(entry)
            Try(d.fromCsv(Map(d.rootFile -> invalid.csv.get)))
              .foreach(value => fail(s"It was read as $value"))
          }
      }
  }
}
