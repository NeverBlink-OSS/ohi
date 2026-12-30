package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.tests.TestEnvironment
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.util.Try

/** Runs the examples of the CommonMark spec, and the table and bare-URL examples of the GFM spec,
  * against [[MarkdownHtml]]. Mill fetches both specs and passes their paths in
  * `LINKML_COMMONMARK_SPEC` and `LINKML_GFM_SPEC`.
  *
  * Runs only the sections about syntax that MarkdownHtml supports. Known failures are in a list.
  * The test fails when an example that is not in the list fails, and when an example in the list
  * passes. The output shows how many examples pass in each section.
  *
  * Also checks that input that makes Markdown parsers slow takes less than 10 seconds. The input is
  * based on cmark's pathological tests.
  */
class CommonMarkSpecSpec extends AnyWordSpec, Matchers {
  import CommonMarkSpecSpec.*

  "MarkdownHtml" should {
    "pass the CommonMark examples of the sections it supports" in {
      val examples =
        load("LINKML_COMMONMARK_SPEC").filter(e => e.extension.isEmpty && !leftOut(e.section))
      check(examples, knownFailures)
    }

    "pass the table and bare-URL examples of GFM" in {
      val examples = load("LINKML_GFM_SPEC").filter(e => gfmExtensions(e.extension))
      check(examples, knownGfmFailures)
    }

    pathological.foreach { (name, input) =>
      s"take less than 10 seconds for $name" in {
        val future = Future(MarkdownHtml.blocks(input))(using ExecutionContext.global)
        Await.ready(future, 10.seconds)
        future.value.get.get
      }
    }
  }

  /** Reads the examples of the spec whose path is in the environment variable [[variable]]. */
  private def load(variable: String): Seq[Example] =
    Option(System.getenv(variable)).map(Path.of(_)).filter(Files.isRegularFile(_)) match {
      case Some(path) => parse(Files.readString(path))
      case None =>
        TestEnvironment.missing(
          s"$variable is not set to a spec file. Run the test with ./mill, which fetches it.",
        )
    }

  private def check(examples: Seq[Example], known: Set[Int]): Unit = {
    val failing = examples.filterNot { e =>
      Try(MarkdownHtml.blocks(e.markdown)).toOption.contains(e.html)
    }.map(_.number).toSet
    examples.groupBy(_.section).toSeq.sortBy(_._2.head.number).foreach { (section, inSection) =>
      info(s"$section: ${inSection.count(e => !failing(e.number))} of ${inSection.size} pass")
    }
    val tested = examples.map(_.number).toSet
    // The Markdown, the expected HTML and the actual HTML of each new failure
    val details = examples.filter(e => failing(e.number) && !known(e.number)).map { e =>
      val actual = Try(MarkdownHtml.blocks(e.markdown)).fold(_.toString, identity)
      s"\n#${e.number} (${e.section})\n--- Markdown\n${e.markdown}--- expected\n${e.html}" +
        s"--- actual\n$actual"
    }.mkString
    withClue(s"Examples that fail and are not in the list of known failures:$details\n") {
      (failing -- known).toSeq.sorted shouldBe empty
    }
    withClue("Known failures that pass now, remove them from the list: ") {
      (known.intersect(tested) -- failing).toSeq.sorted shouldBe empty
    }
  }
}

object CommonMarkSpecSpec {

  /** One example of a spec.
    *
    * @param number
    *   Its number in the spec, counting from 1
    * @param section
    *   The heading it is under
    * @param extension
    *   The GFM extension it is for, such as `table`, or empty for CommonMark
    */
  final case class Example(
      number: Int,
      section: String,
      extension: String,
      markdown: String,
      html: String,
  )

  /** The sections of the CommonMark spec that the test skips. */
  val leftOut: Set[String] = Set("HTML blocks", "Link reference definitions", "Images", "Raw HTML")

  val gfmExtensions: Set[String] = Set("table", "autolink")

  /** The numbers of the CommonMark examples that MarkdownHtml fails, grouped by the reason. Most
    * use syntax that it leaves out on purpose.
    */
  val knownFailures: Set[Int] = Set(
    // Raw HTML, which is escaped
    21, 31, 308, 309, 344, 475, 476, 477, 491, 494, 524, 536, 642, 643,
    // Link reference definitions, which stay text
    23, 33, 317, 527, 528, 529, 530, 531, 532, 533, 534, 535, 537, 538, 539, 540, 541, 542, 543,
    544, 545, 549, 550, 553, 554, 555, 556, 557, 558, 559, 560, 561, 562, 563, 564, 565, 566, 567,
    568, 569, 570, 571,
    // Images, which become links
    517, 520,
    // Named character references that MarkdownHtml doesn't decode. In text they go to the browser
    // unchanged. The browser shows the names that HTML doesn't define as text.
    25, 28, 30, 32, 34, 503,
    // Autolinks with schemes other than http, https and mailto, which stay text
    596, 598, 599, 601,
    // Bare URLs and email addresses, which GFM links and CommonMark doesn't
    606, 608, 611, 612,
    // A tab after `>`, where one column of the tab is the space after `>`
    6,
    // A lazy continuation line in a block quote that looks like a setext underline
    93,
  )

  /** The numbers of the GFM examples that MarkdownHtml fails, grouped by the reason. */
  val knownGfmFailures: Set[Int] = Set(
    // A named character reference after a bare URL, which goes to the browser unchanged
    626,
    // A bare `ftp://` URL, which stays text
    628,
  )

  /** Makes the links of an example relative to the page, such as `[link](/uri)` to `[link](uri)`.
    * Most examples have links that start with a slash, which MarkdownHtml writes as text.
    */
  private def withRelativeLinks(example: Example): Example = {
    // The HTML has links in Markdown syntax too, where they show as text
    def relative(text: String): String = text.replaceAll("(\\]\\(\\s*<?)/", "$1")
    example.copy(
      markdown = relative(example.markdown),
      html = relative(example.html).replace("href=\"/", "href=\""),
    )
  }

  private val fence = "`" * 32

  /** Parses the examples of a spec in the format of `spec.txt`. An example starts after a line of
    * 32 backticks and ` example`, and ends at a line of 32 backticks. It has the Markdown, a line
    * with `.`, then the HTML. `→` is a tab.
    */
  def parse(spec: String): Seq[Example] = {
    val examples = Seq.newBuilder[Example]
    val lines = spec.split("\n", -1)
    var section = ""
    var number = 0
    var i = 0
    while (i < lines.length) {
      val line = lines(i)
      if (line.startsWith(fence + " example")) {
        val extension = line.substring(fence.length + " example".length).trim
        val markdown = new StringBuilder
        i += 1
        while (lines(i).trim != ".") {
          markdown.append(lines(i)).append('\n')
          i += 1
        }
        val html = new StringBuilder
        i += 1
        while (lines(i).trim != fence) {
          html.append(lines(i)).append('\n')
          i += 1
        }
        number += 1
        examples += withRelativeLinks(
          Example(
            number,
            section,
            extension,
            markdown.toString.replace('→', '\t'),
            html.toString.replace('→', '\t'),
          ),
        )
      } else if (line.matches("#{1,6} .*")) section = line.dropWhile(_ == '#').trim
      i += 1
    }
    examples.result()
  }

  /** Input that makes some Markdown parsers take quadratic time or worse, based on
    * `test/pathological_tests.py` of cmark. The last two test code that is specific to
    * MarkdownHtml. Each link marks the `[` below it inactive, and each closing tag searches for its
    * opening tag.
    */
  val pathological: Seq[(String, String)] = Seq(
    "nested strong and emphasis" -> ("*a **a " * 30000 + "b" + " a** a*" * 30000),
    "emphasis closers without openers" -> "a_ " * 60000,
    "emphasis openers without closers" -> "_a " * 60000,
    "mismatched openers and closers" -> "*a_ " * 50000,
    "runs whose lengths add up to multiples of 3" -> ("a**b" + "c* " * 50000),
    "link openers and emphasis closers" -> "[ a_" * 50000,
    "link closers without openers" -> "a]" * 60000,
    "link openers without closers" -> "[a" * 60000,
    "nested brackets" -> ("[" * 50000 + "a" + "]" * 50000),
    "brackets and parentheses" -> "[ (](" * 80000,
    "unclosed links in angle brackets" -> "[a](<b" * 30000,
    "unclosed links" -> "[a](b" * 30000,
    "nested parentheses in a link" -> ("[a](" + "(" * 50000 + ")" * 50000 + ")"),
    "nested block quotes" -> ("> " * 50000 + "a"),
    "nested lists" -> (0 until 1000).map(i => "  " * i + "* a\n").mkString,
    "backtick runs of every length" -> (1 until 5000).map(i => "e" + "`" * i).mkString,
    "unclosed autolinks" -> "<http:" * 50000,
    "character references" -> "&#" * 50000,
    "bare URLs without spaces" -> "www.a.b" * 50000,
    "bare URLs with parentheses" -> ("http://a.b/" + ")" * 50000),
    "table with many rows" -> ("| a | b |\n| - | - |\n" + "| c | d |\n" * 50000),
    "links under unclosed brackets" -> ("[" * 100000 + "[a](b)" * 50000),
    "open tags and closing tags of none of them" -> ("<b>" * 50000 + "</i>" * 50000),
  )
}
