package eu.neverblink.linkml.generator.typescript

import eu.neverblink.linkml.generator.ClashingNames
import eu.neverblink.linkml.generator.DocumentModels.*
import eu.neverblink.linkml.generator.options.{TypeScriptErrorHandling, TypeScriptGeneratorOptions}
import eu.neverblink.linkml.schemaview.{ClassView, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec, TestEnvironment}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.util.Try

/** Type-checks the generated TypeScript of every catalogue model with the real `tsc`, and checks
  * the catalogue's JSON data against it: valid data must type-check, invalid data must not.
  *
  * Each data file is the generated model followed by `export const data: <tree root type> = <the
  * JSON>`, so `tsc` checks the JSON as an object literal (which includes excess property checks).
  * The compiler is installed by the `generator.jvm.test.typescriptCompiler` mill task, which Mill
  * passes in `LINKML_TYPESCRIPT_COMPILER`.
  */
class TypeScriptCompileSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import TypeScriptCompileSpec.*

  /** Directory with `node_modules/typescript`, prepared by the mill task. */
  val compiler: Option[os.Path] =
    Option(System.getenv("LINKML_TYPESCRIPT_COMPILER"))
      .filter(_.nonEmpty)
      .map(os.Path(_, os.pwd))
      .filter(dir => os.exists(dir / "node_modules" / "typescript"))

  private val bounds = "TypeScript types cannot express minimum_value/maximum_value"
  private val pattern = "TypeScript types cannot express patterns"
  private val memberCardinality = "TypeScript types cannot express cardinality in `any_of` members"

  /** Invalid instances whose problem the types cannot catch, and valid ones they reject. */
  private val itemCount = "TypeScript types cannot express the number of items in a list"
  private val allowedStrings =
    "TypeScript types do not express the string values that a slot or type allows"

  override val skipInstances: Map[(String, String), String] = Map(
    "cardinalityExplicit" -> "exactlyTwoTooFew" -> itemCount,
    "cardinalityExplicit" -> "exactlyTwoTooMany" -> itemCount,
    "cardinalityExplicit" -> "oneToThreeTooMany" -> itemCount,
    "listCardinality" -> "twoItems" -> itemCount,
    "constraints" -> "floatAboveMaximum" -> bounds,
    "constraints" -> "intBelowMinimum" -> bounds,
    "constraints" -> "stringNotMatchingPattern" -> pattern,
    "constraintsOnTypes" -> "floatAboveMaximum" -> bounds,
    "constraintsOnTypes" -> "intBelowMinimum" -> bounds,
    "constraintsOnTypes" -> "stringNotMatchingPattern" -> pattern,
    "typeDerivation" -> "excessiveCount" -> bounds,
    "mixinFacets" -> "tooLarge" -> bounds,
    "rangeOverride" -> "badPattern" -> pattern,
    "typeDerivation" -> "negativeCount" -> bounds,
    "typeDerivation" -> "lowercaseCode" -> pattern,
    "typed" -> "notDate" -> "TypeScript types cannot express string formats such as dates",
    "langString" -> "emptyMapping" -> "TypeScript types cannot require a non-empty object",
    "langString" -> "tooLongInLanguage" -> "TypeScript types cannot express lengths",
    "identifiedLangString" -> "tooShort" -> "TypeScript types cannot express lengths",
    "identifiedLangString" -> "tooLongPlain" -> "TypeScript types cannot express lengths",
    "identifiedLangString" -> "tooShortInLanguage" -> "TypeScript types cannot express lengths",
    "unionOf" -> "badPattern" -> pattern,
    "unionOf" -> "negative" -> bounds,
    "equalsStringIn" -> "colorNotInList" -> allowedStrings,
    "equalsStringIn" -> "homepageNotInList" -> allowedStrings,
    "equalsStringIn" -> "kindNotEqualsString" -> allowedStrings,
    "equalsStringIn" -> "statusNotInTypeList" -> allowedStrings,
    "equalsStringIn" -> "tagNotInList" -> allowedStrings,
    "allOf" -> "matchesFirstOnly" -> pattern,
    "allOfInheritance" -> "failsBase" -> pattern,
    "allOfInheritance" -> "failsSlotUsage" -> pattern,
    "noneOf" -> "matchesMember" -> pattern,
    "noneOfInheritance" -> "matchesBase" -> bounds,
    "noneOfInheritance" -> "matchesSlotUsage" -> bounds,
    "exactlyOneOf" -> "matchesBoth" -> bounds,
    "exactlyOneOf" -> "matchesNone" -> bounds,
    "exactlyOneOfInheritance" -> "matchesBothInBase" -> bounds,
    "exactlyOneOfInheritance" -> "matchesNone" -> bounds,
    "allOfMixins" -> "failsBase" -> pattern,
    "allOfMixins" -> "failsMixin" -> pattern,
    "noneOfMixins" -> "matchesBase" -> bounds,
    "noneOfMixins" -> "matchesMixin" -> bounds,
    "exactlyOneOfMixins" -> "matchesBothInBase" -> bounds,
    "exactlyOneOfMixins" -> "matchesNoneInMixin" -> bounds,
    "exactlyOneOfWidening" -> "matchesBothInBase" -> bounds,
    "exactlyOneOfWidening" -> "matchesNoneInSlotUsage" -> bounds,
    "allOfNoneOfChain" -> "failsBaseAllOf" -> bounds,
    "allOfNoneOfChain" -> "failsBaseNoneOf" -> bounds,
    "allOfNoneOfChain" -> "failsChildNoneOf" -> bounds,
    "allOfNoneOfChain" -> "failsGrandchildNoneOf" -> bounds,
    "memberCardinality" -> "twoStrings" -> memberCardinality,
    "memberCardinality" -> "integerAndString" -> memberCardinality,
    "memberCardinality" -> "oneInteger" -> memberCardinality,
    "nestedExpressions" -> "largeInteger" -> bounds,
    "unionRange" -> "float" -> "TypeScript types cannot tell integers from other numbers",
  )

  /** Generated files of one model, by file name relative to the output directory. */
  private final case class Generated(
      model: Try[String],
      modelFile: String,
      modelLines: Int,
      instanceFiles: Map[(Boolean, String), String],
  )

  private val resultOptions =
    TypeScriptGeneratorOptions(errorHandling = TypeScriptErrorHandling.Result)

  /** Models with names that clash with types used in generated code. */
  private val clashing: Seq[Model] =
    ClashingNames.catalogue(sv => Seq(TypeScriptGenerator(using sv).serialize(resultOptions)))

  private val functionModels: Seq[Model] =
    (catalogue ++ clashing).filter(_.sv.root.functions.nonEmpty)

  private lazy val outDir: os.Path = os.temp.dir(prefix = "linkml-ts-")

  private lazy val generated: Map[String, Generated] =
    (catalogue ++ documentForms ++ clashing).map { entry =>
      val dir = safeName(entry.name)
      val modelFile = s"$dir/model.ts"
      val model = Try(TypeScriptGenerator(using entry.sv).serialize())
      val instanceFiles = (for
        source <- model.toOption.toSeq
        root <- entry.sv.treeRoot.toSeq
        (valid, instances) <- Seq(true -> entry.valid, false -> entry.invalid)
        (name, json) <- instances
      yield {
        val tpe = documentType(root, source)(using entry.sv)
        val prefix = if valid then "valid" else "invalid"
        val file = s"$dir/${prefix}_${safeName(name)}.ts"
        os.write.over(
          outDir / os.RelPath(file),
          s"$source\nexport const data: $tpe = ${json.strip};\n",
          createFolders = true,
        )
        (valid, name) -> file
      }).toMap
      model.foreach(source =>
        os.write.over(outDir / os.RelPath(modelFile), source, createFolders = true),
      )
      entry.name -> Generated(
        model,
        modelFile,
        model.map(_.linesIterator.size).getOrElse(0),
        instanceFiles,
      )
    }.toMap

  /** The models with functions, generated again in `result` error handling mode. */
  private lazy val resultMode: Map[String, String] =
    functionModels.map { entry =>
      val file = s"${safeName(entry.name)}/model_result.ts"
      os.write.over(
        outDir / os.RelPath(file),
        TypeScriptGenerator(using entry.sv).serialize(resultOptions),
        createFolders = true,
      )
      entry.name -> file
    }.toMap

  /** `tsc` diagnostics by file, from a single run over all the generated files. */
  private lazy val diagnostics: Map[String, Seq[Diagnostic]] = {
    val dir = compiler.getOrElse(throw IllegalStateException("no TypeScript compiler"))
    generated // write the files
    resultMode
    os.write.over(outDir / "tsconfig.json", tsconfig)
    // The generated code is an ES module
    os.write.over(outDir / "package.json", """{"type": "module"}""")
    val result = os.call(
      ("node", (dir / "node_modules" / "typescript" / "bin" / "tsc").toString, "-p", "."),
      cwd = outDir,
      check = false,
      stderr = os.Pipe,
    )
    val parsed = result.out.lines().flatMap(parseDiagnostic)
    if result.exitCode != 0 && parsed.isEmpty then
      throw RuntimeException(
        s"tsc exited with ${result.exitCode} and no diagnostics:\n" +
          result.out.text() + result.err.text(),
      )
    parsed.groupBy(_.file)
  }

  private def requireCompiler(): Unit =
    if compiler.isEmpty then
      TestEnvironment.missing(
        "The TypeScript compiler is not installed. Run the tests with Mill, which installs it " +
          "(needs Node.js 22+ and npm on the PATH) and sets LINKML_TYPESCRIPT_COMPILER",
      )

  private def errorsIn(file: String, fromLine: Int): Seq[Diagnostic] =
    diagnostics.getOrElse(file, Nil).filter(_.line > fromLine)

  /** The errors in one document, after checking that its model type-checks. */
  private def documentErrors(model: String, valid: Boolean, document: String): Seq[Diagnostic] = {
    requireCompiler()
    val gen = generated(model)
    gen.model.get
    withClue("the model itself: ")(errorsIn(gen.modelFile, 0) shouldBe empty)
    val file = gen.instanceFiles.getOrElse((valid, document), cancel("The model has no tree root"))
    errorsIn(file, gen.modelLines)
  }

  "TypeScript generator" should {
    for entry <- functionModels do
      s"generate TypeScript for the functions of model '${entry.name}' in result mode" in {
        requireCompiler()
        errorsIn(resultMode(entry.name), 0) shouldBe empty
      }

    for entry <- ModelCatalogue.all do
      s"generate TypeScript for model '${entry.name}'" when {
        "the model itself" should {
          "type-check" in {
            skipModels.get(entry.name).foreach(cancel(_))
            requireCompiler()
            val gen = generated(entry.name)
            gen.model.get
            errorsIn(gen.modelFile, 0) shouldBe empty
          }
        }
        for
          (valid, instances) <- Seq(true -> entry.validInstances, false -> entry.invalidInstances)
          instance <- instances.filter(_.json.isDefined).distinct
        do
          val kind = if valid then "valid" else "invalid"
          s"$kind instance '${instance.name}'" in {
            processSkip(entry, instance)
            val errors = documentErrors(entry.name, valid, instance.name)
            if valid then errors shouldBe empty
            else errors should not be empty
          }
      }

    for model <- clashing do
      s"generate TypeScript for '${model.name}'" in {
        requireCompiler()
        val gen = generated(model.name)
        gen.model.get
        errorsIn(gen.modelFile, 0) shouldBe empty
      }

    for model <- documentForms do
      s"type a document of model '${model.name}'" when {
        for (document, _) <- model.valid do
          s"valid document '$document'" in {
            documentErrors(model.name, true, document) shouldBe empty
          }
        for (document, _) <- model.invalid do
          s"invalid document '$document'" in {
            documentErrors(model.name, false, document) should not be empty
          }
      }
  }
}

object TypeScriptCompileSpec {

  /** One `tsc` error, with the line in its file. */
  final case class Diagnostic(file: String, line: Int, message: String)

  private val diagnosticPattern = """^(.+?)\((\d+),\d+\): error (.*)$""".r

  private def parseDiagnostic(line: String): Option[Diagnostic] = line match {
    case diagnosticPattern(file, lineNo, message) => Some(Diagnostic(file, lineNo.toInt, message))
    case _ => None
  }

  /** TS type of a whole JSON document: the document type if the model has one, otherwise the tree
    * root.
    */
  def documentType(root: ClassView, source: String)(using SchemaView): String = {
    val renamer = TypeScriptRenamer()
    val document = renamer.documentTypeName
    if source.contains(s"export type $document =") then document
    else renamer.unionName(root).getOrElse(renamer.className(root))
  }

  private val tsconfig: String =
    """{
      |  "compilerOptions": {
      |    "strict": true,
      |    "noEmit": true,
      |    "target": "es2022",
      |    "module": "nodenext",
      |    "erasableSyntaxOnly": true,
      |    "verbatimModuleSyntax": true,
      |    "pretty": false,
      |    "types": []
      |  },
      |  "include": ["**/*.ts"]
      |}
      |""".stripMargin
}
