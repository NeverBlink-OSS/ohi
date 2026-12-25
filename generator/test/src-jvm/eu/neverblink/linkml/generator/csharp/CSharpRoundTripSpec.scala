package eu.neverblink.linkml.generator.csharp

import com.networknt.schema.Schema
import eu.neverblink.linkml.generator.DocumentModels.*
import eu.neverblink.linkml.generator.DumpChecks.*
import eu.neverblink.linkml.generator.options.{CSharpDateType, CSharpGeneratorOptions}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.util.Try

/** Compiles the generated C# of the catalogue models and loads the catalogue's JSON data with it.
  * Valid data must load, dump back to the same JSON (or, where noted, equivalent JSON), and the
  * dump must validate against the JSON Schema of the same model. Invalid data must not load.
  */
class CSharpRoundTripSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec, BeforeAndAfterAll {
  import CSharpRoundTripSpec.*

  private lazy val temp: os.Path = os.temp.dir(prefix = "linkml-csharp-")

  override protected def afterAll(): Unit = os.remove.all(temp)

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

  private val variants: Seq[(String, CSharpGeneratorOptions)] = Seq(
    "default" -> CSharpGeneratorOptions(),
    "strict" -> CSharpGeneratorOptions(strict = true),
    "dotnet" -> CSharpGeneratorOptions(strict = true, dateType = CSharpDateType.Dotnet),
  )

  private val models: Seq[Model] = catalogue ++ documentForms

  /** The generated file of each model, by variant and model name. */
  private lazy val generated: Map[(String, String), Try[Generated]] =
    (for
      (variant, options) <- variants
      model <- models
    yield (variant, model.name) -> Try {
      val generator = CSharpGenerator(using model.sv)
      val namespace = s"${variant}_${safeName(model.name)}"
      val withNamespace = options.copy(namespace = Some(namespace))
      Generated(
        namespace,
        generator.generate(withNamespace),
        generator.rootType(withNamespace).map(namespace + "." + _),
        jsonSchema(model.sv),
      )
    }).toMap

  /** The program with the code of all models, and the compiler's messages by namespace. Models that
    * the compiler rejects are left out of the program.
    */
  private lazy val (program, compileErrors): (os.Path, Map[String, String]) = {
    val dir = temp / "models"
    os.makeDir(dir)
    val all = generated.values.flatMap(_.toOption).toSeq
    all.foreach(g => os.write(dir / s"${g.namespace}.cs", g.code))
    os.write(dir / "Program.cs", harness)
    val errors = DotNet.build(dir).fold(Map.empty[String, String]) { messages =>
      val broken = all.map(_.namespace).flatMap { n =>
        val own = messages.linesIterator.filter(_.contains(s"$n.cs(")).distinct.mkString("\n")
        Option.when(own.nonEmpty)(n -> own)
      }.toMap
      broken.keys.foreach(n => os.remove(dir / s"$n.cs"))
      DotNet.build(dir).foreach(again => fail(s"dotnet build:\n$again"))
      broken
    }
    (dir, errors)
  }

  /** The outcomes of all documents of all models, by variant, model and document name. */
  private lazy val outcomes: Map[(String, String, String), Outcome] = {
    val requests = for
      (variant, _) <- variants
      model <- models
      gen <- generated((variant, model.name)).toOption.toSeq
      root <- gen.root.toSeq if !compiledErrors(gen).isDefined
      (document, json) <- model.valid.map((d, j) => (s"valid $d", j)) ++
        model.invalid.map((d, j) => (s"invalid $d", j))
    yield ((variant, model.name, document), Seq(root, json))
    val output = DotNet.run(program, trees.writeValueAsString(requests.map(_._2.toArray).toArray))
    val results = trees.readTree(output)
    requests.zipWithIndex.map { case ((key, _), i) =>
      val r = results.get(i)
      def field(name: String) = Option(r.get(name)).filterNot(_.isNull).map(_.asString)
      key -> Outcome(field("Dump"), field("Again"), field("Error"), field("Crash"))
    }.toMap
  }

  private def compiledErrors(gen: Generated): Option[String] = compileErrors.get(gen.namespace)

  /** Fails if the model's C# did not generate or compile. */
  private def checkCompiled(variant: String, model: String): Generated = {
    val gen = generated((variant, model)).get
    compiledErrors(gen).foreach(m => fail(s"dotnet build:\n$m"))
    gen
  }

  private def outcomeOf(variant: String, model: String, document: String): Outcome = {
    if checkCompiled(variant, model).root.isEmpty then cancel("The model has no tree root")
    val outcome = outcomes((variant, model, document))
    outcome.crash.foreach(trace => fail(s"C# failed:\n$trace"))
    outcome
  }

  private def checkValid(variant: String, model: String, document: String, json: String): Unit = {
    val outcome = outcomeOf(variant, model, s"valid $document")
    withClue(outcome.error.getOrElse(""))(outcome.dump shouldBe defined)
    val dump = outcome.dump.get
    val errors = schemaErrors(generated((variant, model)).get.schema, dump)
    withClue(s"The dump $dump: ")(errors shouldBe empty)
    withClue("Loading the dump again changes it: ")(outcome.again shouldBe Some(dump))
    // `DateTimeOffset` writes `+00:00` for `Z`, and only as many digits of the seconds as it needs
    if !notExact.contains((model, document)) && variant != "dotnet" then
      withClue(s"The dump $dump differs from the input: ")(sameJson(dump, json) shouldBe true)
  }

  private def checkInvalid(variant: String, model: String, document: String): Unit = {
    val outcome = outcomeOf(variant, model, s"invalid $document")
    // The strict variant checks the same document
    if outcome.dump.isDefined && variant == "default" then cancel("Only checked with strict")
    withClue(s"It loaded and dumped as ${outcome.dump.getOrElse("")}: ")(
      outcome.dump shouldBe empty,
    )
  }

  "C# generator" should {
    for (variant, _) <- variants do
      s"generate C# ($variant)" when {
        for entry <- ModelCatalogue.all do
          s"model '${entry.name}'" should {
            "compile" in {
              skipModels.get(entry.name).foreach(cancel(_))
              checkCompiled(variant, entry.name)
            }
            for instance <- entry.validInstances.filter(_.json.isDefined).distinct do
              s"load and dump valid instance '${instance.name}'" in {
                processSkip(entry, instance)
                checkValid(variant, entry.name, instance.name, instance.json.get)
              }
            for instance <- entry.invalidInstances.filter(_.json.isDefined).distinct do
              s"reject invalid instance '${instance.name}'" in {
                processSkip(entry, instance)
                checkInvalid(variant, entry.name, instance.name)
              }
          }

        for model <- documentForms do
          s"load a document of model '${model.name}'" when {
            for (document, json) <- model.valid do
              s"valid document '$document'" in checkValid(variant, model.name, document, json)
            for (document, _) <- model.invalid do
              s"invalid document '$document'" in checkInvalid(variant, model.name, document)
          }
      }

    "behave as plain records in C# code" in checkBehaviour("Zoo", behaviourSchema, behaviourChecks)

    "keep the types of subclasses, and load and dump unusual values" in
      checkBehaviour("Farm", farmSchema, farmChecks)
  }

  /** Generates the schema into the namespace `name`, and strictly into `Strict`, and runs a C#
    * program that prints the checks that fail.
    */
  private def checkBehaviour(name: String, schema: String, checks: String): Unit = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
    val dir = temp / name
    os.makeDir(dir)
    val generator = CSharpGenerator()
    for strict <- Seq(false, true) do
      val namespace = if strict then "Strict" else name
      val options = CSharpGeneratorOptions(
        namespace = Some(namespace),
        strict = strict,
        dateType = CSharpDateType.Dotnet,
      )
      os.write(dir / s"$namespace.cs", generator.generate(options))
    os.write(dir / "Program.cs", checks + checkFunctions)
    DotNet.build(dir).foreach(m => fail(s"dotnet build:\n$m"))
    DotNet.run(dir, "") shouldBe ""
  }
}

object CSharpRoundTripSpec {

  private final case class Generated(
      namespace: String,
      code: String,
      root: Option[String],
      schema: Schema,
  )

  /** The dump of a document, and the dump of that dump, or why the document was rejected. */
  private final case class Outcome(
      dump: Option[String],
      again: Option[String],
      error: Option[String],
      crash: Option[String],
  )

  /** A program that loads and dumps documents. Its input is a list of pairs: a type and a document.
    */
  private val harness: String =
    """using System;
      |using System.Linq;
      |using System.Text.Json;
      |
      |var requests = JsonSerializer.Deserialize<string[][]>(Console.In.ReadToEnd())!;
      |Console.Write(JsonSerializer.Serialize(requests.Select(r => Outcome.Of(r[0], r[1]))));
      |
      |record Outcome(string? Dump, string? Again, string? Error, string? Crash)
      |{
      |    public static Outcome Of(string typeName, string json)
      |    {
      |        try
      |        {
      |            var type = Find(typeName);
      |            var dump = JsonSerializer.Serialize(JsonSerializer.Deserialize(json, type), type);
      |            var again = JsonSerializer.Serialize(JsonSerializer.Deserialize(dump, type), type);
      |            return new(dump, again, null, null);
      |        }
      |        catch (JsonException e)
      |        {
      |            return new(null, null, e.Message, null);
      |        }
      |        catch (Exception e)
      |        {
      |            return new(null, null, null, e.ToString());
      |        }
      |    }
      |
      |    static Type Find(string name) => typeof(Outcome).Assembly.GetType(name, throwOnError: true)!;
      |}
      |""".stripMargin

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
      |      mascot:
      |        range: Animal
      |  Animal:
      |    abstract: true
      |    attributes:
      |      kind:
      |        designates_type: true
      |        required: true
      |      name:
      |        required: true
      |      friend:
      |        range: Animal
      |      size:
      |        range: decimal
      |  Lion:
      |    is_a: Animal
      |    slot_usage:
      |      friend:
      |        range: Lion
      |      size:
      |        required: true
      |  Parrot:
      |    is_a: Animal
      |  Keeper:
      |    attributes:
      |      id:
      |        identifier: true
      |        pattern: "^k\\d+$"
      |      my-slot:
      |      shift:
      |        range: Shift
      |        required: true
      |        ifabsent: Shift(day)
      |      since:
      |        range: datetime
      |enums:
      |  Shift:
      |    permissible_values:
      |      day:
      |      night shift:
      |""".stripMargin

  /** The functions of the programs that check records. */
  private val checkFunctions: String =
    """
      |void Expect(bool ok, string what)
      |{
      |    if (!ok)
      |    {
      |        Console.WriteLine(what);
      |    }
      |}
      |
      |string? Error<T>(string json)
      |{
      |    try
      |    {
      |        JsonSerializer.Deserialize<T>(json);
      |        return null;
      |    }
      |    catch (JsonException e)
      |    {
      |        return e.Message;
      |    }
      |}
      |""".stripMargin

  private val farmSchema: String =
    """id: https://example.org/farm
      |name: farm
      |prefixes:
      |  ex: https://example.org/farm/
      |  linkml: https://w3id.org/linkml/
      |default_prefix: ex
      |imports:
      |  - linkml:types
      |classes:
      |  Any:
      |    class_uri: linkml:Any
      |  Food:
      |    attributes:
      |      name:
      |  Meat:
      |    is_a: Food
      |    attributes:
      |      cut:
      |  Owner:
      |    attributes:
      |      id:
      |        identifier: true
      |  Eater:
      |    mixin: true
      |    attributes:
      |      food:
      |        range: Food
      |      tags:
      |      owner:
      |        range: Owner
      |      score:
      |        range: Any
      |      code:
      |        range: Any
      |      nickname:
      |  Wolf:
      |    mixins: [Eater]
      |    slot_usage:
      |      food:
      |        range: Meat
      |      tags:
      |        multivalued: true
      |      owner:
      |        inlined: true
      |      score:
      |        range: integer
      |        minimum_value: 1
      |      code:
      |        range: string
      |        pattern: "^w"
      |  Worker:
      |    attributes:
      |      shift:
      |        range: Shift
      |      next_shift:
      |        range: Shift
      |        required: true
      |        ifabsent: Shift(day)
      |  Weight:
      |    attributes:
      |      weight:
      |        key: true
      |        range: float
      |      note:
      |      unit:
      |  Event:
      |    attributes:
      |      at:
      |        key: true
      |        range: datetime
      |      note:
      |      place:
      |  Person:
      |    attributes:
      |      type:
      |        designates_type: true
      |      name:
      |  Child:
      |    is_a: Person
      |  Label:
      |    attributes:
      |      value:
      |        required: true
      |        any_of:
      |          - range: integer
      |          - range: string
      |      values:
      |        multivalued: true
      |        any_of:
      |          - range: integer
      |          - range: string
      |      anything:
      |        range: Any
      |        required: true
      |  JsonArray:
      |    attributes:
      |      json_value:
      |        range: JsonValue
      |  JsonValue:
      |    attributes:
      |      x:
      |  Farm:
      |    tree_root: true
      |    attributes:
      |      weights:
      |        range: Weight
      |        multivalued: true
      |        inlined: true
      |      events:
      |        range: Event
      |        multivalued: true
      |        inlined: true
      |      person:
      |        range: Person
      |enums:
      |  Shift:
      |    permissible_values:
      |      day:
      |      night:
      |""".stripMargin

  private val farmChecks: String =
    """using System;
      |using System.Collections.Generic;
      |using System.Text.Json;
      |using Farm;
      |
      |// A subclass keeps its own types, also where they don't fit those of the parent
      |var wolf = JsonSerializer.Deserialize<Wolf>(
      |    "{\"food\": {\"cut\": \"rib\"}, \"tags\": [\"a\"], \"owner\": {\"id\": \"o\"}, \"score\": 2, \"nickname\": \"w\"}")!;
      |Expect(wolf is { Food.Cut: "rib", Tags: ["a"], Owner.Id: "o", Score: 2 }, $"loaded as {wolf}");
      |Expect(((IEater)wolf).Nickname == "w", "the nickname of the interface");
      |Expect(Error<Wolf>("{\"tags\": \"a\"}") is not null, "tags that aren't a list");
      |Expect(Error<Strict.Wolf>("{\"score\": 0}") is not null, "a score of 0 with strict");
      |Expect(Error<Strict.Wolf>("{\"code\": \"x\"}") is not null, "a bad code with strict");
      |
      |Expect(new Worker().NextShift == Shift.Day, "the default shift");
      |
      |// Dict keys keep their text
      |foreach (var text in new[]
      |{
      |    "{\"weights\":{\"1.0\":{\"note\":\"a\"},\"1e3\":{\"note\":\"b\"}}}",
      |    "{\"events\":{\"2026-01-01T10:00:00Z\":{\"note\":\"a\"},\"2026-01-01T10:00:00.50+01:00\":{\"note\":\"b\"}}}",
      |})
      |{
      |    var dump = JsonSerializer.Serialize(JsonSerializer.Deserialize<Farm.Farm>(text));
      |    Expect(dump.Replace("\\u002B", "+") == text, $"dumped as {dump}");
      |}
      |Expect(Error<Farm.Farm>("{\"weights\": {\"1.0\": {\"weight\": 1}}}") is null, "a weight of 1 in the entry 1.0");
      |Expect(Error<Farm.Farm>("{\"weights\": {\"1.0\": {\"weight\": 2}}}") is not null, "a weight of 2 in the entry 1.0");
      |
      |// Without an optional type designator, a value is of the class itself
      |var farm = JsonSerializer.Deserialize<Farm.Farm>("{\"person\": {\"name\": \"a\"}}")!;
      |Expect(farm.Person is Person { Name: "a" }, $"loaded as {farm.Person}");
      |Expect(Error<Farm.Farm>("{\"person\": {\"type\": \"Dog\"}}") is { } e && e.Contains("Dog"), "a Dog");
      |
      |// Null is only a value of Any
      |Expect(Error<Label>("{\"value\": 1, \"anything\": null}") is null, "null as anything");
      |Expect(Error<Label>("{\"value\": null, \"anything\": 1}") is not null, "a null value");
      |Expect(Error<Label>("{\"value\": 1, \"values\": [null], \"anything\": 1}") is not null, "a null in values");
      |""".stripMargin

  /** Checks the records of [[behaviourSchema]] from C# code, and prints the failures. */
  private val behaviourChecks: String =
    """using System;
      |using System.Collections.Generic;
      |using System.Text.Json;
      |using Zoo;
      |
      |var lion = new Lion { Name = "Leo", Size = 1.50m };
      |Expect(lion.Kind == "Lion", $"Lion has kind {lion.Kind}");
      |var keeper = new Keeper { Id = "k1", MySlot = "x" };
      |Expect(keeper.Shift == Shift.Day, $"Keeper has shift {keeper.Shift}");
      |var zoo = new Zoo.Zoo
      |{
      |    Animals = [lion, new Parrot { Name = "Polly", Friend = lion }],
      |    Keepers = new Dictionary<string, Keeper> { ["k1"] = keeper with { Shift = Shift.NightShift } },
      |};
      |var text = JsonSerializer.Serialize(zoo);
      |const string expected = "{\"animals\":[{\"kind\":\"Lion\",\"name\":\"Leo\",\"size\":1.50},"
      |    + "{\"friend\":{\"kind\":\"Lion\",\"name\":\"Leo\",\"size\":1.50},\"kind\":\"Parrot\",\"name\":\"Polly\"}],"
      |    + "\"keepers\":{\"k1\":{\"my-slot\":\"x\",\"shift\":\"night shift\"}}}";
      |Expect(text == expected, $"dumped as {text}");
      |var loaded = JsonSerializer.Deserialize<Zoo.Zoo>(text)!;
      |Expect(loaded.Animals![1] is Parrot { Friend: Lion }, $"the second animal is {loaded.Animals[1]}");
      |Expect(loaded.Animals[0].Equals(lion), $"loaded as {loaded.Animals[0]}");
      |Expect(loaded.Keepers!["k1"].Id == "k1", "the keeper has no id");
      |
      |// Narrowed slots, from the interface
      |IAnimal animal = new Lion { Name = "a", Size = 2m, Friend = lion };
      |Expect(ReferenceEquals(animal.Friend, lion) && animal.Size!.Value.Text == "2", "narrowed slots");
      |
      |// The type designator can come last, and must be known
      |Expect(Error<IAnimal>("{\"name\": \"x\", \"size\": 1, \"kind\": \"Lion\"}") is null, "kind last");
      |Expect(Error<IAnimal>("{\"kind\": \"Dog\", \"name\": \"x\"}") is { } e && e.Contains("Lion, Parrot"), "a Dog");
      |Expect(Error<IAnimal>("{\"name\": \"x\"}") is not null, "no kind");
      |Expect(Error<Lion>("{\"kind\": \"Parrot\", \"name\": \"x\", \"size\": 1}") is not null, "a Lion of kind Parrot");
      |
      |// Null isn't a value of a required slot, a list or a dict
      |Expect(Error<Parrot>("{\"kind\": \"Parrot\", \"name\": null}") is not null, "a null name");
      |Expect(Error<Zoo.Zoo>("{\"animals\": [null]}") is not null, "a null animal");
      |Expect(Error<Keeper>("{\"id\": \"k1\"}") is not null, "no shift");
      |
      |// Numbers keep their digits, and enums take only their own values
      |var precise = "{\"kind\":\"Lion\",\"name\":\"x\",\"size\":0.1234567890123456789012345678901234567890}";
      |Expect(JsonSerializer.Serialize(JsonSerializer.Deserialize<Lion>(precise)) == precise, "a long decimal");
      |Expect(Error<Keeper>("{\"id\": \"k1\", \"shift\": 1}") is not null, "shift 1");
      |Expect(Error<Keeper>("{\"id\": \"k1\", \"shift\": \"day, night shift\"}") is not null, "two shifts");
      |
      |// A datetime needs an offset
      |Expect(Error<Keeper>("{\"id\": \"k1\", \"shift\": \"day\", \"since\": \"2026-01-01T10:00:00\"}") is not null, "no offset");
      |Expect(Error<Keeper>("{\"id\": \"k1\", \"shift\": \"day\", \"since\": \"2026-01-01T10:00:00Z\"}") is null, "an offset");
      |
      |// Patterns are only checked with strict, and `\d` is an ASCII digit
      |var bad = "{\"id\": \"k\u0663\", \"shift\": \"day\"}";
      |Expect(Error<Keeper>(bad) is null, "a bad id");
      |Expect(Error<Strict.Keeper>(bad) is not null, "a bad id with strict");
      |""".stripMargin
}
