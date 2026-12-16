package eu.neverblink.linkml.generator.okf

import eu.neverblink.linkml.generator.options.OkfGeneratorOptions
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, TestEnvironment}
import io.circe.parser.parse
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks the generated OKF bundles with the okf CLI (https://github.com/W4G1/okf): `okf validate`
  * for conformance to OKF v0.3, and `okf lint` for its hygiene rules.
  *
  * Requires the CLI of the `generator.jvm.test.okfCli` mill task, which Mill passes in
  * `LINKML_OKF_CLI`. Without it the tests cancel, unless `CI` is set, in which case they fail.
  */
class OkfLintSpec extends AnyWordSpec, Matchers {
  import OkfLintSpec.*

  private val okf: Option[os.Path] =
    Option(System.getenv("LINKML_OKF_CLI"))
      .filter(_.nonEmpty)
      .map(os.Path(_, os.pwd))
      .filter(os.isFile)

  private def requireOkf(): os.Path = okf.getOrElse(
    TestEnvironment.missing(
      "The okf CLI is not installed. Run the tests with Mill, which installs it (needs cargo on " +
        "the PATH) and sets LINKML_OKF_CLI",
    ),
  )

  /** What okf may report, by message. The rest fails the test. */
  private val allowed: Seq[(message: String, reason: String)] = Seq(
    (
      message = "missing recommended frontmatter field `description`",
      reason = "An element without a description has none",
    ),
    (message = "[L10] self-link", reason = "A class can have a slot whose range is the class"),
    (message = "[L11] no `verified` events", reason = "A generator doesn't verify its output"),
  )

  /** Messages that okf may also report for one model, by model. */
  private val allowedForModel: Map[String, Seq[String]] = Map(
    // The description of the schema links to `Person.md`, which isn't a file of the bundle
    "kitchenSink" -> Seq("index.md is out of sync with its directory"),
  )

  private lazy val schemas: Seq[(String, SchemaView)] =
    ModelCatalogue.all.map(entry => (entry.name, entry.model)) :+
      ("metamodel", SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta")))

  /** The bundle of [[sv]] in a new folder: the output itself, or the output in `ontology/`, next to
    * the `index.md` of the larger bundle.
    */
  private def writeBundle(name: String, sv: SchemaView, bundleRoot: Boolean): os.Path = {
    val root = os.temp.dir(prefix = s"linkml-okf-$name")
    val out = if (bundleRoot) root else root / "ontology"
    if (!bundleRoot)
      os.write(
        root / "index.md",
        """---
          |okf_version: "0.3"
          |title: "Knowledge"
          |description: "A bundle with the schema in ontology/."
          |---
          |
          |# Knowledge
          |
          |- [Ontology](ontology/index.md) - The schema
          |""".stripMargin,
      )
    OkfGenerator(using sv).generateFiles(OkfGeneratorOptions(bundleRoot = bundleRoot)).foreach {
      file => os.write(out / os.RelPath(file.path), file.content, createFolders = true)
    }
    root
  }

  "OkfGenerator" should {
    for {
      (name, sv) <- schemas
      bundleRoot <- Seq(true, false)
    } {
      val kind = if (bundleRoot) "a bundle" else "a folder of a larger bundle"
      s"generate $kind that okf validates and lints without findings for '$name'" in {
        val cli = requireOkf()
        val root = writeBundle(name, sv, bundleRoot)
        val ok = allowed.map(_.message) ++ allowedForModel.getOrElse(name, Nil)
        val findings = Seq("validate", "lint").flatMap { command =>
          diagnostics(cli, command, root).filterNot(d => ok.exists(d.message.startsWith))
        }
        withClue(findings.map(_.toString).mkString("\n", "\n", "\n")) {
          findings shouldBe empty
        }
      }
    }
  }
}

object OkfLintSpec {

  /** One finding of okf. */
  final case class Diagnostic(command: String, severity: String, path: String, message: String) {
    override def toString: String = s"okf $command: [$severity] $path: $message"
  }

  /** The findings of `okf <command>` on the bundle at [[root]], at every severity. */
  def diagnostics(cli: os.Path, command: String, root: os.Path): Seq[Diagnostic] = {
    val result =
      os.call((cli, command, root, "--json"), check = false, stderr = os.Pipe)
    val json = parse(result.out.text()).fold(
      e =>
        throw RuntimeException(
          s"okf $command exited with ${result.exitCode}, without JSON: $e\n${result.err.text()}",
        ),
      identity,
    )
    json.hcursor.downField("diagnostics").values.toSeq.flatten.map { d =>
      val c = d.hcursor
      def field(key: String) = c.downField(key).as[String].getOrElse("")
      Diagnostic(
        command,
        field("severity"),
        field("path").stripPrefix(root.toString + "/"),
        field("message"),
      )
    }
  }
}
