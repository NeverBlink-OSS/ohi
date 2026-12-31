package eu.neverblink.linkml.cli

import java.util.Locale
import caseapp.*
import eu.neverblink.linkml.schemaview.SchemaView
import eu.neverblink.linkml.runtime.FastUtils.*

import java.io.OutputStream
import java.nio.file.{Files, Path}
import scala.annotation.unused
import scala.util.control.NonFatal

final case class GenerateOptions(
    @HelpMessage(
      "Destination file or directory. If not specified, output will be written to stdout.",
    )
    @ExtraName("o")
    to: Option[String] = None,
    @HelpMessage(BaseCommand.importMapHelp)
    importMap: Option[String] = None,
)
object GenerateOptions:
  given Parser[GenerateOptions] = Parser.derive
  given Help[GenerateOptions] = Help.derive

trait HasGenerateOptions:
  @Recurse
  val common: GenerateOptions

/** A `generate <name>` command. Concrete commands extend one of the two variants below depending on
  * how they produce output.
  */
sealed abstract class Generate[T <: HasGenerateOptions: {Parser, Help}] extends BaseCommand[T] {
  protected def generatorName: String

  override final def group = "generate"
  final override def names: List[List[String]] = List(
    List("generate", generatorName),
  )

  final override def run(options: T, remainingArgs: RemainingArgs): Unit =
    val inputs = remainingArgs.remaining
    if inputs.sizeIs > 1 then
      err(
        s"The $generatorName generator takes a single input file, but ${inputs.size} were given: " +
          s"${inputs.mkString(", ")}.\n" +
          "Generate one schema at a time, or point at a schema that `imports` the others.",
      )
    val sv = loadSchema(inputs.headOption, options.common.importMap)
    generate(options, inputs.head, sv)

  /** Generates from the schema of a `from` command. `args` are the words after `to <generator>`. */
  final def runChained(args: List[String], chained: From.Chained): Unit =
    parser.detailedParse(args) match {
      case Left(e) => error(e)
      case Right((options, rest)) =>
        if rest.all.nonEmpty then
          err(
            s"Unexpected arguments after `to $generatorName`: ${rest.all.mkString(", ")}. " +
              "The input file goes before `to`.",
          )
        if options.common.importMap.isDefined then err("--import-map can't be used after `from`.")
        generate(options, chained.input, chained.load())
    }

  private def generate(options: T, input: String, sv: SchemaView): Unit =
    val to = options.common.to
    // A schema that can't be generated, such as one with a URI that can't be written, prints
    // only the reason
    try
      this match {
        case g: ManyFilesGenerate[T @unchecked] =>
          val staleFiles = g
            .staleFile(options)
            .mapFast(stale => (dir: Path) => CliPath.filesIn(dir).filter(stale))
          writeManyFiles(to, g.generate(options)(using sv), staleFiles, Set.empty)
        case g: StreamGenerate[T @unchecked] =>
          writeToFileOrStdout(to, out => g.generate(options, out)(using sv))
        case g: SplitGenerate[T @unchecked] =>
          if (g.writesFiles(options))
            writeManyFiles(
              to,
              g.generateFiles(options)(using sv),
              Some(g.staleFiles(options, _)),
              g.writtenOnce(options),
            )
          else writeToFileOrStdout(to, out => g.generateSingle(options, out)(using sv))
      }
    catch { case NonFatal(e) => err(s"Cannot generate $generatorName from $input", e) }

  private def writeManyFiles(
      to: Option[String],
      files: Iterable[(String, String)],
      staleFiles: Option[Path => Iterable[Path]],
      writtenOnce: Set[String],
  ): Unit =
    if files.isEmpty then err("No files generated.")
    if to.isEmpty && staleFiles.isDefined then err("--clean needs a --to directory to clean.")
    to.foldFast {
      files.foreach((k, v) => {
        printLine(s"//\n// FILE $k\n//")
        printLine(v)
      })
    } { dir =>
      val path = CliPath.absolute(dir)
      CliPath.makeDirectories(path)
      staleFiles.foreach(stale => stale(path).foreach(Files.deleteIfExists))
      files.foreach { (k, v) =>
        val file = CliPath.inside(path, k)
        if !writtenOnce(k) || !Files.exists(file) then CliPath.write(file, v)
      }
    }
}

/** A generate command producing several named files, written into a destination directory.
  *
  * Most generators produce one document and use [[StreamGenerate]]. If a generator can do either it
  * should use [[SplitGenerate]].
  */
abstract class ManyFilesGenerate[T <: HasGenerateOptions: {Parser, Help}] extends Generate[T] {

  /** Returns pairs of (filename, content). */
  protected[cli] def generate(options: T)(using sv: SchemaView): Iterable[(String, String)]

  /** Which files in the destination directory were left by an earlier run, to delete before
    * writing.
    */
  protected[cli] def staleFile(options: T): Option[Path => Boolean] = None
}

/** A generate command that streams its single output straight to an [[OutputStream]], avoiding
  * building the whole document in memory.
  */
abstract class StreamGenerate[T <: HasGenerateOptions: {Parser, Help}] extends Generate[T] {

  /** Write the output to [[outStream]]. Must not close [[outStream]]. */
  protected[cli] def generate(options: T, out: OutputStream)(using sv: SchemaView): Unit
}

/** A generate command producing one self-contained document, or - when `--to` names a directory -
  * the same content spread over several files inside it.
  */
abstract class SplitGenerate[T <: HasGenerateOptions: {Parser, Help}] extends Generate[T] {

  /** The file extension in `--to` that implies that the user wants a single file on the output.
    * Anything else is assumed to be a directory.
    */
  protected def singleFileExtension: String

  /** Write the whole thing as one document. Must not close [[out]]. */
  protected[cli] def generateSingle(options: T, out: OutputStream)(using sv: SchemaView): Unit

  /** The same content as several files, keyed by path relative to the destination directory.
    */
  protected[cli] def generateFiles(options: T)(using sv: SchemaView): Iterable[(String, String)]

  /** The files in the destination directory [[dir]] that an earlier run wrote, to delete before the
    * files of [[options]] are written. None by default.
    */
  protected[cli] def staleFiles(options: T, dir: Path): Iterable[Path] = Nil

  /** The files of [[generateFiles]] that are meant to be changed by hand, so they are only written
    * when the destination directory doesn't have them yet. None by default.
    */
  protected[cli] def writtenOnce(@unused options: T): Set[String] = Set.empty

  /** Checks whether to write [[generateFiles]] into the `--to` directory. If not,
    * [[generateSingle]] is written to a file or stdout. By default, this is true if `--to` is set
    * and doesn't end in [[singleFileExtension]].
    */
  protected[cli] def writesFiles(options: T): Boolean = writesDirectory(options.common.to)

  /** Whether `--to` corresponds to a directory.
    */
  private[cli] final def writesDirectory(to: Option[String]): Boolean =
    to.exists(!_.toLowerCase(Locale.ROOT).endsWith(singleFileExtension))
}
