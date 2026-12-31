package eu.neverblink.linkml.cli

import caseapp.*
import eu.neverblink.linkml.cli.options.{
  FromNeo4jOntologyCliOptions,
  FromOssieCliOptions,
  FromOwlCliOptions,
  FromShaclCliOptions,
}
import eu.neverblink.linkml.generator.{ImportWarnings, SchemaImporter}
import eu.neverblink.linkml.generator.importwarnings.Codec
import eu.neverblink.linkml.generator.neo4j.Neo4jOntologyImporter
import eu.neverblink.linkml.generator.ossie.OssieImporter
import eu.neverblink.linkml.generator.owl.OwlImporter
import eu.neverblink.linkml.generator.options.*
import eu.neverblink.linkml.generator.shacl.ShaclImporter
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.schemaview.SchemaView

import java.io.File
import java.nio.file.Files
import scala.util.control.NonFatal

final case class FromOptions(
    @HelpMessage(
      "Destination file. If not specified, output will be written to stdout.",
    )
    @ExtraName("o")
    to: Option[String] = None,
)
object FromOptions:
  given Parser[FromOptions] = Parser.derive
  given Help[FromOptions] = Help.derive

trait HasFromOptions:
  @Recurse
  val common: FromOptions
  val listNotImported: Boolean
  val importReport: Option[String]

/** A `from <format>` command: reads a document in some other format and returns the corresponding
  * LinkML schema. The opposite of `generate <name>`.
  */
abstract class From[T <: HasFromOptions: {Parser, Help}, O <: SchemaOutputOptions]
    extends BaseCommand[T] {
  protected def formatName: String

  protected def importer(options: T): SchemaImporter[O]

  protected def importerOptions(options: T): O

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
    // The whole document is imported before anything is written, so a document that can't be
    // imported prints only the reason, and leaves no empty file behind.
    val (importer, schema, opts) = importFile(options, input)
    writeToFileOrStdout(
      options.common.to,
      out => importer.writeSchema(schema, out, opts.format, opts.fullUris),
    )

  /** Parses `args`, the words after `from <format>`, as the first half of `from … to …`. None
    * unless they parse with exactly one input file.
    */
  final def chained(args: List[String]): Option[From.Chained] =
    parser.detailedParse(args) match {
      case Right((options, rest)) if rest.all.sizeIs == 1 =>
        val input = rest.all.head
        Some(From.Chained(input, () => load(options, input)))
      case _ => None
    }

  /** Imports and loads the schema, without writing it. */
  private def load(options: T, input: String): SchemaView = {
    val o = importerOptions(options)
    if options.common.to.isDefined || o.format != JsonOutputFormat.Yaml || o.fullUris then
      err(
        "--to, --format and --full-uris can't be used before `to`. Give --to after the generator.",
      )
    val (importer, schema, opts) = importFile(options, input)
    importer.load(schema, opts) match {
      case Right(sv) => sv
      case Left(problems) => err("Cannot load the imported schema: " + formatProblems(problems))
    }
  }

  private def importFile(options: T, input: String): (SchemaImporter[O], SchemaDefinition, O) = {
    val path = CliPath.absolute(input)
    if !Files.exists(path) then err(s"No such file: $input")
    val imp = importer(options)
    val opts = importerOptions(options)
    val in = Files.newInputStream(path)
    val result =
      try imp.importWithWarnings(in, opts)
      catch { case NonFatal(e) => err(s"Cannot import $input", e) }
      finally in.close()
    if options.listNotImported then
      ImportWarnings.lines(result.report).foreach(w =>
        printLine(s"Not imported: $w", toStderr = true),
      )
    options.importReport.foreach { file =>
      CliPath.write(CliPath.absolute(file), Codec.toJson(result.report) + "\n")
    }
    (imp, result.schema, opts)
  }
}

object From {

  /** The input file of a `from` command, and a function that imports and loads it. */
  final case class Chained(input: String, load: () => SchemaView)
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

object FromOssie extends From[FromOssieOptions, OssieImporterOptions] {
  override protected def formatName: String = "ossie"
  override protected def importer(options: FromOssieOptions) = OssieImporter()
  override protected def importerOptions(options: FromOssieOptions) = options.importer.toOptions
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

object FromNeo4jOntology extends From[FromNeo4jOntologyOptions, Neo4jOntologyImporterOptions] {
  override protected def formatName: String = "neo4j-ontology"
  override protected def importer(options: FromNeo4jOntologyOptions) = Neo4jOntologyImporter()
  override protected def importerOptions(options: FromNeo4jOntologyOptions) =
    options.importer.toOptions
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

object FromOwl extends From[FromOwlOptions, OwlImporterOptions] {
  override protected def formatName: String = "owl"

  // Relative imports are relative to where the schema is written.
  override protected def importer(options: FromOwlOptions) =
    OwlImporter(base =
      options.common.to.fold("")(to =>
        CliPath.parent(CliPath.absolute(to)).toString.replace(File.separatorChar, '/'),
      ),
    )

  override protected def importerOptions(options: FromOwlOptions) =
    try options.importer.toOptions
    catch { case e: IllegalArgumentException => err(e.getMessage) }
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

object FromShacl extends From[FromShaclOptions, ShaclImporterOptions] {
  override protected def formatName: String = "shacl"
  override protected def importer(options: FromShaclOptions) = ShaclImporter()
  override protected def importerOptions(options: FromShaclOptions) = options.importer.toOptions
}
