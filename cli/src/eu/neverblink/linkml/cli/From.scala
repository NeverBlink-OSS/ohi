package eu.neverblink.linkml.cli

import caseapp.*
import eu.neverblink.linkml.cli.options.{
  FromNeo4jOntologyCliOptions,
  FromOssieCliOptions,
  FromOwlCliOptions,
  FromShaclCliOptions,
}
import eu.neverblink.linkml.generator.ImportWarnings
import eu.neverblink.linkml.generator.importwarnings.{Codec, ImportReport}
import eu.neverblink.linkml.generator.neo4j.Neo4jOntologyImporter
import eu.neverblink.linkml.generator.ossie.OssieImporter
import eu.neverblink.linkml.generator.owl.OwlImporter
import eu.neverblink.linkml.generator.shacl.ShaclImporter

import java.io.{InputStream, OutputStream}
import scala.util.control.NonFatal

final case class FromOptions(
    @HelpMessage(
      "Destination file. If not specified, output will be written to stdout.",
    )
    to: Option[String] = None,
)
object FromOptions:
  given Parser[FromOptions] = Parser.derive
  given Help[FromOptions] = Help.derive

trait HasFromOptions:
  @Recurse
  val common: FromOptions

/** A `from <format>` command: reads a document in some other format and returns the corresponding
  * LinkML schema. The opposite of `generate <name>`.
  */
abstract class From[T <: HasFromOptions: {Parser, Help}] extends BaseCommand[T] {
  protected def formatName: String

  /** Read the document from `in`, and return what writes the LinkML schema. */
  protected def convert(options: T, in: InputStream): OutputStream => Unit

  /** List what could not be imported on stderr, one line for each kind, and write the report to
    * `importReport` as JSON, if they are given.
    */
  protected final def notImported(
      report: ImportReport,
      listNotImported: Boolean,
      importReport: Option[String],
  ): Unit = {
    if listNotImported then
      ImportWarnings.lines(report).foreach(w => printLine(s"Not imported: $w", toStderr = true))
    importReport.foreach { file =>
      os.write.over(os.Path(file, os.pwd), Codec.toJson(report) + "\n", createFolders = true)
    }
  }

  override final def group = "from"

  final override def names: List[List[String]] = List(
    List("from", formatName),
  )

  final override def run(options: T, remainingArgs: RemainingArgs): Unit =
    val inputs = remainingArgs.remaining
    if inputs.sizeIs > 1 then
      err(
        s"`from $formatName` takes a single input file, but ${inputs.size} were given: " +
          s"${inputs.mkString(", ")}.",
      )
    val input = inputs.headOption.getOrElse(err("Input file is required."))
    val path = os.Path(input, os.pwd)
    if !os.exists(path) then err(s"No such file: $input")
    // The whole document is imported before anything is written, so a document that can't be
    // imported prints only the reason, and leaves no empty file behind.
    val in = os.read.inputStream(path)
    val write =
      try convert(options, in)
      catch { case NonFatal(e) => err(s"Cannot import $input", e) }
      finally in.close()
    writeToFileOrStdout(options.common.to, write)
}

// Ossie

@HelpMessage("Convert an Apache Ossie ontology\nThe result is a LinkML schema.")
@ArgsName("<input-file>")
final case class FromOssieOptions(
    @Recurse
    common: FromOptions,
    @Recurse
    importer: FromOssieCliOptions = FromOssieCliOptions(),
    @HelpMessage("List what could not be imported, on stderr. Default: false")
    listNotImported: Boolean = false,
    @HelpMessage(
      "Write what could not be imported to this file, as an ImportReport " +
        "(model/import-warnings.yaml) in JSON, with one entry for each thing.",
    )
    importReport: Option[String] = None,
) extends HasFromOptions

object FromOssie extends From[FromOssieOptions] {
  override protected def formatName: String = "ossie"

  override protected def convert(
      options: FromOssieOptions,
      in: InputStream,
  ): OutputStream => Unit = {
    val importer = OssieImporter()
    val importerOptions = options.importer.toOptions
    val result = importer.importWithWarnings(in, importerOptions)
    notImported(result.report, options.listNotImported, options.importReport)
    out =>
      importer.writeSchema(result.schema, out, importerOptions.format, importerOptions.fullUris)
  }
}

// Neo4j ontology

@HelpMessage(
  "Convert a Neo4j ontology model\n" +
    "The input follows the Neo4j Ontology Graph Specification, as YAML or JSON. The result is a " +
    "LinkML schema.",
)
@ArgsName("<input-file>")
final case class FromNeo4jOntologyOptions(
    @Recurse
    common: FromOptions,
    @Recurse
    importer: FromNeo4jOntologyCliOptions = FromNeo4jOntologyCliOptions(),
    @HelpMessage("List what could not be imported, on stderr. Default: false")
    listNotImported: Boolean = false,
    @HelpMessage(
      "Write what could not be imported to this file, as an ImportReport " +
        "(model/import-warnings.yaml) in JSON, with one entry for each thing.",
    )
    importReport: Option[String] = None,
) extends HasFromOptions

object FromNeo4jOntology extends From[FromNeo4jOntologyOptions] {
  override protected def formatName: String = "neo4j-ontology"

  override protected def convert(
      options: FromNeo4jOntologyOptions,
      in: InputStream,
  ): OutputStream => Unit = {
    val importer = Neo4jOntologyImporter()
    val importerOptions = options.importer.toOptions
    val result = importer.importWithWarnings(in, importerOptions)
    notImported(result.report, options.listNotImported, options.importReport)
    out =>
      importer.writeSchema(result.schema, out, importerOptions.format, importerOptions.fullUris)
  }
}

// OWL

@HelpMessage(
  "Convert an OWL ontology or RDFS vocabulary\n" +
    "The result is a LinkML schema. The input is read as Turtle or N-Triples.",
)
@ArgsName("<input-file>")
final case class FromOwlOptions(
    @Recurse
    common: FromOptions,
    @Recurse
    importer: FromOwlCliOptions = FromOwlCliOptions(),
    @HelpMessage("List what could not be imported, on stderr. Default: false")
    listNotImported: Boolean = false,
    @HelpMessage(
      "Write what could not be imported to this file, as an ImportReport " +
        "(model/import-warnings.yaml) in JSON, with one entry for each thing.",
    )
    importReport: Option[String] = None,
) extends HasFromOptions

object FromOwl extends From[FromOwlOptions] {
  override protected def formatName: String = "owl"

  override protected def convert(
      options: FromOwlOptions,
      in: InputStream,
  ): OutputStream => Unit = {
    // Relative imports are relative to where the schema is written.
    val base = options.common.to.fold("")(to => (os.Path(to, os.pwd) / os.up).toString)
    val importer = OwlImporter(base = base)
    val importerOptions =
      try options.importer.toOptions
      catch { case e: IllegalArgumentException => err(e.getMessage) }
    val result = importer.importWithWarnings(in, importerOptions)
    notImported(result.report, options.listNotImported, options.importReport)
    out =>
      importer.writeSchema(result.schema, out, importerOptions.format, importerOptions.fullUris)
  }
}

// SHACL

@HelpMessage(
  "Convert SHACL shapes\n" +
    "The result is a LinkML schema. The input is read as Turtle or N-Triples.",
)
@ArgsName("<input-file>")
final case class FromShaclOptions(
    @Recurse
    common: FromOptions,
    @Recurse
    importer: FromShaclCliOptions = FromShaclCliOptions(),
    @HelpMessage("List what could not be imported, on stderr. Default: false")
    listNotImported: Boolean = false,
    @HelpMessage(
      "Write what could not be imported to this file, as an ImportReport " +
        "(model/import-warnings.yaml) in JSON, with one entry for each thing.",
    )
    importReport: Option[String] = None,
) extends HasFromOptions

object FromShacl extends From[FromShaclOptions] {
  override protected def formatName: String = "shacl"

  override protected def convert(
      options: FromShaclOptions,
      in: InputStream,
  ): OutputStream => Unit = {
    val importer = ShaclImporter()
    val importerOptions = options.importer.toOptions
    val result = importer.importWithWarnings(in, importerOptions)
    notImported(result.report, options.listNotImported, options.importReport)
    out =>
      importer.writeSchema(result.schema, out, importerOptions.format, importerOptions.fullUris)
  }
}
