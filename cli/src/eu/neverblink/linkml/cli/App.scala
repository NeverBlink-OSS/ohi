package eu.neverblink.linkml.cli

import caseapp.*
import caseapp.core.commandparser.RuntimeCommandParser

import java.io.PrintStream

/** The entry point of `linkml-scala`, which is deprecated. `ohi linkml` runs the same commands.
  */
object Main {
  def main(args: Array[String]): Unit = {
    System.err.println(deprecation(args.toSeq))
    App().main(args)
  }

  /** The warning printed before every command, with the `ohi` command to run instead. */
  private[cli] def deprecation(args: Seq[String]): String = {
    val instead = args match {
      case Seq() | Seq("--help" | "-h" | "-help" | "--usage") => Seq("ohi", "linkml")
      case ("version" | "v" | "--version") +: rest => "ohi" +: "version" +: rest
      case "generate" +: rest => Seq("ohi", "linkml", "to") ++ rest
      case _ => Seq("ohi", "linkml") ++ args
    }
    "linkml-scala is deprecated and will be removed in 0.20. Run this instead:\n" +
      s"  ${instead.map(quote).mkString(" ")}\n" +
      "Install ohi: https://ohi.dev/docs/getting-started/install/"
  }

  /** `arg` as typed in a shell, quoted if it needs to be. */
  private def quote(arg: String): String =
    if arg.nonEmpty && arg.forall(c => c.isLetterOrDigit || "-_./:=@%+,".contains(c)) then arg
    else "'" + arg.replace("'", "'\\''") + "'"
}

class App protected[cli] (
    testMode: Boolean,
    outStream: PrintStream,
    errStream: PrintStream,
) extends CommandsEntryPoint {

  // Default constructor for the CLI entrypoint.
  def this() = this(
    testMode = false,
    outStream = System.out,
    errStream = System.err,
  )

  override def progName: String = "linkml-scala"

  override def commands: Seq[Command[?]] = Seq(
    Validate,
    Shacl,
    FromShacl,
    JsonSchema,
    Scala,
    Rdfs,
    JsonLdContext,
    LinkMl,
    Frictionless,
    GraphQl,
    TypeScript,
    Pydantic,
    Java,
    Kotlin,
    CSharp,
    Rust,
    ErDiagram,
    Docs,
    Okf,
    Translation,
    Stats,
    Ossie,
    FromOssie,
    Neo4jOntology,
    FromNeo4jOntology,
    Owl,
    FromOwl,
    Version,
  )

  /** Flags that are not a command, but must still be treated as success. */
  protected val helpFlags = Set("--help", "-h", "-help", "--usage")

  override def printLine(line: String, toStderr: Boolean): Unit =
    if toStderr then errStream.println(line) else outStream.println(line)

  override def exit(code: Int): Nothing =
    if testMode then throw ExitException(code) else super.exit(code)

  protected def err(message: String): Nothing =
    printLine(message, toStderr = true)
    exit(1)

  /** case-app answers an unrecognized command by printing the usage and exiting 0, so a typo like
    * `linkml-scala valdate model.yaml` looks like success. Report it as an error instead.
    */
  override def main(args: Array[String]): Unit =
    if args.nonEmpty && !helpFlags.contains(args.head) &&
      RuntimeCommandParser.parse(commands, args.toList).isEmpty
    then
      printLine(s"Unknown command: ${unrecognizedName(args)}", toStderr = true)
      printLine(s"Run '$progName --help' to see the available commands.", toStderr = true)
      exit(1)
    else super.main(args)

  /** The part of args the user meant as a command name: the leading non-option arguments, cut off
    * after the first one that no command name continues. So `genrate json-schema model.yaml`
    * reports `genrate`, while `generate grahpql model.yaml` reports `generate grahpql`.
    */
  private def unrecognizedName(args: Array[String]): String =
    val names = commands.flatMap(_.names)
    val words = args.toSeq.takeWhile(!_.startsWith("-"))
    val known = words.inits.find(prefix => names.exists(_.startsWith(prefix))).getOrElse(Seq.empty)
    (if words.isEmpty then args.toSeq else words).take(known.size + 1).mkString(" ")
}
