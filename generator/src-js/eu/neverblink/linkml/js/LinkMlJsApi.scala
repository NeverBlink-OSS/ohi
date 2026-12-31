package eu.neverblink.linkml.js

import eu.neverblink.linkml.generator.docs.DocsGenerator
import eu.neverblink.linkml.generator.okf.OkfGenerator
import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator
import eu.neverblink.linkml.generator.graphql.GraphQlGenerator
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.kotlin.KotlinGenerator
import eu.neverblink.linkml.generator.pydantic.PydanticGenerator
import eu.neverblink.linkml.generator.typescript.TypeScriptGenerator
import eu.neverblink.linkml.generator.neo4j.{Neo4jOntologyGenerator, Neo4jOntologyImporter}
import eu.neverblink.linkml.generator.ossie.{OssieGenerator, OssieImporter}
import eu.neverblink.linkml.generator.owl.{OwlGenerator, OwlImporter}
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.javagen.JavaGenerator
import eu.neverblink.linkml.generator.rust.RustGenerator
import eu.neverblink.linkml.generator.shacl.{ShaclGenerator, ShaclImporter}
import eu.neverblink.linkml.generator.stats.StatsGenerator
import eu.neverblink.linkml.generator.jsonldcontext.JsonLdContextGenerator
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.generator.translation.TranslationGenerator
import eu.neverblink.linkml.generator.linkml.LinkMlGenerator
import eu.neverblink.linkml.generator.options
import eu.neverblink.linkml.generator.options.*
import eu.neverblink.linkml.generator.options.Codec.given
import eu.neverblink.linkml.generator.util.JsonUtil
import eu.neverblink.linkml.generator.frictionless.FrictionlessGenerator
import eu.neverblink.linkml.generator.SchemaImporter
import eu.neverblink.linkml.schemaview.{
  ImportMapImporter,
  Importer,
  SchemaIssues,
  SchemaValidator,
  SchemaView,
  StringImporter,
}
import eu.neverblink.linkml.schemaview.buildinfo.CurrentBuild
import eu.neverblink.linkml.rdf.RdfParseException
import eu.neverblink.linkml.runtime.SchemaConversionException
import eu.neverblink.linkml.validation.{Codec, SchemaFatal, SchemaIssue, SchemaValidationReport}
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, LinkmlYamlDecoder}
import eu.neverblink.yaml.Yaml

import scala.scalajs.js
import scala.scalajs.js.JSConverters.JSRichMap
import scala.scalajs.js.annotation.{JSExportAll, JSExportTopLevel}

/** Handle to a loaded, import-resolved LinkML schema.
  *
  * Wraps a Scala [[SchemaView]] so the schema is parsed once (with all `imports:` resolved) and can
  * then be reused across many generators, instead of re-parsing on every call. Create one with
  * [[LinkMlJsApi.loadFromString]] or [[LinkMlJsApi.loadFromPath]].
  *
  * Its methods are the functions of model/converter/all_generators.yaml, which also documents them.
  * Each takes the generator's options as a plain JS object, with their names in snake case. The
  * options left out take their defaults.
  */
@JSExportAll
final class SchemaViewJs private[js] (private[js] val underlying: SchemaView) {
  import SchemaViewJs.*
  private given SchemaView = underlying

  def jsonSchema(params: Params = js.undefined): String =
    JsonSchemaGenerator().serialize(decode[JsonSchemaGeneratorOptions](params))

  def shacl(params: Params = js.undefined): String =
    ShaclGenerator().serialize(decode[ShaclGeneratorOptions](params))

  /** Like [[shacl]], and also returns what it could not express. */
  def shaclWithWarnings(params: Params = js.undefined): GeneratedDocument =
    withWarnings(ShaclGenerator().serializeWithWarnings(decode[ShaclGeneratorOptions](params)))

  def rdfs(params: Params = js.undefined): String =
    RdfsGenerator().serialize(decode[RdfsGeneratorOptions](params))

  def jsonldContext(params: Params = js.undefined): String =
    JsonLdContextGenerator().serialize(decode[JsonLdContextGeneratorOptions](params))

  /** Like [[jsonldContext]], and also returns what it could not express. */
  def jsonldContextWithWarnings(params: Params = js.undefined): GeneratedDocument =
    withWarnings(
      JsonLdContextGenerator().serializeWithWarnings(decode[JsonLdContextGeneratorOptions](params)),
    )

  def linkml(params: Params = js.undefined): String =
    LinkMlJsApi.converting(LinkMlGenerator().serialize(decode[LinkMlGeneratorOptions](params)))

  def frictionless(params: Params = js.undefined): js.Dictionary[String] =
    FrictionlessGenerator().generateFiles(decode[FrictionlessGeneratorOptions](params))
      .toMap.toJSDictionary

  def graphql(params: Params = js.undefined): String =
    GraphQlGenerator().serialize(decode[GraphQlGeneratorOptions](params))

  def typescript(params: Params = js.undefined): String =
    TypeScriptGenerator().serialize(decode[TypeScriptGeneratorOptions](params))

  def pydantic(params: Params = js.undefined): String =
    PydanticGenerator().serialize(decode[PydanticGeneratorOptions](params))

  def kotlin(params: Params = js.undefined): String =
    KotlinGenerator().serialize(decode[KotlinGeneratorOptions](params))

  def erDiagram(params: Params = js.undefined): String =
    ErDiagramGenerator().serialize(decode[ErDiagramGeneratorOptions](params))

  def docs(params: Params = js.undefined): js.Dictionary[String] = {
    val options = decode[DocsGeneratorOptions](params)
    val generator = if (options.format == DocsFormat.Html) htmlDocs else markdownDocs
    generator.generateFiles(options).map(_.toTuple).toMap.toJSDictionary
  }

  // Reused, so that writing one page at a time with `only_file` prepares the pages only once. A
  // generator caches only what it prepared for its last options, so each format has its own
  // generator. Otherwise the playground's Copy, which writes Markdown, would reset the HTML cache.
  private lazy val markdownDocs = DocsGenerator()
  private lazy val htmlDocs = DocsGenerator()

  def okf(params: Params = js.undefined): js.Dictionary[String] =
    OkfGenerator().generateFiles(decode[OkfGeneratorOptions](params))
      .map(_.toTuple).toMap.toJSDictionary

  def ossie(params: Params = js.undefined): String =
    LinkMlJsApi.converting(OssieGenerator().serialize(decode[OssieGeneratorOptions](params)))

  def neo4jOntology(params: Params = js.undefined): String =
    Neo4jOntologyGenerator().serialize(decode[Neo4jOntologyGeneratorOptions](params))

  /** Like [[neo4jOntology]], and also returns what it could not express. */
  def neo4jOntologyWithWarnings(params: Params = js.undefined): GeneratedDocument =
    withWarnings(
      Neo4jOntologyGenerator().serializeWithWarnings(decode[Neo4jOntologyGeneratorOptions](params)),
    )

  def owl(params: Params = js.undefined): String =
    LinkMlJsApi.converting(OwlGenerator().serialize(decode[OwlGeneratorOptions](params)))

  def scala(params: Params = js.undefined): js.Dictionary[String] =
    ScalaGenerator().generate(decode[ScalaGeneratorOptions](params)).toMap.toJSDictionary

  def java(params: Params = js.undefined): js.Dictionary[String] =
    JavaGenerator().generate(decode[JavaGeneratorOptions](params)).toMap.toJSDictionary

  def rust(params: Params = js.undefined): js.Dictionary[String] =
    RustGenerator().generateFiles(decode[RustGeneratorOptions](params)).toMap.toJSDictionary

  def stats(params: Params = js.undefined): js.Any = {
    val stats = StatsGenerator().generate(decode[StatsGeneratorOptions](params))
    js.JSON.parse(JsonUtil.yamlToJson(StatsGenerator.codec.encode(stats)))
  }

  def translation(params: Params = js.undefined): String =
    TranslationGenerator().serialize(decode[TranslationGeneratorOptions](params))

  /** The schema as it was loaded, without its imports merged in, as YAML or JSON depending on the
    * `format` option.
    */
  def serialize(params: Params = js.undefined): String = {
    val options = decode[SerializeOptions](params)
    JsonUtil.writeSchema(underlying.root, options.fullUris, options.format)
  }
}

private[js] object SchemaViewJs {

  /** The options of a generator or importer, as a plain JS object. */
  type Params = js.UndefOr[js.Object]

  /** A `GeneratedDocument` of `model/converter`, as a plain JS object. */
  def withWarnings(generated: options.GeneratedDocument): GeneratedDocument =
    js.JSON.parse(
      JsonUtil.yamlToJson(
        LinkmlYamlCodec.derivedEncoder[options.GeneratedDocument].encode(generated),
      ),
    )

  /** The options of a generator or importer, from the plain JS object the caller passed. */
  def decode[T](params: Params)(using decoder: LinkmlYamlDecoder[T]): T =
    Yaml.parse(params.fold("{}")(js.JSON.stringify(_))) match {
      case Right(node) =>
        try decoder.decode(node)
        catch { case e: Exception => throw RuntimeException(s"Invalid options: ${e.getMessage}") }
      case Left(error) => throw RuntimeException(s"Invalid options: ${error.getMessage}")
    }
}

/** A `SchemaValidationReport` (model/validation-report.yaml) as a plain JS object. Only a name for
  * the TypeScript declarations. In TS it is the type generated from model/issue-types.yaml.
  */
type SchemaValidationReport = js.Any

/** A `GeneratedDocument` (model/converter/shared.yaml) as a plain JS object. Only a name for the
  * TypeScript declarations: there, it is the type generated from the model.
  */
type GeneratedDocument = js.Any

/** A `BuildInfo` (model/build-info.yaml) as a plain JS object. Only a name for the TypeScript
  * declarations: there, it is the type generated from model/build-info.yaml.
  */
type BuildInfo = js.Any

/** What loading a schema produced: always a validation report, and a usable handle if the schema
  * could be loaded at all. For a schema an importer made, also what it could not import.
  */
@JSExportAll
final class LoadResult private[js] (
    val view: js.UndefOr[SchemaViewJs],
    val report: SchemaValidationReport,
    val notImported: js.UndefOr[js.Any] = js.undefined,
)

@JSExportTopLevel("LinkML")
@JSExportAll
object LinkMlJsApi {
  import SchemaViewJs.*

  private final case class JsImporter(map: js.Dictionary[String]) extends StringImporter {
    private val lookup = Importer.normalizedMap(map)

    override def read(path: String): String =
      lookup.getOrElse(path, sys.error(s"Could not read from the imports: $path"))
  }

  /** Version and build metadata of this copy of ohi LinkML: which version it is, which LinkML
    * metamodel it was built against, and what it is running on.
    *
    * Useful in bug reports, and for checking that the version you loaded is the one you meant to.
    *
    * @return
    *   A `BuildInfo` object, as described by https://linkml.ohi.dev/model/build-info
    */
  def buildInfo(): BuildInfo =
    js.JSON.parse(JsonUtil.yamlToJson(CurrentBuild.node()))

  /** Load and resolve a LinkML schema into a reusable [[SchemaView]] handle, starting from the
    * schema's YAML text.
    *
    * The main schema is parsed directly from `mainSchema`, so it has no path of its own. If one of
    * its imports (transitively) imports the main schema back by filename, that import cannot be
    * matched against the root and the main schema will be loaded a second time. Use
    * [[loadFromPath]] instead when the root schema takes part in an import cycle.
    *
    * See [[loadFromPath]] for the correct key format.
    *
    * @param mainSchema
    *   Main LinkML model in YAML format. It may import other models using LinkML `imports`, but all
    *   imports must be made available in the [[imports]].
    * @param imports
    *   JS dictionary (object) containing a mapping from filename to LinkML models (in YAML format)
    * @param inferMessages
    *   Whether to fill in each issue's human-readable `message` and `details`.
    * @param importMap
    *   Optional JS dictionary from an import to the location to load it from, which is a key of the
    *   [[imports]], such as `{"https://example.org/units/": "deps/units/"}`. Keys are full URIs,
    *   paths or CURIEs. CURIE imports and CURIE keys are expanded with the prefixes of the schema
    *   that contains the import before they are matched. A key that ends with `/`, `#` or, for a
    *   CURIE, `:` matches every import that starts with it.
    * @return
    *   The validation report, and a handle with the generators unless the schema had fatal
    *   problems.
    */
  def loadFromString(
      mainSchema: String,
      imports: js.Dictionary[String],
      inferMessages: Boolean = true,
      importMap: js.UndefOr[js.Dictionary[String]] = js.undefined,
  ): LoadResult =
    loadResult(
      withImportMap(imports, importMap)(SchemaView.loadSchemaViewFromString(mainSchema, _)),
      runId = None,
      inferMessages,
    )

  /** Load and resolve a LinkML schema into a reusable [[SchemaView]] handle, starting from a path
    * into the [[imports]].
    *
    * Unlike [[loadFromString]], the main schema is read through the imports by its own path, so it
    * is tracked from the start of import resolution. This makes it immune to cyclic imports
    * involving the root schema: an import that (transitively) references the root back by path
    * resolves to the already-loaded root instead of loading it again.
    *
    * Keys in the [[imports]] are import paths as seen from the root schema. The `.yaml` and `.yml`
    * extensions are optional and interchangeable, and each imported schema is loaded only once,
    * even when it is reached through different relative paths.
    *
    * @param path
    *   Path of the main LinkML model within the [[imports]] (e.g. `"model.yaml"`).
    * @param imports
    *   JS dictionary (object) containing a mapping from path to LinkML models (in YAML format),
    *   including the main schema itself under [[path]].
    * @param inferMessages
    *   Whether to fill in each issue's human-readable `message` and `details`.
    * @param importMap
    *   Optional JS dictionary from an import to the location to load it from, which is a key of the
    *   [[imports]], such as `{"https://example.org/units/": "deps/units/"}`. Keys are full URIs,
    *   paths or CURIEs. CURIE imports and CURIE keys are expanded with the prefixes of the schema
    *   that contains the import before they are matched. A key that ends with `/`, `#` or, for a
    *   CURIE, `:` matches every import that starts with it.
    * @return
    *   The validation report, and a handle with the generators unless the schema had fatal
    *   problems.
    */
  def loadFromPath(
      path: String,
      imports: js.Dictionary[String],
      inferMessages: Boolean = true,
      importMap: js.UndefOr[js.Dictionary[String]] = js.undefined,
  ): LoadResult =
    loadResult(
      withImportMap(imports, importMap)(SchemaView.loadSchemaViewFromUri(path, _)),
      runId = Some(path),
      inferMessages,
    )

  /** Load through the [[imports]], with the `importMap` applied to every import, or report an entry
    * of it that is not allowed.
    */
  private def withImportMap(
      imports: js.Dictionary[String],
      importMap: js.UndefOr[js.Dictionary[String]],
  )(
      load: Importer => Either[Seq[SchemaFatal], SchemaView],
  ): Either[Seq[SchemaFatal], SchemaView] =
    ImportMapImporter.fromEntries(
      importMap.fold(Map.empty[String, String])(_.toMap),
      JsImporter(imports),
    ) match {
      case Right(importer) => load(importer)
      case Left(issue) => new Left(Seq(issue))
    }

  /** Turn a load outcome into a [[LoadResult]]. A schema that loaded is linted straight away, so
    * that the report covers errors and warnings too - not just the fatals that blocked loading.
    */
  private def loadResult(
      loaded: Either[Seq[SchemaFatal], SchemaView],
      runId: Option[String],
      inferMessages: Boolean,
  ): LoadResult =
    loaded match {
      case Right(sv) =>
        val issues = SchemaValidator(using sv).lintProblems
        LoadResult(SchemaViewJs(sv), reportJson(issues, runId, inferMessages))
      case Left(problems) =>
        LoadResult(js.undefined, reportJson(problems, runId, inferMessages))
    }

  /** Serialize issues as a `SchemaValidationReport`, as a plain JS object. */
  private def reportJson(
      issues: Seq[SchemaIssue],
      runId: Option[String],
      inferMessages: Boolean,
  ): SchemaValidationReport = {
    val report = SchemaValidationReport(
      issues = if inferMessages then issues.map(_.infer()) else issues,
      validationRunId = runId,
    )
    js.JSON.parse(JsonUtil.yamlToJson(Codec.encoder.encode(report)))
  }

  /** Run a generator or importer. A problem with the input that the user can fix, a
    * [[SchemaConversionException]] or an [[RdfParseException]], is thrown as a JS `Error` with a
    * `SchemaConversionError` issue in its `issue` property, so callers can tell it from a bug.
    */
  private[js] def converting[A](body: => A): A =
    try body
    catch {
      case e @ (_: SchemaConversionException | _: RdfParseException) =>
        val report = reportJson(Seq(SchemaIssues.conversionError(e.getMessage)), None, true)
        val error = new js.Error(e.getMessage)
        error.asInstanceOf[js.Dynamic].issue =
          report.asInstanceOf[js.Dynamic].issues.asInstanceOf[js.Array[js.Any]](0)
        throw js.JavaScriptException(error)
    }

  // The importers are the functions defined in model/converter/all_importers.yaml. They are
  // deprecated: the loaders below and `serialize` replace them.

  def fromOwl(document: String, params: Params = js.undefined): js.Any =
    // There is no file system to read the mapped schemas from: they come in the options.
    imported(OwlImporter(schemas = JsImporter(js.Dictionary())), document, params)

  def fromOssie(document: String, params: Params = js.undefined): js.Any =
    imported(OssieImporter(), document, params)

  // The loaders: each imports like its importer, but loads the schema instead of writing it

  def loadFromOwl(document: String, params: Params = js.undefined): LoadResult =
    loadImported(OwlImporter(schemas = JsImporter(js.Dictionary())), document, params)

  def loadFromOssie(document: String, params: Params = js.undefined): LoadResult =
    loadImported(OssieImporter(), document, params)

  def loadFromNeo4jOntology(document: String, params: Params = js.undefined): LoadResult =
    loadImported(Neo4jOntologyImporter(), document, params)

  def loadFromShacl(document: String, params: Params = js.undefined): LoadResult =
    loadImported(ShaclImporter(), document, params)

  private def loadImported[O <: SchemaOutputOptions: LinkmlYamlDecoder](
      importer: SchemaImporter[O],
      document: String,
      params: Params,
  ): LoadResult = {
    params.foreach { p =>
      SchemaImporter.textOptions.find(p.hasOwnProperty(_)).foreach { key =>
        throw RuntimeException(
          s"Invalid options: loading takes no `$key` option: pass it to serialize",
        )
      }
    }
    val options = decode[O](params)
    val in =
      java.io.ByteArrayInputStream(document.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val result = converting(importer.importWithWarnings(in, options))
    val notImported = js.JSON.parse(
      JsonUtil.yamlToJson(LinkmlYamlCodec.derivedEncoder[NotImported].encode(result.notImported)),
    )
    val loaded =
      loadResult(importer.load(result.schema, options), runId = None, inferMessages = true)
    LoadResult(loaded.view, loaded.report, notImported)
  }

  private def imported[O <: SchemaOutputOptions: LinkmlYamlDecoder](
      importer: SchemaImporter[O],
      document: String,
      params: Params,
  ): js.Any = {
    val in =
      java.io.ByteArrayInputStream(document.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val result = converting(importer.importResult(in, decode[O](params)))
    js.JSON.parse(JsonUtil.yamlToJson(LinkmlYamlCodec.derivedEncoder[ImportResult].encode(result)))
  }

  /** Lint a loaded LinkML schema, finding problems that may cause issues when using the model. This
    * method returns a structured JSON that follows the validation-report.yaml model.
    *
    * @param schema
    *   A [[SchemaView]] handle created with [[loadFromString]] or [[loadFromPath]].
    * @param inferMessages
    *   Whether to fill in each issue's human-readable `message` and `details` from the model's
    *   `equals_expression`s. Turn it off to get only the structured fields.
    * @return
    *   A `SchemaValidationReport` as a plain JS object. `issues` is empty if the schema is clean.
    */
  def lint(schema: SchemaViewJs, inferMessages: Boolean = true): SchemaValidationReport =
    reportJson(SchemaValidator(using schema.underlying).lintProblems, None, inferMessages)
}
