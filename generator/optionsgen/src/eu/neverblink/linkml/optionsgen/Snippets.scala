package eu.neverblink.linkml.optionsgen

import eu.neverblink.linkml.generator.SchemaImporter
import eu.neverblink.linkml.generator.go.GoRenamer
import eu.neverblink.linkml.generator.rust.RustRenamer
import eu.neverblink.linkml.schemaview.EnumAttributeView

import java.util.Locale

/** An SDK, with the name and the code block language of its tab in the docs. */
enum Sdk(val label: String, val lang: String) {
  case Cli extends Sdk("CLI", "shell")
  case Python extends Sdk("Python", "python")
  case JavaScript extends Sdk("JavaScript", "js")
  case Rust extends Sdk("Rust", "rust")
  case Go extends Sdk("Go", "go")
  case C extends Sdk("C", "c")
  case Scala extends Sdk("Scala", "scala")
}

/** The example of one converter in one SDK, which the docs show and the tests run.
  *
  * @param imports
  *   the imports, which a test with several snippets needs on their own
  * @param result
  *   the variable with the output, which the tests check
  */
final case class Snippet(sdk: Sdk, imports: Seq[String], body: String, result: String) {
  def code: String = if imports.isEmpty then body else imports.mkString("\n") + "\n\n" + body
}

/** The examples of each converter. They start from PROV-O, as `ohi get w3c/prov-o` saves it, and
  * set the options that have `examples` in the schema.
  */
object Snippets {

  val generatorInput = "prov-o.linkml.yaml"

  /** The input file of each importer, and the `--format` of `ohi get w3c/prov-o` for it. */
  private val importerInputs: Map[String, (format: String, file: String)] = Map(
    "from_owl" -> (format = "owl-turtle", file = "prov-o.ttl"),
    "from_ossie" -> (format = "ossie-yaml", file = "prov-o.ossie.yaml"),
    "from_neo4j_ontology" -> (format = "neo4j-yaml", file = "prov-o.neo4j.yaml"),
    "from_shacl" -> (format = "shacl-turtle", file = "prov-o.shacl.ttl"),
  )

  /** Where the command line example writes. Stdout for the converters not here. */
  private val cliOutputs = Map(
    "json_schema" -> "prov-o.schema.json",
    "shacl" -> "prov-o.shacl.ttl",
    "rdfs" -> "prov-o.rdfs.ttl",
    "jsonld_context" -> "prov-o.context.jsonld",
    "linkml" -> "prov-o.derived.yaml",
    "frictionless" -> "datapackage/",
    "graphql" -> "prov-o.graphql",
    "typescript" -> "prov-o.ts",
    "pydantic" -> "prov_o.py",
    "kotlin" -> "ProvO.kt",
    "go" -> "prov_o.go",
    "er_diagram" -> "prov-o.mmd",
    "docs" -> "prov-o.md",
    "okf" -> "ontology/",
    "ossie" -> "prov-o.ossie.json",
    "neo4j_ontology" -> "prov-o.neo4j.json",
    "owl" -> "prov-o.owl.ttl",
    "scala" -> "src/org/example/prov/",
    "translation" -> "prov-o.translation.json",
    "from_owl" -> "prov.yaml",
    "from_ossie" -> "prov.yaml",
    "from_neo4j_ontology" -> "prov.yaml",
    "from_shacl" -> "prov.yaml",
  )

  /** Packages that differ from the options name. */
  private val scalaPackages = Map("neo4j_ontology" -> "neo4j", "from_neo4j_ontology" -> "neo4j")

  /** The input file of a converter. */
  def input(function: ConverterFunction): String =
    if function.isImporter then importerInputs(function.name).file else generatorInput

  def apply(function: ConverterFunction, schema: OptionsSchema): Seq[Snippet] = {
    val examples = examplesOf(function)
    if function.isImporter then
      Seq(
        cli(function, examples),
        python(function, examples),
        javaScript(function, examples),
        rust(function, examples),
        go(function, examples),
        c(function, examples),
        scala(function, examples, schema),
      )
    else generate(function, examples, None, schema)
  }

  /** The importer and the generator of the chaining example. */
  val chainNames: (importer: String, generator: String) =
    (importer = "from_owl", generator = "shacl")

  /** The example that imports a document and generates from the schema, without writing it. */
  def chain(schema: OptionsSchema): Seq[Snippet] = {
    val importer = schema.functions.find(_.name == chainNames.importer).get
    val generator = schema.functions.find(_.name == chainNames.generator).get
    generate(generator, examplesOf(generator), Some((importer, examplesOf(importer))), schema)
  }

  /** The importer whose input file it is. */
  def chainInput(schema: OptionsSchema): String =
    input(schema.functions.find(_.name == chainNames.importer).get)

  private type Examples = Seq[(OptionField, String)]

  /** An importer with the examples of its options, or None for the LinkML of PROV-O. */
  private type Source = Option[(importer: ConverterFunction, examples: Examples)]

  /** The options with `examples` in the schema, and their first example. */
  private def examplesOf(function: ConverterFunction): Examples = {
    val examples = function.options.fields.flatMap(f => f.examples.headOption.map(f -> _))
    examples.foreach { (f, _) =>
      if f.valueClass.isDefined then
        sys.error(s"Option ${f.name} of ${function.name}: examples of objects are not supported")
    }
    function.options.fields.filter(f => f.required && f.default.isEmpty)
      .filterNot(f => examples.exists(_._1 == f))
      .foreach(f => sys.error(s"Required option ${f.name} of ${function.name} needs an example"))
    examples
  }

  /** The examples of a generator, run on the schema of `source`. */
  private def generate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
      schema: OptionsSchema,
  ): Seq[Snippet] = Seq(
    source.fold(cli(function, examples))(cliChain(_, function, examples)),
    pythonGenerate(function, examples, source),
    javaScriptGenerate(function, examples, source),
    rustGenerate(function, examples, source),
    goGenerate(function, examples, source),
    cGenerate(function, examples, source),
    scalaGenerate(function, examples, source, schema),
  )

  private def cliFlags(function: ConverterFunction, examples: Examples): Seq[String] =
    examples.map { (f, value) =>
      if !f.onCli then sys.error(s"Option ${f.name} of ${function.name} is not on the command line")
      if f.valueType == "Boolean" then if value == "true" then f.cliFlag else s"${f.cliFlag}=false"
      else s"${f.cliFlag} $value"
    }

  private def cli(function: ConverterFunction, examples: Examples): Snippet = {
    val get =
      if function.isImporter then
        s"ohi get w3c/prov-o --format ${importerInputs(function.name).format}"
      else "ohi get w3c/prov-o"
    val to = cliOutputs.get(function.name).map(path => s"--to $path")
    val command =
      (s"ohi linkml ${function.cliCommand}" +: cliFlags(function, examples)).mkString(" ")
    val rest = (to.toSeq :+ input(function)).mkString(" ")
    val lines =
      if command.length + rest.length + 1 <= Code.maxLine then Seq(s"$command $rest")
      else Seq(s"$command \\", s"  $rest")
    Snippet(Sdk.Cli, Nil, (get +: lines).mkString("\n"), "")
  }

  /** `from <format> … to <generator> …`. The importer takes no options that shape the text. */
  private def cliChain(
      source: (importer: ConverterFunction, examples: Examples),
      function: ConverterFunction,
      examples: Examples,
  ): Snippet = {
    val importer = source.importer
    val get = s"ohi get w3c/prov-o --format ${importerInputs(importer.name).format}"
    val from = (s"ohi linkml ${importer.cliCommand}" +:
      cliFlags(importer, byStep(source.examples)._1) :+ input(importer)).mkString(" ")
    val to = ((function.cliCommand +: cliFlags(function, examples)) ++
      cliOutputs.get(function.name).map(path => s"-o $path")).mkString(" ")
    val lines =
      if from.length + to.length + 1 <= Code.maxLine then Seq(s"$from $to")
      else Seq(s"$from \\", s"  $to")
    Snippet(Sdk.Cli, Nil, (get +: lines).mkString("\n"), "")
  }

  /** The examples of an importer: those for its loader, and those for `serialize`, which shape the
    * text.
    */
  private def byStep(examples: Examples): (Examples, Examples) =
    examples.partition((f, _) => !SchemaImporter.textOptions.contains(f.name))

  // Python

  /** The imports, and the `with` statement that loads the schema as `schema`. */
  private def pythonOpen(source: Source): (Seq[String], String) = source match {
    case None =>
      (Seq("import ohi_linkml"), s"""with ohi_linkml.load_file("$generatorInput") as schema:""")
    case Some(importer, examples) =>
      val open = Code.call(
        s"with ohi_linkml.${importer.loader.get.name}(",
        s"""Path("${input(importer)}").read_text()""" +: byStep(examples)._1.map(pythonArg),
        ") as schema:",
        "    ",
      )
      (Seq("from pathlib import Path", "", "import ohi_linkml"), open)
  }

  private def python(function: ConverterFunction, examples: Examples): Snippet = {
    val (imports, open) = pythonOpen(Some((function, examples)))
    val serialize =
      Code.call(
        "output = schema.serialize(",
        byStep(examples)._2.map(pythonArg),
        ")",
        "    ",
        "    ",
      )
    Snippet(Sdk.Python, imports, s"$open\n$serialize", "output")
  }

  private def pythonGenerate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
  ): Snippet = {
    val (imports, open) = pythonOpen(source)
    val result = resultName(function)
    val call =
      Code.call(s"$result = schema.${function.name}(", examples.map(pythonArg), ")", "    ", "    ")
    Snippet(Sdk.Python, imports, s"$open\n$call", result)
  }

  private def pythonArg(f: OptionField, value: String): String =
    s"${f.name}=${pythonValue(f, value)}"

  private def pythonValue(f: OptionField, value: String): String = f.valueType match {
    case "Boolean" => value.capitalize
    case "Int" => value
    case _ => Code.quoted(value)
  }

  // JavaScript

  private val jsImports = Seq(
    """import { readFileSync } from "node:fs";""",
    """import { LinkML } from "@neverblink/linkml";""",
  )

  private def jsRead(file: String): String = s"""readFileSync("$file", "utf8")"""

  private def jsOptions(examples: Examples): Seq[String] =
    if examples.isEmpty then Nil
    else
      Seq(examples.map((f, value) => s"${f.name}: ${jsValue(f, value)}").mkString("{ ", ", ", " }"))

  /** The code that loads the schema as `view`. */
  private def jsLoad(source: Source): String = {
    val load = source match {
      case None =>
        s"""const yaml = ${jsRead(generatorInput)};
           |const { view, report } = LinkML.loadFromString(yaml, {});""".stripMargin
      case Some(importer, examples) =>
        Code.call(
          s"const { view, report } = LinkML.${importer.loader.get.jsName}(",
          jsRead(input(importer)) +: jsOptions(byStep(examples)._1),
          ");",
          "  ",
        )
    }
    s"$load\nif (!view) throw new Error(JSON.stringify(report));"
  }

  private def javaScript(function: ConverterFunction, examples: Examples): Snippet = {
    val serialize =
      Code.call("const output = view.serialize(", jsOptions(byStep(examples)._2), ");", "  ")
    Snippet(
      Sdk.JavaScript,
      jsImports,
      s"${jsLoad(Some((function, examples)))}\n$serialize",
      "output",
    )
  }

  private def javaScriptGenerate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
  ): Snippet = {
    val result = resultName(function)
    val call =
      Code.call(s"const $result = view.${function.scalaName}(", jsOptions(examples), ");", "  ")
    Snippet(Sdk.JavaScript, jsImports, s"${jsLoad(source)}\n$call", result)
  }

  private def jsValue(f: OptionField, value: String): String = f.valueType match {
    case "Boolean" | "Int" => value
    case _ => Code.quoted(value)
  }

  // Scala

  /** The package and the class of a converter. */
  private def scalaClass(function: ConverterFunction): String = {
    val c = function.options
    val pkg = c.scalaName.stripSuffix("GeneratorOptions").stripSuffix(
      "ImporterOptions",
    ).toLowerCase(Locale.ROOT)
    // A package named `java` would hide the JDK's `java` package from the code around it
    val scalaPackage =
      scalaPackages.getOrElse(function.name, if pkg == "java" then "javagen" else pkg)
    s"$scalaPackage.${c.scalaName.stripSuffix("Options")}"
  }

  /** The options with the examples, if there are any, and the option types they use. */
  private def scalaOptions(
      function: ConverterFunction,
      examples: Examples,
      schema: OptionsSchema,
  ): (Option[String], Seq[String]) = {
    val c = function.options
    val args = examples.map((f, value) => s"${f.scalaName} = ${scalaValue(f, value, schema)}")
    val enums = examples.collect { case (f, _) if f.isEnum => f.valueType }
    val types = Option.when(args.nonEmpty)(c.scalaName).toSeq ++ enums
    (Option.when(args.nonEmpty)(s"${c.scalaName}(${args.mkString(", ")})"), types)
  }

  private def scalaImports(
      optionTypes: Seq[String],
      classes: Seq[String],
      schemaView: Boolean,
      files: Boolean,
  ): Seq[String] = {
    val types = optionTypes.distinct
    Seq(
      Option.when(types.nonEmpty) {
        val prefix = "import eu.neverblink.linkml.generator.options."
        if types.sizeIs == 1 && prefix.length + types.head.length <= Code.maxLine
        then prefix + types.head
        else prefix + "*"
      },
    ).flatten ++ classes.map(c => s"import eu.neverblink.linkml.generator.$c") ++
      Option.when(schemaView)(
        "import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}",
      ) ++
      Option.when(files)("\nimport java.nio.file.{Files, Path}")
  }

  private def scalaRead(file: String): String = s"""Files.readString(Path.of("$file"))"""

  private def scala(
      function: ConverterFunction,
      examples: Examples,
      schema: OptionsSchema,
  ): Snippet = {
    val (options, types) = scalaOptions(function, examples, schema)
    val className = scalaClass(function).split('.').last
    val imports = scalaImports(types, Seq(scalaClass(function)), schemaView = false, files = true)
    val call = Code.call(
      s"val schema = $className().serializeFromString(",
      scalaRead(input(function)) +: options.toSeq,
      ")",
      "  ",
    )
    Snippet(Sdk.Scala, imports, call, "schema")
  }

  private def scalaGenerate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
      schema: OptionsSchema,
  ): Snippet = {
    val method = function.returns match {
      case Returns.Document => "serialize"
      case Returns.Map(_) if function.name != "scala" && function.name != "java" =>
        "generateFiles"
      case _ => "generate"
    }
    val result = resultName(function)
    val (options, types) = scalaOptions(function, examples, schema)
    val (load, importerTypes, importerClass) = source match {
      case None =>
        val load =
          s"""val loaded = SchemaView.loadSchemaViewFromUri("$generatorInput")
             |given SchemaView = SchemaIssues.orThrow(loaded)""".stripMargin
        (load, Nil, None)
      case Some(importer, importerExamples) =>
        val (importerOptions, importerTypes) =
          scalaOptions(importer, byStep(importerExamples)._1, schema)
        val className = scalaClass(importer).split('.').last
        val withOptions = importerOptions.fold("")(_ => ", options")
        val load = Seq(
          importerOptions.map(o => s"val options = $o"),
          Some(s"val importer = $className()"),
          Some(
            Code.call(
              "val schema = importer.importSchemaFromString(",
              scalaRead(input(importer)) +: importerOptions.map(_ => "options").toSeq,
              ")",
              "  ",
            ),
          ),
          Some(s"given SchemaView = SchemaIssues.orThrow(importer.load(schema$withOptions))"),
        ).flatten.mkString("\n")
        (load, importerTypes, Some(scalaClass(importer)))
    }
    val imports = scalaImports(
      importerTypes ++ types,
      importerClass.toSeq :+ scalaClass(function),
      schemaView = true,
      files = source.isDefined,
    )
    val call = Code.call(
      s"val $result = ${scalaClass(function).split('.').last}().$method(",
      options.toSeq,
      ")",
      "  ",
    )
    Snippet(Sdk.Scala, imports, s"$load\n$call", result)
  }

  private def scalaValue(f: OptionField, value: String, schema: OptionsSchema): String = {
    val v = f.valueType match {
      case "Boolean" | "Int" => value
      case "String" => Code.quoted(value)
      case enumName =>
        schema.enums.find(schema.enumName(_) == enumName)
          .flatMap(ev => schema.enumCases(ev).find(_.name == value))
          .fold(sys.error(s"Option ${f.name}: no value $value in $enumName"))(_.scalaCase)
    }
    if f.required then v else s"Some($v)"
  }

  // Rust

  /** `&Default::default()`, or a struct literal with the examples. */
  private def rustOptions(name: String, examples: Examples, fields: Int): String =
    if examples.isEmpty then "&Default::default()"
    else
      examples.map((f, value) =>
        s"    ${RustRenamer(using f.attribute.slotView.sv).slotName(f.attribute.slotView)}: " +
          s"${rustValue(f, value)},\n",
      ).mkString(
        s"&$name {\n",
        "",
        (if examples.sizeIs < fields then "    ..Default::default()\n" else "") + "}",
      )

  private def rustCall(start: String, args: Seq[String], options: String): String =
    s"$start(${(args :+ options).mkString(", ")})?;"

  /** The items to `use`, and the code that loads the schema as `schema`. */
  private def rustLoad(source: Source): (Seq[String], String) = source match {
    case None =>
      (Seq("load_file"), s"""let schema = load_file("$generatorInput", &Default::default())?;""")
    case Some(importer, examples) =>
      val load = byStep(examples)._1
      val loader = importer.loader.get
      val struct = RustRenamer(using importer.options.cv.sv).className(importer.options.cv)
      val options = rustOptions(struct, load, importer.options.fields.size)
      val code = s"""let document = std::fs::read_to_string("${input(importer)}")?;
                    |${rustCall(s"let schema = ${loader.name}", Seq("&document"), options)}"""
        .stripMargin
      (
        loader.name +: (Option.when(load.nonEmpty)(struct).toSeq ++ load.flatMap((f, _) =>
          rustEnum(f),
        )),
        code,
      )
  }

  private def rust(function: ConverterFunction, examples: Examples): Snippet = {
    val (uses, load) = rustLoad(Some((function, examples)))
    val text = byStep(examples)._2
    val serializeOptions = rustOptions("SerializeOptions", text, SchemaImporter.textOptions.size)
    val body = s"$load\n${rustCall("let output = schema.serialize", Nil, serializeOptions)}"
    val types =
      Option.when(text.nonEmpty)("SerializeOptions").toSeq ++ text.flatMap((f, _) => rustEnum(f))
    Snippet(Sdk.Rust, Seq(rustUse(uses ++ types)), body, "output")
  }

  private def rustGenerate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
  ): Snippet = {
    val (uses, load) = rustLoad(source)
    val struct = RustRenamer(using function.options.cv.sv).className(function.options.cv)
    val result = resultName(function)
    val options = rustOptions(struct, examples, function.options.fields.size)
    val body = s"$load\n${rustCall(s"let $result = schema.${function.name}", Nil, options)}"
    val types =
      Option.when(examples.nonEmpty)(struct).toSeq ++ examples.flatMap((f, _) => rustEnum(f))
    Snippet(Sdk.Rust, Seq(rustUse(uses ++ types)), body, result)
  }

  /** The `use` of [[items]] from the crate, sorted as rustfmt sorts them. */
  private def rustUse(items: Seq[String]): String = {
    val (functions, types) = items.distinct.partition(_.head.isLower)
    val sorted = functions.sorted ++ types.sorted
    val line = s"use ohi_linkml::{${sorted.mkString(", ")}};"
    if sorted.sizeIs == 1 then s"use ohi_linkml::${sorted.head};"
    else if line.length <= Code.maxLine then line
    else s"use ohi_linkml::{\n    ${sorted.mkString(", ")},\n};"
  }

  /** The Rust enum of an option, if it is one. */
  private def rustEnum(f: OptionField): Option[String] = f.attribute match {
    case EnumAttributeView(_, _, ev) => Some(RustRenamer(using ev.sv).enumName(ev))
    case _ => None
  }

  /** The value of an option in Rust, which is an `Option` if the option has no default. */
  private def rustValue(f: OptionField, value: String): String = {
    val v = rustEnum(f) match {
      case Some(enumName) => s"$enumName::${RustRenamer.variantName(value)}"
      case None =>
        f.valueType match {
          case "Boolean" | "Int" => value
          case _ => Code.quoted(value) + ".to_owned()"
        }
    }
    if f.required then v else s"Some($v)"
  }

  // Go

  /** `nil`, or a pointer to a struct literal with the examples. */
  private def goOptions(function: ConverterFunction, examples: Examples): String =
    goOptions(GoBindingsGen.optionsName(function), examples)

  private def goOptions(struct: String, examples: Examples): String =
    if examples.isEmpty then "nil"
    else {
      val names = examples.map((f, _) =>
        s"${GoRenamer(using f.attribute.slotView.sv).slotName(f.attribute.slotView)}:",
      )
      val width = names.map(_.length).max
      names.zip(examples).map { case (name, (f, value)) =>
        s"\t${name.padTo(width, ' ')} ${goValue(f, value)},\n"
      }.mkString(s"&linkml.$struct{\n", "", "}")
    }

  /** The value of an option in Go, which is a pointer if it can be left out. */
  private def goValue(f: OptionField, value: String): String = f.attribute match {
    case EnumAttributeView(_, _, ev) =>
      val pv = ev.derivedValues.map(_.pv).find(_.text == value).get
      s"linkml.${GoRenamer(using ev.sv).permissibleValueName(ev, pv)}"
    case _ =>
      val v = f.valueType match {
        case "Boolean" | "Int" => value
        case _ => Code.quoted(value)
      }
      if f.required && f.default.isEmpty then v else s"linkml.Ptr($v)"
  }

  /** An assignment, and the check of its error. */
  private def goAssign(result: String, call: String): String =
    s"""$result, err := $call
       |if err != nil {
       |	return err
       |}""".stripMargin

  /** The imports, and the code that loads the schema as `schema`. */
  private def goLoad(source: Source): (Seq[String], String) = source match {
    case None =>
      val load = goAssign("schema", s"""linkml.LoadFile("$generatorInput", nil)""")
      (Seq(goImport), s"$load\ndefer schema.Close()")
    case Some(importer, examples) =>
      val read = goAssign("document", s"""os.ReadFile("${input(importer)}")""")
      val options = goOptions(importer, byStep(examples)._1)
      val loader = GoBindingsGen.functionName(importer.loader.get.name)
      val load = goAssign("schema", s"linkml.$loader(string(document), $options)")
      (Seq("import \"os\"", goImport), s"$read\n$load\ndefer schema.Close()")
  }

  private val goImport = "import \"github.com/NeverBlink-OSS/ohi-go/linkml\""

  private def go(function: ConverterFunction, examples: Examples): Snippet = {
    val (imports, load) = goLoad(Some((function, examples)))
    val options = goOptions("SerializeOptions", byStep(examples)._2)
    Snippet(
      Sdk.Go,
      imports,
      s"$load\n${goAssign("output", s"schema.Serialize($options)")}",
      "output",
    )
  }

  private def goGenerate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
  ): Snippet = {
    val (imports, load) = goLoad(source)
    val result = resultName(function)
    val name = GoBindingsGen.functionName(function.name)
    val call = goAssign(result, s"schema.$name(${goOptions(function, examples)})")
    Snippet(Sdk.Go, imports, s"$load\n$call", result)
  }

  // C

  private val cIncludes = Seq("#include <stddef.h>", "#include \"ohi_linkml.h\"")

  private def cJson(examples: Examples): String =
    if examples.isEmpty then "NULL"
    else
      Code.quoted(
        examples.map((f, value) => s"\"${f.name}\": ${jsonValue(f, value)}").mkString(
          "{",
          ", ",
          "}",
        ),
      )

  /** The code that loads the schema as `schema`, and the strings to free afterwards. */
  private def cLoad(source: Source): (String, Seq[String]) = source match {
    case None =>
      val code =
        s"""char *report = NULL, *error = NULL;
           |long long schema =
           |    linkml_load_file("$generatorInput", NULL, &report, &error);""".stripMargin
      (code, Seq("report", "error"))
    case Some(importer, examples) =>
      val code =
        s"""/* document is the text of ${input(importer)}. */
           |char *not_imported = NULL, *report = NULL, *error = NULL;
           |${Code.call(
            s"long long schema = ${importer.loader.get.symbol}(",
            Seq("document", cJson(byStep(examples)._1), "&not_imported", "&report", "&error"),
            ");",
            "    ",
            trailing = false,
          )}""".stripMargin
      (code, Seq("not_imported", "report", "error"))
  }

  /** The schema loaded from `source`, `call` on it, and the strings freed. */
  private def cSnippet(source: Source, call: String, result: String): Snippet = {
    val (load, frees) = cLoad(source)
    val free = (result +: frees).map(s => s"linkml_free($s);").mkString("\n")
    Snippet(Sdk.C, cIncludes, s"$load\n$call\n$free\nlinkml_close(schema);", result)
  }

  private def c(function: ConverterFunction, examples: Examples): Snippet = {
    val call = Code.call(
      "char *output = linkml_serialize(",
      Seq("schema", cJson(byStep(examples)._2), "&error"),
      ");",
      "    ",
      trailing = false,
    )
    cSnippet(Some((function, examples)), call, "output")
  }

  private def cGenerate(
      function: ConverterFunction,
      examples: Examples,
      source: Source,
  ): Snippet = {
    val result = resultName(function)
    val call = Code.call(
      s"char *$result = ${function.symbol}(",
      Seq("schema", cJson(examples), "&error"),
      ");",
      "    ",
      trailing = false,
    )
    cSnippet(source, call, result)
  }

  private def jsonValue(f: OptionField, value: String): String = f.valueType match {
    case "Boolean" | "Int" => value
    case _ => Code.quoted(value)
  }

  /** The variable with a generator's output: text, files, or the statistics. */
  private def resultName(function: ConverterFunction): String = function.returns match {
    case Returns.Document => "output"
    case Returns.Map(_) => "files"
    case _ => "result"
  }
}

object Code {

  /** The longest line of a snippet, which fits the code blocks of the docs. */
  val maxLine = 72

  /** A call, on one line if it fits, or else with one argument per line and trailing commas.
    *
    * @param open
    *   the code up to and including the opening parenthesis
    * @param close
    *   the closing parenthesis and what follows it
    * @param indent
    *   the indentation of each argument on its own line
    * @param margin
    *   the indentation of the whole call
    * @param trailing
    *   whether the last argument on its own line gets a comma, which C does not allow
    */
  def call(
      open: String,
      args: Seq[String],
      close: String,
      indent: String,
      margin: String = "",
      trailing: Boolean = true,
  ): String = {
    val line = margin + open + args.mkString(", ") + close
    if line.length <= maxLine || args.isEmpty then line
    else
      val lines = args.zipWithIndex.map { (a, i) =>
        margin + indent + a + (if i < args.size - 1 || trailing then "," else "")
      }
      (s"$margin$open" +: lines :+ s"$margin$close").mkString("\n")
  }

  /** A double-quoted string literal, which Python, JavaScript, Scala, C and JSON all read. */
  def quoted(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
