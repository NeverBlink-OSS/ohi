package eu.neverblink.linkml.generator.kotlin

import com.networknt.schema.Schema
import eu.neverblink.linkml.generator.DumpChecks.*
import eu.neverblink.linkml.generator.ClashingNames
import eu.neverblink.linkml.generator.DocumentModels.*
import eu.neverblink.linkml.generator.options.{
  JsonSchemaGeneratorOptions,
  KotlinDateType,
  KotlinGeneratorOptions,
}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.lang.reflect.InvocationTargetException
import scala.util.Try

/** Compiles the generated Kotlin of the catalogue models with kotlinc, for the JVM and for JS, and
  * loads the catalogue's JSON data with it on the JVM. Valid data must load, dump back to the same
  * JSON (or, where noted, equivalent JSON), and the dump must validate against the JSON Schema of
  * the same model. Invalid data must not load.
  */
class KotlinRoundTripSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import KotlinRoundTripSpec.*

  private val booleanExpressions = "Not checked: `all_of`, `none_of` and `exactly_one_of`"
  private val memberConstraints = "Not checked: the constraints of the members of a union"
  private val memberCardinality = "Not checked: cardinality in `any_of` members"
  private val allowedStrings = "Not checked: the string values that a slot or type allows"

  /** Instances to skip: invalid ones that the classes accept, and valid ones that they reject. */
  override val skipInstances: Map[(String, String), String] = Map(
    "unionOf" -> "badPattern" -> memberConstraints,
    "unionOf" -> "negative" -> memberConstraints,
    "nestedExpressions" -> "largeInteger" -> memberConstraints,
    "allOf" -> "matchesFirstOnly" -> booleanExpressions,
    "allOfInheritance" -> "failsBase" -> booleanExpressions,
    "allOfInheritance" -> "failsSlotUsage" -> booleanExpressions,
    "noneOf" -> "matchesMember" -> booleanExpressions,
    "noneOfInheritance" -> "matchesBase" -> booleanExpressions,
    "noneOfInheritance" -> "matchesSlotUsage" -> booleanExpressions,
    "exactlyOneOf" -> "matchesBoth" -> booleanExpressions,
    "exactlyOneOf" -> "matchesNone" -> booleanExpressions,
    "exactlyOneOfInheritance" -> "matchesBothInBase" -> booleanExpressions,
    "exactlyOneOfInheritance" -> "matchesNone" -> booleanExpressions,
    "allOfMixins" -> "failsBase" -> booleanExpressions,
    "allOfMixins" -> "failsMixin" -> booleanExpressions,
    "noneOfMixins" -> "matchesBase" -> booleanExpressions,
    "noneOfMixins" -> "matchesMixin" -> booleanExpressions,
    "exactlyOneOfMixins" -> "matchesBothInBase" -> booleanExpressions,
    "exactlyOneOfMixins" -> "matchesNoneInMixin" -> booleanExpressions,
    "exactlyOneOfWidening" -> "matchesBothInBase" -> booleanExpressions,
    "exactlyOneOfWidening" -> "matchesNoneInSlotUsage" -> booleanExpressions,
    "allOfNoneOfChain" -> "failsBaseAllOf" -> booleanExpressions,
    "allOfNoneOfChain" -> "failsBaseNoneOf" -> booleanExpressions,
    "allOfNoneOfChain" -> "failsChildNoneOf" -> booleanExpressions,
    "allOfNoneOfChain" -> "failsGrandchildNoneOf" -> booleanExpressions,
    "memberCardinality" -> "twoStrings" -> memberCardinality,
    "memberCardinality" -> "integerAndString" -> memberCardinality,
    "memberCardinality" -> "oneInteger" -> memberCardinality,
    "equalsStringIn" -> "colorNotInList" -> allowedStrings,
    "equalsStringIn" -> "homepageNotInList" -> allowedStrings,
    "equalsStringIn" -> "kindNotEqualsString" -> allowedStrings,
    "equalsStringIn" -> "statusNotInTypeList" -> allowedStrings,
    "equalsStringIn" -> "tagNotInList" -> allowedStrings,
  )

  // Known expressiveness limitations
  private val notExact: Map[(String, String), String] = Map(
    "compactDictDocument" -> "entries" -> "An entry that repeats its key is reserialized without it",
    "simpleDictDocument" -> "entries" ->
      "A simple dict entry written as an object is reserialized in the short form",
    "identifierAlias" -> "withKey" -> "An entry that repeats its key is reserialized without it",
  )

  private val variants: Seq[(String, KotlinGeneratorOptions)] = Seq(
    "default" -> KotlinGeneratorOptions(),
    "strict" -> KotlinGeneratorOptions(strict = true),
    "datetime" -> KotlinGeneratorOptions(strict = true, dateType = KotlinDateType.KotlinxDatetime),
  )

  /** Models with names that clash with types used in generated code. */
  private val clashing: Seq[Model] = ClashingNames.catalogue(sv =>
    variants.map((_, options) => KotlinGenerator(using sv).generate(options)),
  )

  private val models: Seq[Model] = catalogue ++ documentForms ++ clashing

  private lazy val outDir: os.Path = os.temp.dir(prefix = "linkml-kotlin-")

  /** The generated file of each model, by variant and model name. */
  private lazy val generated: Map[(String, String), Try[Generated]] =
    (for
      (variant, options) <- variants
      model <- models
    yield {
      val pkg = s"m_${variant}_${safeName(model.name)}"
      val result = Try {
        given SchemaView = model.sv
        val generator = KotlinGenerator()
        val withPackage = options.copy(`package` = Some(pkg))
        val dir = outDir / variant / "src" / pkg
        os.write.over(dir / "Model.kt", generator.generate(withPackage), createFolders = true)
        // The test harness is in the same package and needs Kotlin's own `String`
        val root = generator.rootSerializer(withPackage).filterNot(_ => clashing.contains(model))
        root.foreach(r => os.write.over(dir / "Harness.kt", harness(pkg, r)))
        Generated(pkg, root.isDefined, jsonSchema(model.sv, JsonSchemaGeneratorOptions()))
      }
      (variant, model.name) -> result
    }).toMap

  /** The compiler's messages for each model, by variant, platform and model name. */
  private lazy val compiled: Map[(String, String), Map[String, String]] =
    (for
      (variant, _) <- variants
      platform <- Seq("jvm", "js")
    yield {
      val packages =
        models.flatMap(m => generated((variant, m.name)).toOption.map(m.name -> _.pkg))
      val src = outDir / variant / "src"
      def sources(pkgs: Seq[String]) = pkgs.flatMap { p =>
        os.list(src / p).filter(f => platform == "jvm" || f.last == "Model.kt")
      }
      def compile(pkgs: Seq[String]): Option[String] = {
        val out = outDir / variant / platform
        os.remove.all(out)
        os.makeDir.all(out)
        if platform == "jvm" then KotlinCompiler.jvm(sources(pkgs), out)
        else KotlinCompiler.js(sources(pkgs), out)
      }
      // Compile everything at once; then once more without the models that kotlinc rejected, so
      // that one broken model does not take the others with it
      val all = packages.map(_._2)
      val messages = compile(all).fold(Map.empty[String, String]) { first =>
        val broken = all.filter(p => first.contains(s"/$p/"))
        val errors = broken.map(p => p -> errorsOf(first, p)).toMap
        compile(all.filterNot(broken.contains)).fold(errors)(again =>
          errors ++ all.filterNot(broken.contains).map(_ -> again),
        )
      }
      (variant, platform) -> packages.flatMap((name, pkg) => messages.get(pkg).map(name -> _)).toMap
    }).toMap

  private def errorsOf(messages: String, pkg: String): String =
    messages.linesIterator.filter(_.contains(s"/$pkg/")).mkString("\n")

  private lazy val loaders: Map[String, ClassLoader] =
    variants.map((variant, _) => variant -> KotlinCompiler.loader(outDir / variant / "jvm")).toMap

  /** Fails if the model's Kotlin did not generate or compile for the platform. */
  private def checkCompiled(variant: String, model: String, platform: String): Generated = {
    val gen = generated((variant, model)).get
    compiled((variant, platform)).get(model).foreach(m => fail(s"kotlinc ($platform):\n$m"))
    gen
  }

  /** Loads and dumps a document with the classes of a model. */
  private def load(variant: String, model: String, json: String): Outcome = {
    val gen = checkCompiled(variant, model, "jvm")
    if !gen.hasRoot then cancel("The model has no tree root")
    val harness = Class.forName(s"${gen.pkg}.HarnessKt", true, loaders(variant))
    try Outcome(Some(harness.getMethod("roundTrip", classOf[String]).invoke(null, json).toString))
    catch {
      case e: InvocationTargetException =>
        val cause = e.getCause
        if rejected(cause) then Outcome(None, Some(cause.toString))
        else {
          val trace = java.io.StringWriter()
          cause.printStackTrace(java.io.PrintWriter(trace))
          fail(s"Kotlin failed:\n$trace")
        }
    }
  }

  private def checkValid(variant: String, model: String, document: String, json: String): Unit = {
    val outcome = load(variant, model, json)
    withClue(outcome.error.getOrElse(""))(outcome.dump shouldBe defined)
    val dump = outcome.dump.get
    val errors = schemaErrors(generated((variant, model)).get.schema, dump)
    withClue(s"The dump $dump: ")(errors shouldBe empty)
    withClue("Loading the dump again changes it: ")(
      load(variant, model, dump).dump shouldBe Some(dump),
    )
    // `Instant` writes datetimes in UTC, with only as many digits of the seconds as it needs
    if !notExact.contains((model, document)) && variant != "datetime" then
      withClue(s"The dump $dump differs from the input: ")(sameJson(dump, json) shouldBe true)
  }

  private def checkInvalid(variant: String, model: String, json: String): Unit = {
    val outcome = load(variant, model, json)
    // Without strict, kotlinx.serialization converts values and the schema's constraints are not
    // checked. The strict variant checks the same document.
    if outcome.dump.isDefined && variant == "default" then cancel("Only checked with strict")
    withClue(s"It loaded and dumped as ${outcome.dump.getOrElse("")}: ")(
      outcome.dump shouldBe empty,
    )
  }

  "Kotlin generator" should {
    for (variant, _) <- variants do
      s"generate Kotlin ($variant)" when {
        for entry <- ModelCatalogue.all do
          s"model '${entry.name}'" should {
            "compile for the JVM" in {
              skipModels.get(entry.name).foreach(cancel(_))
              checkCompiled(variant, entry.name, "jvm")
            }
            "compile for JS" in {
              skipModels.get(entry.name).foreach(cancel(_))
              checkCompiled(variant, entry.name, "js")
            }
            for instance <- entry.validInstances.filter(_.json.isDefined).distinct do
              s"load and dump valid instance '${instance.name}'" in {
                processSkip(entry, instance)
                checkValid(variant, entry.name, instance.name, instance.json.get)
              }
            for instance <- entry.invalidInstances.filter(_.json.isDefined).distinct do
              s"reject invalid instance '${instance.name}'" in {
                processSkip(entry, instance)
                checkInvalid(variant, entry.name, instance.json.get)
              }
          }

        for model <- clashing; platform <- Seq("jvm", "js") do
          s"model '${model.name}' ($platform)" in checkCompiled(variant, model.name, platform)

        for model <- documentForms do
          s"load a document of model '${model.name}'" when {
            for (document, json) <- model.valid do
              s"valid document '$document'" in checkValid(variant, model.name, document, json)
            for (document, json) <- model.invalid do
              s"invalid document '$document'" in checkInvalid(variant, model.name, json)
          }
      }

    for strict <- Seq(false, true) do
      s"behave as plain Kotlin classes in Kotlin code (strict = $strict)" in {
        given SchemaView =
          SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(behaviourSchema))
        val dir = os.temp.dir(prefix = "linkml-kotlin-behaviour-")
        val options = KotlinGeneratorOptions(`package` = Some("zoo"), strict = strict)
        os.write(dir / "Model.kt", KotlinGenerator().generate(options))
        os.write(
          dir / "Behaviour.kt",
          behaviourChecks.replace("STRICT = false", s"STRICT = $strict"),
        )
        val sources = Seq(dir / "Model.kt", dir / "Behaviour.kt")
        KotlinCompiler.jvm(sources, dir / "classes").foreach(m => fail(s"kotlinc:\n$m"))
        val behaviour =
          Class.forName("zoo.BehaviourKt", true, KotlinCompiler.loader(dir / "classes"))
        behaviour.getMethod("check").invoke(null) shouldBe ""
      }
  }
}

object KotlinRoundTripSpec {

  final case class Generated(pkg: String, hasRoot: Boolean, schema: Schema)

  /** The dump of a document, or why it was rejected. */
  final case class Outcome(dump: Option[String], error: Option[String] = None)

  /** A file next to a model's that loads and dumps a document, as `HarnessKt.roundTrip`. */
  private def harness(pkg: String, root: String): String =
    s"""package $pkg
       |
       |import kotlinx.serialization.json.Json
       |import kotlinx.serialization.serializer
       |
       |fun roundTrip(json: String): String = Json.encodeToString($root, Json.decodeFromString($root, json))
       |""".stripMargin

  /** Whether the data was rejected rather than the code crashed: kotlinx.serialization and
    * `require` throw `IllegalArgumentException`.
    */
  private def rejected(e: Throwable): Boolean =
    e.isInstanceOf[
      IllegalArgumentException,
    ] && e.getClass.getName != "java.lang.NumberFormatException"

  private val behaviourSchema: String =
    """id: https://example.org/zoo
      |name: zoo
      |prefixes:
      |  ex: https://example.org/zoo/
      |default_prefix: ex
      |imports:
      |  - linkml:types
      |classes:
      |  Zoo:
      |    tree_root: true
      |    attributes:
      |      animals:
      |        range: Animal
      |        multivalued: true
      |        inlined_as_list: true
      |      keepers:
      |        range: Keeper
      |        multivalued: true
      |        inlined: true
      |  Animal:
      |    abstract: true
      |    attributes:
      |      kind:
      |        designates_type: true
      |        required: true
      |      name:
      |        required: true
      |  Lion:
      |    is_a: Animal
      |  Parrot:
      |    is_a: Animal
      |  Keeper:
      |    attributes:
      |      id:
      |        identifier: true
      |        pattern: "^k[0-9]+$"
      |      my-slot:
      |      shift:
      |        range: Shift
      |enums:
      |  Shift:
      |    permissible_values:
      |      day:
      |      night shift:
      |""".stripMargin

  /** Checks the classes of [[behaviourSchema]] from Kotlin code. `check` returns the failures. */
  private val behaviourChecks: String =
    """package zoo
      |
      |import kotlinx.serialization.json.Json
      |
      |const val STRICT = false
      |
      |fun check(): String {
      |    val failures = mutableListOf<String>()
      |    fun expect(ok: Boolean, what: String) {
      |        if (!ok) failures += what
      |    }
      |    val lion = Lion(name = "Leo")
      |    expect(lion.kind == "Lion", "Lion has kind ${lion.kind}")
      |    val keeper = Keeper(id = "k1", mySlot = "x", shift = Shift.NIGHT_SHIFT)
      |    val zoo = Zoo(animals = listOf(lion, Parrot(name = "Polly")), keepers = mapOf("k1" to keeper))
      |    val text = Json.encodeToString(Zoo.serializer(), zoo)
      |    val expected = "{\"animals\":[{\"kind\":\"Lion\",\"name\":\"Leo\"}," +
      |        "{\"kind\":\"Parrot\",\"name\":\"Polly\"}]," +
      |        "\"keepers\":{\"k1\":{\"my-slot\":\"x\",\"shift\":\"night shift\"}}}"
      |    expect(text == expected, "dumped as $text")
      |    val loaded = Json.decodeFromString(Zoo.serializer(), text)
      |    expect(loaded == zoo, "loaded as $loaded")
      |    expect(loaded.animals?.get(1) is Parrot, "the second animal is ${loaded.animals?.get(1)}")
      |    expect(lion.copy(name = "Simba").name == "Simba", "copy")
      |    expect(Shift.NIGHT_SHIFT.toString() == "night shift", "Shift is ${Shift.NIGHT_SHIFT}")
      |    expect(runCatching { Lion(kind = "Parrot", name = "x") }.isFailure, "a Lion with kind Parrot")
      |    expect(runCatching { Keeper(id = "bad") }.isFailure == STRICT, "a Keeper with id bad")
      |    return failures.joinToString("\n")
      |}
      |""".stripMargin
}
