package eu.neverblink.linkml.generator.rust

import eu.neverblink.linkml.generator.ClashingNames
import eu.neverblink.linkml.generator.DumpChecks.*
import eu.neverblink.linkml.generator.options.{RustGeneratorOptions, RustPython}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec, Resources, TestEnvironment}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.util.Try

/** Generates Rust with serde and PyO3 on, compiles it with cargo, and runs Rust tests on it:
  *   - a crate for each catalogue model, which loads the valid JSON data of the model, dumps it,
  *     and loads the dump again. The JSON dump must be valid against the JSON Schema of the model,
  *     and have the same content as the data. Invalid data must not load.
  *   - the crate of the metamodel, which loads the schemas of the catalogue
  *   - crates of small schemas for specific cases, mostly taken from the tests of LinkML-Py's Rust
  *     generator and of the open pull requests to it
  *
  * All crates are in one cargo workspace, so they are built together. Checking them needs a Python
  * interpreter for PyO3, but not its library, as the tests are built without PyO3.
  */
class RustCompileSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import RustCompileSpec.*

  // Only files that exist: os-lib prints a stack trace for a program it can't start
  private val cargo: Option[String] =
    (Option(System.getenv("CARGO")).toSeq ++
      sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).map(_ + "/cargo") :+
      s"${System.getProperty("user.home")}/.cargo/bin/cargo")
      .filter(java.io.File(_).canExecute)
      .find(c => Try(os.proc(c, "--version").call(check = false).exitCode == 0).getOrElse(false))

  private def requireCargo(): Unit =
    if cargo.isEmpty then
      TestEnvironment.missing(
        "cargo is not installed. Install Rust with cargo (https://rustup.rs) to enable this test",
      )

  private val document =
    "Not supported: a document of a tree root with `tree_root_as` that isn't one object"

  /** Valid instances that load, but dump JSON that isn't valid or differs from the data. */
  private val badDumps: Map[(String, String), String] = Map.empty

  /** Valid instances that load and dump to different JSON with the same content. */
  private val notExact: Map[(String, String), String] = Map(
    "identifierAlias" -> "withKey" -> "An entry that repeats its key is reserialized without it",
    "typeNames" -> "provided" -> "An entry of a compact dict is written with its key",
  )

  /** Valid instances that the generated code can't load, and invalid ones that it loads. The
    * structs only check the JSON types, the required slots and the enum values.
    */
  override val skipInstances: Map[(String, String), String] = {
    val unknownKey = "Not checked: unknown keys, as the structs ignore them"
    val constraints = "Not checked: constraints on values, such as ranges, patterns and lengths"
    val anyOf =
      "Not checked: an `any_of` narrowed by a subclass or mixin, or the constraints of its members"
    val booleanExpressions = "Not checked: `all_of`, `exactly_one_of` and `none_of`"
    val itemCount = "Not checked: the number of items in a list"
    val allowedStrings = "Not checked: the string values that a slot or type allows"
    Map(
      "treeRootAsCompactDict" -> "empty" -> document,
      "treeRootAsCompactDict" -> "provided" -> document,
      "treeRootAsList" -> "empty" -> document,
      "treeRootAsList" -> "provided" -> document,
      "treeRootAsOptional" -> "empty" -> document,
      "treeRootAsSimpleDict" -> "empty" -> document,
      "treeRootAsSimpleDict" -> "provided" -> document,
      "aliases" -> "unaliasedSlotName" -> unknownKey,
      "identifierAlias" -> "unaliasedKey" -> unknownKey,
      "importedOverride" -> "unaliasedLabel" -> unknownKey,
      "cardinalityExplicit" -> "exactlyTwoTooFew" -> itemCount,
      "cardinalityExplicit" -> "exactlyTwoTooMany" -> itemCount,
      "cardinalityExplicit" -> "oneToThreeTooMany" -> itemCount,
      "listCardinality" -> "twoItems" -> itemCount,
      "constraints" -> "floatAboveMaximum" -> constraints,
      "constraints" -> "intBelowMinimum" -> constraints,
      "constraints" -> "stringNotMatchingPattern" -> constraints,
      "constraintsOnTypes" -> "floatAboveMaximum" -> constraints,
      "constraintsOnTypes" -> "intBelowMinimum" -> constraints,
      "constraintsOnTypes" -> "stringNotMatchingPattern" -> constraints,
      "identifiedLangString" -> "tooLongPlain" -> constraints,
      "identifiedLangString" -> "tooShort" -> constraints,
      "identifiedLangString" -> "tooShortInLanguage" -> constraints,
      "langString" -> "tooLongInLanguage" -> constraints,
      "langString" -> "emptyMapping" -> constraints,
      "mixinFacets" -> "tooLarge" -> constraints,
      "rangeOverride" -> "badPattern" -> constraints,
      "typeDerivation" -> "excessiveCount" -> constraints,
      "typeDerivation" -> "lowercaseCode" -> constraints,
      "typeDerivation" -> "negativeCount" -> constraints,
      "unionOf" -> "badPattern" -> constraints,
      "unionOf" -> "negative" -> constraints,
      "equalsStringIn" -> "colorNotInList" -> allowedStrings,
      "equalsStringIn" -> "homepageNotInList" -> allowedStrings,
      "equalsStringIn" -> "kindNotEqualsString" -> allowedStrings,
      "equalsStringIn" -> "statusNotInTypeList" -> allowedStrings,
      "equalsStringIn" -> "tagNotInList" -> allowedStrings,
      "anyOfChain" -> "stringNotInChild" -> anyOf,
      "anyOfMixins" -> "booleanNotInBase" -> anyOf,
      "anyOfWidening" -> "booleanNotInBase" -> anyOf,
      "memberCardinality" -> "integerAndString" -> anyOf,
      "memberCardinality" -> "oneInteger" -> anyOf,
      "memberCardinality" -> "twoStrings" -> anyOf,
      "nestedExpressions" -> "largeInteger" -> anyOf,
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

  /** A test crate: its files, and the names of its Rust test functions. It is written to the
    * directory named after the crate.
    */
  private final case class Crate(
      name: String,
      files: Try[Seq[(String, String)]],
      tests: Seq[String],
  )

  private def crate(
      name: String,
      sv: => SchemaView,
      tests: Seq[(String, String)],
      options: RustGeneratorOptions = RustGeneratorOptions(),
  ): Crate = {
    // The tests read and write YAML, so they need yaml_serde, which the crates themselves don't
    val files = Try(
      RustGenerator(using sv)
        .generateFiles(
          options.copy(crateName = Some(name), serde = true, python = RustPython.Pyo3Stubs),
        )
        .map {
          case ("Cargo.toml", text) => "Cargo.toml" -> (text + testDependencies)
          case file => file
        } ++ tests,
    )
    val testNames = tests.flatMap((_, code) => testPattern.findAllMatchIn(code).map(_.group(1)))
    Crate(name, files, testNames)
  }

  private def catalogueCrateName(model: String): String = "m_" + identifier(model)

  private def jsons(instances: Seq[ModelCatalogue.InstanceInFormats]): Seq[(String, String)] =
    instances.distinct.flatMap(i => i.json.map(i.name -> _))

  private lazy val catalogueCrates: Seq[Crate] = ModelCatalogue.all.map { entry =>
    val name = catalogueCrateName(entry.name)
    // A tree root with subclasses is read with its `OrSubtype` enum, which picks the subclass
    val root = entry.model.treeRoot.map(r =>
      if r.children.nonEmpty then RustRenamer(using r.sv).subtypeEnumName(r)
      else RustRenamer(using r.sv).className(r),
    )
    val valid = jsons(entry.validInstances)
    val invalid = jsons(entry.invalidInstances)
    val tests = root.filter(_ => valid.nonEmpty || invalid.nonEmpty).toSeq.flatMap { root =>
      val validFunctions = valid.map { (instance, _) =>
        val test = validTest(name, instance)
        s"""#[test]
           |fn $test() {
           |    let text = include_str!("data/${identifier(instance)}.json");
           |    round_trip("$test", text);
           |    same_as_json(text);
           |}
           |""".stripMargin
      }
      val invalidFunctions = invalid.map { (instance, _) =>
        s"""#[test]
           |fn ${invalidTest(name, instance)}() {
           |    rejects(include_str!("invalid/${identifier(instance)}.json"));
           |}
           |""".stripMargin
      }
      ("tests/data.rs" ->
        (dataTestHeader(name, root) + (validFunctions ++ invalidFunctions).mkString("\n"))) +:
        (valid.map((instance, json) => s"tests/data/${identifier(instance)}.json" -> json) ++
          invalid.map((instance, json) => s"tests/invalid/${identifier(instance)}.json" -> json))
    }
    crate(name, entry.model, tests)
  }

  /** Crates with names that clash with types used in generated code. */
  private lazy val clashingCrates: Seq[Crate] = ClashingNames.catalogue(
    sv => rustFiles(sv).map(_._2),
    types = true,
  ).map(m => crate(catalogueCrateName(m.name), m.sv, Nil))

  private def rustFiles(sv: SchemaView): Seq[(String, String)] = RustGenerator(using sv)
    .generateFiles(RustGeneratorOptions(python = RustPython.Pyo3Stubs))
    .filter((path, _) => path == "src/lib.rs" || path == "src/poly.rs")

  /** The crate of the metamodel, with a test that loads the schema of each catalogue model. */
  private lazy val metamodelCrate: Crate = {
    val functions = ModelCatalogue.all.map { entry =>
      val name = identifier(entry.name)
      s"""#[test]
         |fn schema_$name() {
         |    round_trip("schema_$name", include_str!("schemas/$name.yaml"));
         |}
         |""".stripMargin
    }
    val schemas = ModelCatalogue.all.map { entry =>
      s"tests/schemas/${identifier(entry.name)}.yaml" -> Resources.read(entry.path + "model.yaml")
    }
    crate(
      "linkml_meta",
      SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta")),
      ("tests/schemas.rs" -> (dataTestHeader("linkml_meta", "SchemaDefinition") +
        functions.mkString("\n"))) +: schemas,
    )
  }

  private lazy val featureCrates: Seq[Crate] = Features.all.map { feature =>
    crate(
      feature.name,
      load(feature.schema),
      Seq(s"tests/${feature.name}.rs" -> feature.test),
      feature.options,
    )
  }

  /** A crate with the `inlining` schema generated as one `.rs` file. It must compile without
    * warnings.
    */
  private lazy val singleFileCrate: Crate = {
    val name = "single_file"
    val feature = Features.all.find(_.name == "inlining").get
    val test = feature.test.replace("use inlining::", s"use $name::")
    val files = Try(
      Seq(
        "Cargo.toml" -> singleFileManifest(name),
        "src/lib.rs" -> "#![deny(warnings)]\n\npub mod model;\npub use model::*;\n",
        "src/model.rs" -> RustGenerator(using load(feature.schema)).serialize(),
        s"tests/$name.rs" -> test,
      ),
    )
    Crate(name, files, testPattern.findAllMatchIn(test).map(_.group(1)).toSeq)
  }

  private lazy val crates: Seq[Crate] =
    catalogueCrates ++ clashingCrates ++ (metamodelCrate +: singleFileCrate +: featureCrates)

  /** The errors of `cargo check` by crate, the result of each Rust test by name, and the output of
    * both commands.
    */
  private final case class Results(
      errors: Map[String, Seq[String]],
      tests: Map[String, Option[String]],
      output: String,
      dumps: os.Path,
  )

  private lazy val results: Results = {
    val dir = os.temp.dir(prefix = "linkml-rust-")
    val written = crates.filter(_.files.isSuccess)
    written.foreach { c =>
      c.files.get.foreach((path, text) =>
        os.write.over(dir / c.name / os.RelPath(path), text, createFolders = true),
      )
    }
    os.write.over(
      dir / "Cargo.toml",
      written.map(c => s"\"${c.name}\"").mkString(
        "[workspace]\nmembers = [",
        ", ",
        "]\nresolver = \"2\"\n",
      ),
    )
    // A one-off build: debug info and incremental compilation only cost time and disk here
    val env = Map(
      "CARGO_TERM_COLOR" -> "never",
      "CARGO_PROFILE_DEV_DEBUG" -> "0",
      "CARGO_INCREMENTAL" -> "0",
    )
    val dumps = dir / "dumps"
    os.makeDir.all(dumps)
    val check = os.proc(
      cargo.get,
      "check",
      "--workspace",
      "--all-targets",
      "--all-features",
      "--keep-going",
      "--message-format=short",
    ).call(cwd = dir, env = env, check = false, stderr = os.Pipe, mergeErrIntoOut = true)
    val checkOutput = check.out.text()
    val errors = checkOutput.linesIterator.collect { case errorPattern(crateDir, message) =>
      crateDir -> message
    }.toSeq.groupMap(_._1)(_._2)
    val broken = errors.keySet ++ written.map(_.name).filter(n =>
      checkOutput.contains(s"could not compile `$n`"),
    )
    // Without PyO3, as linking a test program with PyO3 needs the Python library
    val test = os.proc(
      cargo.get,
      "test",
      "--workspace",
      "--no-fail-fast",
      "--no-default-features",
      "--features",
      "serde",
      broken.toSeq.flatMap(b => Seq("--exclude", b)),
      // Only the tests in `tests/`: the crates have no unit tests or doc tests to build
      "--test",
      "*",
    ).call(
      cwd = dir,
      env = env + ("LINKML_DUMPS" -> dumps.toString),
      check = false,
      stderr = os.Pipe,
      mergeErrIntoOut = true,
    )
    val testOutput = test.out.text()
    val failures =
      failureSection.findAllMatchIn(testOutput).map(m => m.group(1) -> m.group(2)).toMap
    val tests = testLine.findAllMatchIn(testOutput).map { m =>
      m.group(1) -> Option.when(m.group(2) != "ok")(failures.getOrElse(m.group(1), m.group(2)))
    }.toMap
    Results(
      errors ++ broken.filterNot(errors.contains).map(_ -> Seq("could not compile")),
      tests,
      checkOutput + testOutput,
      dumps,
    )
  }

  private def checkCompiles(c: Crate): Unit = {
    requireCargo()
    c.files.get
    withClue(s"cargo output:\n${results.output.takeRight(5000)}\n") {
      results.errors.getOrElse(c.name, Nil) shouldBe empty
    }
  }

  private def checkTest(c: Crate, test: String): Unit = {
    checkCompiles(c)
    results.tests.get(test) match {
      case None => fail(s"The test did not run. cargo output:\n${results.output.takeRight(5000)}")
      case Some(Some(failure)) => fail(failure)
      case Some(None) =>
    }
  }

  /** The JSON that a passing Rust test dumped. */
  private def dumpOf(c: Crate, test: String): String = {
    checkTest(c, test)
    os.read(results.dumps / s"$test.json")
  }

  "The Rust generator" should {
    for (entry, c) <- ModelCatalogue.all.zip(catalogueCrates) do
      s"generate compiling Rust for model '${entry.name}'" when {
        "the model itself" should {
          "compile" in {
            skipModels.get(entry.name).foreach(cancel(_))
            checkCompiles(c)
          }
        }
        for instance <- entry.validInstances.distinct.filter(_.json.isDefined) do
          s"valid instance '${instance.name}'" should {
            "load, dump and load again" in {
              processSkip(entry, instance)
              checkTest(c, validTest(c.name, instance.name))
            }
            "dump JSON that the JSON Schema accepts" in {
              processSkip(entry, instance)
              badDumps.get((entry.name, instance.name)).foreach(cancel(_))
              val dump = dumpOf(c, validTest(c.name, instance.name))
              withClue(s"The dump $dump: ")(
                schemaErrors(jsonSchema(entry.model), dump) shouldBe empty,
              )
            }
            "dump the same JSON as it loaded" in {
              processSkip(entry, instance)
              badDumps.get((entry.name, instance.name)).foreach(cancel(_))
              notExact.get((entry.name, instance.name)).foreach(cancel(_))
              val dump = dumpOf(c, validTest(c.name, instance.name))
              withClue(s"The dump $dump differs from the input: ")(
                sameJson(dump, instance.json.get) shouldBe true,
              )
            }
          }
        for instance <- entry.invalidInstances.distinct.filter(_.json.isDefined) do
          s"invalid instance '${instance.name}'" should {
            "not load" in {
              processSkip(entry, instance)
              checkTest(c, invalidTest(c.name, instance.name))
            }
          }
      }

    for c <- clashingCrates do s"generate a compiling crate for '${c.name}'" in checkCompiles(c)

    "generate a compiling crate of the metamodel" which {
      "compiles" in checkCompiles(metamodelCrate)
      for test <- metamodelCrate.tests do s"passes $test" in checkTest(metamodelCrate, test)
    }

    "generate one file that compiles without warnings" which {
      "compiles" in checkCompiles(singleFileCrate)
      for test <- singleFileCrate.tests do s"passes $test" in checkTest(singleFileCrate, test)
    }

    for c <- featureCrates do
      s"generate a compiling crate for '${c.name}'" which {
        "compiles" in checkCompiles(c)
        for test <- c.tests do s"passes $test" in checkTest(c, test)
      }
  }
}

object RustCompileSpec {
  private val testDependencies =
    "\n[dev-dependencies]\nyaml_serde = \"0.10\"\nserde_json = \"1.0\"\n"

  /** The `Cargo.toml` of the crate with one `.rs` file. The code has no Cargo features, but the
    * crate declares `serde` anyway, as the tests are run with `--features serde`.
    */
  private def singleFileManifest(name: String): String =
    s"""[package]
       |name = "$name"
       |version = "0.0.0"
       |edition = "2021"
       |
       |[dependencies]
       |chrono = { version = "0.4.41", features = ["serde"] }
       |serde = { version = "1.0", features = ["derive"] }
       |serde_json = "1.0"
       |$testDependencies
       |[features]
       |default = ["serde"]
       |serde = []
       |""".stripMargin

  private def validTest(crate: String, instance: String): String =
    s"${crate}__${identifier(instance)}"

  private def invalidTest(crate: String, instance: String): String =
    s"${crate}__invalid__${identifier(instance)}"

  private val testPattern = """#\[test\]\s*fn (\w+)""".r

  /** A `path:line:column: error...` line of `cargo check --message-format=short`. */
  private val errorPattern = """^([A-Za-z0-9_]+)/[^:]+:\d+:\d+: error(.*)$""".r

  private val testLine = """(?m)^test (\S+) \.\.\. (ok|FAILED|ignored)""".r

  private val failureSection = """(?s)---- (\S+) stdout ----\n(.*?)(?=\n---- |\n\nfailures:\n)""".r

  /** [[name]] with the characters that can't be in a Rust identifier replaced by `_`. */
  def identifier(name: String): String =
    name.map(c => if c.isLetterOrDigit && c < 128 then c.toLower else '_')

  def load(body: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/rust/
           |name: test
           |prefixes:
           |  linkml: https://w3id.org/linkml/
           |  ex: https://example.org/rust/
           |default_prefix: ex
           |imports:
           |  - linkml:types
           |$body""".stripMargin,
      ),
    )

  /** The start of a test file with functions that check data with a [[root]] struct:
    *   - `round_trip` loads data, dumps it, and loads the dump again, in YAML and in JSON. It
    *     writes the JSON dump to the directory in `LINKML_DUMPS`, named after the test.
    *   - `same_as_json` checks that JSON data loads the same with serde_json as with yaml_serde,
    *     which also reads a number as a string
    *   - `rejects` checks that JSON data doesn't load
    */
  private def dataTestHeader(crate: String, root: String): String =
    s"""#![cfg(feature = "serde")]
       |#![allow(non_snake_case, dead_code)]
       |
       |use $crate::$root;
       |
       |fn round_trip(test: &str, text: &str) {
       |    let data: $root = yaml_serde::from_str(text).expect("load");
       |    let dumped = yaml_serde::to_string(&data).expect("dump");
       |    let again: $root = yaml_serde::from_str(&dumped)
       |        .unwrap_or_else(|e| panic!("load the dump: {e}\\n{dumped}"));
       |    assert_eq!(data, again, "the dump:\\n{dumped}");
       |    let json = serde_json::to_string(&data).expect("dump as JSON");
       |    let again: $root = serde_json::from_str(&json)
       |        .unwrap_or_else(|e| panic!("load the JSON dump: {e}\\n{json}"));
       |    assert_eq!(data, again, "the JSON dump:\\n{json}");
       |    if let Ok(dir) = std::env::var("LINKML_DUMPS") {
       |        std::fs::write(format!("{dir}/{test}.json"), json).expect("write the dump");
       |    }
       |}
       |
       |fn same_as_json(text: &str) {
       |    let data: $root = yaml_serde::from_str(text).expect("load");
       |    let from_json: $root = serde_json::from_str(text)
       |        .unwrap_or_else(|e| panic!("load as JSON: {e}"));
       |    assert_eq!(data, from_json, "loaded as YAML and as JSON");
       |}
       |
       |fn rejects(text: &str) {
       |    if let Ok(data) = serde_json::from_str::<$root>(text) {
       |        panic!("loaded as {}", serde_json::to_string(&data).unwrap());
       |    }
       |}
       |
       |""".stripMargin
}
