package eu.neverblink.linkml.generator.go

import com.networknt.schema.Schema
import eu.neverblink.linkml.generator.DocumentModels.*
import eu.neverblink.linkml.generator.DumpChecks.*
import eu.neverblink.linkml.generator.options.{GoDateType, GoGeneratorOptions}
import eu.neverblink.linkml.schemaview.{InlineType, SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec, TestEnvironment}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import tools.jackson.databind.JsonNode

import _root_.scala.jdk.CollectionConverters.*
import _root_.scala.util.Try

/** Compiles the generated Go of the catalogue models, and loads the catalogue's JSON data with it.
  * Valid data must load, dump back to the same JSON (or, where noted, equivalent JSON), and the
  * dump must validate against the JSON Schema of the same model. Invalid data must not load.
  *
  * All models are packages of one Go module, with a program that loads all documents in one run.
  */
class GoRoundTripSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import GoRoundTripSpec.*

  /** Invalid instances that the structs accept: loading checks only the JSON types, required slots,
    * enums, type designators and unknown keys.
    */
  override val skipInstances: Map[(String, String), String] = {
    val constraints = "Not checked: constraints on values, such as ranges, patterns and lengths"
    val dates = "Not checked: the text of dates"
    val itemCount = "Not checked: the number of items in a list"
    val allowedStrings = "Not checked: the string values that a slot or type allows"
    val langString = "Not checked: the values of a `langstring`, as its type is `any`"
    val union = "Not checked: the values of a slot with several ranges, as its type is `any`"
    val booleanExpressions = "Not checked: `all_of`, `exactly_one_of` and `none_of`"
    Map(
      "constraints" -> "floatAboveMaximum" -> constraints,
      "constraints" -> "intBelowMinimum" -> constraints,
      "constraints" -> "stringNotMatchingPattern" -> constraints,
      "constraintsOnTypes" -> "floatAboveMaximum" -> constraints,
      "constraintsOnTypes" -> "intBelowMinimum" -> constraints,
      "constraintsOnTypes" -> "stringNotMatchingPattern" -> constraints,
      "mixinFacets" -> "tooLarge" -> constraints,
      "rangeOverride" -> "badPattern" -> constraints,
      "typeDerivation" -> "excessiveCount" -> constraints,
      "typeDerivation" -> "lowercaseCode" -> constraints,
      "typeDerivation" -> "negativeCount" -> constraints,
      "typed" -> "notDate" -> dates,
      "cardinalityExplicit" -> "exactlyTwoTooFew" -> itemCount,
      "cardinalityExplicit" -> "exactlyTwoTooMany" -> itemCount,
      "cardinalityExplicit" -> "oneToThreeTooMany" -> itemCount,
      "listCardinality" -> "twoItems" -> itemCount,
      "equalsStringIn" -> "colorNotInList" -> allowedStrings,
      "equalsStringIn" -> "homepageNotInList" -> allowedStrings,
      "equalsStringIn" -> "kindNotEqualsString" -> allowedStrings,
      "equalsStringIn" -> "statusNotInTypeList" -> allowedStrings,
      "equalsStringIn" -> "tagNotInList" -> allowedStrings,
      "identifiedLangString" -> "tooLongPlain" -> langString,
      "identifiedLangString" -> "tooShort" -> langString,
      "identifiedLangString" -> "tooShortInLanguage" -> langString,
      "langString" -> "emptyMapping" -> langString,
      "langString" -> "number" -> langString,
      "langString" -> "plainAndLanguage" -> langString,
      "langString" -> "repeatedLanguage" -> langString,
      "langString" -> "tooLongInLanguage" -> langString,
      "langString" -> "twoPlain" -> langString,
      "anyOf" -> "string" -> union,
      "anyOfChain" -> "stringNotInChild" -> union,
      "anyOfEnums" -> "boolean" -> union,
      "anyOfEnums" -> "unknownValue" -> union,
      "anyOfInlinedList" -> "emptyObject" -> union,
      "anyOfMixins" -> "booleanNotInBase" -> union,
      "anyOfMultivalued" -> "oneString" -> union,
      "anyOfNarrowing" -> "stringFromBase" -> union,
      "anyOfTypeOrClass" -> "integer" -> union,
      "anyOfTypeOrClass" -> "objectWithoutName" -> union,
      "anyOfWidening" -> "booleanNotInBase" -> union,
      "memberCardinality" -> "integerAndString" -> union,
      "memberCardinality" -> "oneInteger" -> union,
      "memberCardinality" -> "twoStrings" -> union,
      "nestedExpressions" -> "largeInteger" -> union,
      "unionOf" -> "badPattern" -> union,
      "unionOf" -> "boolean" -> union,
      "unionOf" -> "negative" -> union,
      "unionRange" -> "float" -> union,
      "allOf" -> "matchesFirstOnly" -> booleanExpressions,
      "allOfInheritance" -> "failsBase" -> booleanExpressions,
      "allOfInheritance" -> "failsSlotUsage" -> booleanExpressions,
      "allOfMixins" -> "failsBase" -> booleanExpressions,
      "allOfMixins" -> "failsMixin" -> booleanExpressions,
      "allOfNoneOfChain" -> "failsBaseAllOf" -> booleanExpressions,
      "allOfNoneOfChain" -> "failsBaseNoneOf" -> booleanExpressions,
      "allOfNoneOfChain" -> "failsChildNoneOf" -> booleanExpressions,
      "allOfNoneOfChain" -> "failsGrandchildNoneOf" -> booleanExpressions,
      "exactlyOneOf" -> "matchesBoth" -> booleanExpressions,
      "exactlyOneOf" -> "matchesNone" -> booleanExpressions,
      "exactlyOneOfInheritance" -> "matchesBothInBase" -> booleanExpressions,
      "exactlyOneOfInheritance" -> "matchesNone" -> booleanExpressions,
      "exactlyOneOfMixins" -> "matchesBothInBase" -> booleanExpressions,
      "exactlyOneOfMixins" -> "matchesNoneInMixin" -> booleanExpressions,
      "exactlyOneOfWidening" -> "matchesBothInBase" -> booleanExpressions,
      "exactlyOneOfWidening" -> "matchesNoneInSlotUsage" -> booleanExpressions,
      "noneOf" -> "matchesMember" -> booleanExpressions,
      "noneOfInheritance" -> "matchesBase" -> booleanExpressions,
      "noneOfInheritance" -> "matchesSlotUsage" -> booleanExpressions,
      "noneOfMixins" -> "matchesBase" -> booleanExpressions,
      "noneOfMixins" -> "matchesMixin" -> booleanExpressions,
    )
  }

  private val notExact: Map[(String, String), String] = Map(
    "compactDictDocument" -> "entries" -> "An entry that repeats its key is dumped without it",
    "simpleDictDocument" -> "entries" ->
      "A simple dict entry written as an object is dumped in the short form",
    "identifierAlias" -> "withKey" -> "An entry that repeats its key is dumped without it",
  )

  /** Models whose comments gofmt changes. */
  private val notFormatted: Map[String, String] =
    Map("escaping" -> "gofmt changes quotes and indentation in the text of comments")

  private val variants: Seq[(String, GoGeneratorOptions)] = Seq(
    "default" -> GoGeneratorOptions(),
    "time" -> GoGeneratorOptions(dateType = GoDateType.Time),
  )

  private val models: Seq[Model] = catalogue ++ documentForms

  private lazy val generated: Map[(String, String), Try[Generated]] =
    (for
      (variant, options) <- variants
      model <- models
    yield (variant, model.name) -> Try {
      given SchemaView = model.sv
      val pkg = s"m_${variant}_${safeName(model.name)}"
      val code = GoGenerator().generate(options.copy(`package` = Some(pkg)))
      Generated(pkg, code, harness(pkg, code), jsonSchema(model.sv))
    }).toMap

  private lazy val results: Results = {
    val dir = os.temp.dir(prefix = "linkml-go-")
    os.write(dir / "go.mod", "module models\n\ngo 1.24\n")
    val all = generated.toSeq.collect { case (key, util.Success(g)) => key -> g }
    all.foreach { (_, g) =>
      os.write(dir / g.pkg / "model.go", g.code, createFolders = true)
      g.harness.foreach(os.write(dir / g.pkg / "harness.go", _))
    }
    // gofmt also lists files that it can't parse
    val format = go(dir, "gofmt", "-l", ".")
    val vet = go(dir, "go", "vet", "./...")
    val broken = all.map(_._2.pkg).filter(pkg => vet.contains(s"$pkg/")).toSet
    val documents = models.flatMap(m => (m.valid ++ m.invalid).map((name, json) => (m, name, json)))
    val requests =
      for
        ((variant, model), g) <- all if g.harness.isDefined && !broken(g.pkg)
        (_, name, json) <- documents.filter(_._1.name == model)
      yield (variant, model, name) -> (g.pkg, json)
    val packages = requests.map(_._2._1).distinct.sorted
    os.write(dir / "main.go", mainProgram(packages))
    val node = trees.createArrayNode()
    requests.foreach { case (_, (pkg, json)) => node.addArray().add(pkg).add(json) }
    val answers = trees.readTree(go(dir, os.proc(goTool("go"), "run", "."), node.toString))
    Results(
      format,
      vet,
      requests.map(_._1).zip(answers.asScala.map(Outcome(_))).toMap,
    )
  }

  /** Fails if the model's Go did not generate or compile. */
  private def checkCompiled(variant: String, model: String): Generated = {
    val g = generated((variant, model)).get
    requireGo()
    results.vet.linesIterator.filter(_.contains(s"${g.pkg}/")).toSeq shouldBe empty
    if !notFormatted.contains(model) then
      results.format.linesIterator.filter(_.contains(s"${g.pkg}/")).toSeq shouldBe empty
    g
  }

  private def load(variant: String, model: String, document: String): Outcome = {
    if checkCompiled(variant, model).harness.isEmpty then cancel("The model has no tree root")
    val outcome = results.outcomes((variant, model, document))
    withClue("Go panicked: ")(outcome.panic shouldBe None)
    outcome
  }

  private def checkValid(variant: String, model: String, document: String, json: String): Unit = {
    val outcome = load(variant, model, document)
    outcome.error shouldBe None
    val dump = outcome.dump.get
    withClue(s"The dump $dump: ")(
      schemaErrors(generated((variant, model)).get.schema, dump) shouldBe empty,
    )
    withClue("Loading the dump again changes it: ")(outcome.again shouldBe Some(dump))
    if !notExact.contains((model, document)) then
      withClue(s"The dump $dump differs from the input: ")(sameJson(dump, json) shouldBe true)
  }

  private def checkInvalid(variant: String, model: String, document: String): Unit =
    load(variant, model, document).dump shouldBe None

  "The Go generator" should {
    for (variant, _) <- variants do
      s"generate Go ($variant)" when {
        for entry <- ModelCatalogue.all do
          s"model '${entry.name}'" should {
            "compile, in the format of gofmt" in {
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

    "generate code that works from Go" in {
      requireGo()
      val sv = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(zooSchema))
      val dir = os.temp.dir(prefix = "linkml-go-zoo-")
      os.write(dir / "go.mod", "module zoo\n\ngo 1.24\n")
      os.write(
        dir / "zoo.go",
        GoGenerator(using sv).generate(GoGeneratorOptions(dateType = GoDateType.Time)),
      )
      os.write(dir / "zoo_test.go", zooTests)
      go(dir, "gofmt", "-l", "zoo.go") shouldBe ""
      val test = os.proc(goTool("go"), "test", ".")
        .call(cwd = dir, env = goEnv, check = false, stderr = os.Pipe, mergeErrIntoOut = true)
      withClue(test.out.text())(test.exitCode shouldBe 0)
    }
  }
}

object GoRoundTripSpec {

  /** @param harness
    *   a file that loads and dumps a document, if the model has a tree root
    */
  private final case class Generated(
      pkg: String,
      code: String,
      harness: Option[String],
      schema: Schema,
  )

  /** @param format
    *   the files that gofmt would change
    * @param vet
    *   the errors of `go vet`, which compiles the packages
    * @param outcomes
    *   by variant, model name and document name
    */
  private final case class Results(
      format: String,
      vet: String,
      outcomes: Map[(String, String, String), Outcome],
  )

  /** @param dump
    *   the dump of a document that loaded
    * @param again
    *   the dump of that dump
    */
  private final case class Outcome(
      dump: Option[String],
      again: Option[String],
      error: Option[String],
      panic: Option[String],
  )

  private object Outcome {
    def apply(node: JsonNode): Outcome = {
      def field(name: String) = Option(node.get(name)).map(_.asString)
      Outcome(field("dump"), field("again"), field("error"), field("panic"))
    }
  }

  private val goPath: Seq[String] =
    sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).toSeq

  private def goTool(name: String): String =
    goPath.map(_ + "/" + name).find(java.io.File(_).canExecute)
      .getOrElse(TestEnvironment.missing(s"$name is not on the PATH. Install Go 1.24 or later"))

  /** The code uses only the standard library, so Go must not download anything. */
  private val goEnv: Map[String, String] =
    Map("GOTOOLCHAIN" -> "local", "GOFLAGS" -> "-mod=mod", "GOPROXY" -> "off")

  private def requireGo(): Unit = Seq("go", "gofmt").foreach(goTool)

  /** The output of a check, with its errors. */
  private def go(dir: os.Path, tool: String, args: String*): String =
    os.proc(goTool(tool), args)
      .call(cwd = dir, env = goEnv, check = false, stderr = os.Pipe, mergeErrIntoOut = true)
      .out.text()

  private def go(dir: os.Path, program: os.proc, input: String): String =
    program.call(cwd = dir, env = goEnv, stdin = input).out.text()

  private def harness(pkg: String, code: String)(using sv: SchemaView): Option[String] =
    sv.treeRoot.map { root =>
      val renamer = GoRenamer()
      val document = root.treeRootInlineType(None) match {
        case InlineType.list | InlineType.dict(_) => renamer.documentTypeName
        case InlineType.optional => s"*${renamer.className(root)}"
        case _ => renamer.className(root)
      }
      val load =
        if code.contains(s"\nfunc ${renamer.unmarshalName(root)}(") then
          s"x, err := ${renamer.unmarshalName(root)}(data)"
        else s"var x $document\n\terr := json.Unmarshal(data, &x)"
      s"""package $pkg
         |
         |import "encoding/json"
         |
         |func RoundTrip(data []byte) ([]byte, error) {
         |	$load
         |	if err != nil {
         |		return nil, err
         |	}
         |	return json.Marshal(x)
         |}
         |""".stripMargin
    }

  /** A program that reads `[package, document]` pairs, and writes an [[Outcome]] for each. */
  private def mainProgram(packages: Seq[String]): String =
    s"""package main
       |
       |import (
       |	"encoding/json"
       |	"fmt"
       |	"os"
       |${packages.map(p => s"\t\"models/$p\"\n").mkString}
       |)
       |
       |var packages = map[string]func([]byte) ([]byte, error){
       |${packages.map(p => s"\t\"$p\": $p.RoundTrip,\n").mkString}
       |}
       |
       |func roundTrip(pkg, document string) (outcome map[string]string) {
       |	outcome = map[string]string{}
       |	defer func() {
       |		if r := recover(); r != nil {
       |			outcome["panic"] = fmt.Sprint(r)
       |		}
       |	}()
       |	dump, err := packages[pkg]([]byte(document))
       |	if err != nil {
       |		outcome["error"] = err.Error()
       |		return
       |	}
       |	outcome["dump"] = string(dump)
       |	again, err := packages[pkg](dump)
       |	if err != nil {
       |		outcome["error"] = "loading the dump again: " + err.Error()
       |		return
       |	}
       |	outcome["again"] = string(again)
       |	return
       |}
       |
       |func main() {
       |	var requests [][2]string
       |	if err := json.NewDecoder(os.Stdin).Decode(&requests); err != nil {
       |		panic(err)
       |	}
       |	outcomes := []map[string]string{}
       |	for _, request := range requests {
       |		outcomes = append(outcomes, roundTrip(request[0], request[1]))
       |	}
       |	if err := json.NewEncoder(os.Stdout).Encode(outcomes); err != nil {
       |		panic(err)
       |	}
       |}
       |""".stripMargin

  private val zooSchema: String =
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
      |        required: true
      |        multivalued: true
      |        inlined_as_list: true
      |      star:
      |        range: Cat
      |      keepers:
      |        range: Keeper
      |        multivalued: true
      |        inlined: true
      |      prices:
      |        range: Price
      |        multivalued: true
      |        inlined: true
      |      opened:
      |        range: datetime
      |      area:
      |        range: decimal
      |      areas:
      |        range: decimal
      |        multivalued: true
      |      public:
      |        range: boolean
      |        required: true
      |        ifabsent: "true"
      |      notes:
      |        range: Any
      |  Any:
      |    class_uri: linkml:Any
      |  Animal:
      |    abstract: true
      |    attributes:
      |      kind:
      |        designates_type: true
      |        required: true
      |      name:
      |        required: true
      |  Cat:
      |    is_a: Animal
      |  Lion:
      |    is_a: Cat
      |    attributes:
      |      pride:
      |  Parrot:
      |    is_a: Animal
      |  Keeper:
      |    attributes:
      |      id:
      |        identifier: true
      |      my-slot:
      |      shift:
      |        range: Shift
      |      boss:
      |        range: Keeper
      |        inlined: true
      |  Price:
      |    attributes:
      |      age:
      |        range: integer
      |        key: true
      |      euros:
      |        range: decimal
      |enums:
      |  Shift:
      |    permissible_values:
      |      day:
      |      night shift:
      |""".stripMargin

  /** Go tests of the code of [[zooSchema]]. */
  private val zooTests: String =
    """package zoo
      |
      |import (
      |	"encoding/json"
      |	"reflect"
      |	"strings"
      |	"testing"
      |	"time"
      |)
      |
      |func dump(t *testing.T, value any) string {
      |	t.Helper()
      |	data, err := json.Marshal(value)
      |	if err != nil {
      |		t.Fatal(err)
      |	}
      |	return string(data)
      |}
      |
      |func pointer[T any](value T) *T { return &value }
      |
      |func TestDumpAndLoad(t *testing.T) {
      |	opened := time.Date(1999, 5, 1, 8, 0, 0, 0, time.UTC)
      |	zoo := Zoo{
      |		Animals: []Animal{&Lion{Name: "Leo", Pride: pointer("North")}, &Parrot{Name: "Polly"}},
      |		Star:    &Cat{Name: "Tom"},
      |		Keepers: KeeperDict{"k1": {Id: "k1", MySlot: pointer("x"), Shift: ShiftNightShift}},
      |		Prices:  PriceDict{"5": {Age: 5, Euros: pointer(json.Number("1.50"))}},
      |		Opened:  &opened,
      |		Area:    pointer(json.Number("12345678901234567890.10")),
      |		Public:  pointer(false),
      |		Notes:   map[string]any{"size": json.Number("12345678901234567890")},
      |	}
      |	text := dump(t, zoo)
      |	want := `{"animals":[{"kind":"Lion","name":"Leo","pride":"North"},{"kind":"Parrot","name":"Polly"}],` +
      |		`"area":12345678901234567890.10,"keepers":{"k1":{"my-slot":"x","shift":"night shift"}},` +
      |		`"notes":{"size":12345678901234567890},"opened":"1999-05-01T08:00:00Z","prices":{"5":1.50},` +
      |		`"public":false,"star":{"kind":"Cat","name":"Tom"}}`
      |	if text != want {
      |		t.Errorf("got  %s\nwant %s", text, want)
      |	}
      |	var loaded Zoo
      |	if err := json.Unmarshal([]byte(text), &loaded); err != nil {
      |		t.Fatal(err)
      |	}
      |	zoo.Animals[0].(*Lion).Kind = "Lion"
      |	zoo.Animals[1].(*Parrot).Kind = "Parrot"
      |	zoo.Star.(*Cat).Kind = "Cat"
      |	if !reflect.DeepEqual(loaded, zoo) {
      |		t.Errorf("got  %+v\nwant %+v", loaded, zoo)
      |	}
      |	if loaded.Animals[0].GetName() != "Leo" {
      |		t.Errorf("GetName: %s", loaded.Animals[0].GetName())
      |	}
      |}
      |
      |func TestDefaultsOfRequiredValues(t *testing.T) {
      |	if text := dump(t, Zoo{}); text != `{"animals":[],"public":true}` {
      |		t.Error(text)
      |	}
      |	var zoo Zoo
      |	if err := json.Unmarshal([]byte(`{"animals":[]}`), &zoo); err != nil || zoo.Public != nil {
      |		t.Errorf("%v, %v", zoo.Public, err)
      |	}
      |}
      |
      |func TestWrongType(t *testing.T) {
      |	if _, err := json.Marshal(&Lion{Kind: "Parrot"}); err == nil {
      |		t.Error("dumped a Lion with kind Parrot")
      |	}
      |	if err := json.Unmarshal([]byte(`{"kind":"Lion","name":"Leo"}`), new(Cat)); err == nil {
      |		t.Error("loaded a Lion as a Cat")
      |	}
      |}
      |
      |func TestErrors(t *testing.T) {
      |	for document, want := range map[string]string{
      |		`{}`:                                      `animals: missing a value`,
      |		`{"animals":null}`:                        `animals: missing a value`,
      |		`{"animals":[null]}`:                      `item 0`,
      |		`{"animals":[],"zebra":1,"ant":2}`:         `unknown key "ant"`,
      |		`{"Animals":[]}`:                          `animals: missing a value`,
      |		`{"animals":[{"name":"x"}]}`:               `animals: item 0: kind: expected a string`,
      |		`{"animals":[{"kind":"Dog","name":"x"}]}`:  `kind: "Dog" is not a type of Animal`,
      |		`{"animals":[{"kind":"Lion"}]}`:            `animals: item 0: name: missing a value`,
      |		`{"animals":[],"star":{"kind":"Parrot"}}`:  `"Parrot" is not a type of AnyCat`,
      |		`{"animals":[],"area":"5"}`:                `area: expected a number`,
      |		`{"animals":[],"opened":"yesterday"}`:      `opened: `,
      |		`{"animals":[],"keepers":{"a":{"id":"b"}}}`: `keepers: entry "a": id is "b", but must be the key`,
      |		`{"animals":[],"keepers":{"a":{"shift":"dusk"}}}`: `shift: "dusk" is not a value of zoo.Shift`,
      |		`{"animals":[],"prices":{"five":1}}`:       `entry "five"`,
      |		`{"animals":[],"prices":{"[1]":{"age":[1]}}}`: `prices: entry "[1]"`,
      |		`{"animals":[],"prices":{"9007199254740993":{"age":9007199254740992}}}`: `but must be the key`,
      |		`{"animals":[],"areas":[1.5,null]}`:        `areas: item 1: expected a number`,
      |	} {
      |		err := json.Unmarshal([]byte(document), new(Zoo))
      |		if err == nil || !strings.Contains(err.Error(), want) {
      |			t.Errorf("%s: got %v, want %s", document, err, want)
      |		}
      |	}
      |}
      |
      |func TestEntriesOfDicts(t *testing.T) {
      |	var zoo Zoo
      |	document := `{"animals":[],"keepers":{"a":null,"b":{"id":"b","boss":{"id":"a"}}},"prices":{"5":{"euros":2}}}`
      |	if err := json.Unmarshal([]byte(document), &zoo); err != nil {
      |		t.Fatal(err)
      |	}
      |	if zoo.Keepers["a"].Id != "a" || zoo.Keepers["b"].Boss.Id != "a" || zoo.Prices["5"].Age != 5 {
      |		t.Errorf("%+v", zoo)
      |	}
      |}
      |""".stripMargin
}
