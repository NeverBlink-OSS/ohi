package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{
  DocsFormat,
  DocsGeneratorOptions,
  DocsLinkStyle,
  DocsSlotLayout,
  PruningMode,
}
import eu.neverblink.linkml.generator.util.GeneratedHeader
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.collection.mutable
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}

/** Checks that the pages of [[HtmlDocsGenerator]] show the same text as the pages of
  * [[DocsGenerator]] rendered by [[MarkdownHtml]], for the schemas of the model catalogue and the
  * metamodel. Also checks that the HTML pages link only to pages that exist.
  *
  * Runs only on the JVM, like `DocsMarkdownSpec`, because it writes many pages.
  */
class DocsHtmlSpec extends AnyWordSpec, Matchers {
  import DocsHtmlSpec.*

  private lazy val schemas: Seq[(String, SchemaView)] =
    ModelCatalogue.all.map(entry => (entry.name, entry.model)) :+
      ("metamodel", SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta")))

  private val modes = Seq(PruningMode.Skip, PruningMode.Schema)

  "the HTML documentation" should {
    "have the pages of the Markdown documentation, with the same text" in {
      for (name, sv) <- schemas; mode <- modes do {
        given SchemaView = sv
        val options = DocsGeneratorOptions(pruningMode = mode)
        val markdown = DocsGenerator().generateFiles(options).map(f => (f.path, f.content)).toMap
        val html = HtmlDocsGenerator().generateFiles(options).map(f => (f.path, f.content)).toMap
        withClue(s"$name, $mode: ") {
          html.keySet shouldBe markdown.keySet.map(_.stripSuffix(".md") + ".html")
          markdown.foreach { (path, content) =>
            val rendered = MarkdownHtml.blocks(content.stripPrefix(GeneratedHeader.html))
            withClue(s"$path: ") {
              visibleText(html(path.stripSuffix(".md") + ".html")) shouldBe visibleText(rendered)
            }
          }
        }
      }
    }

    "link only to pages that exist, with both link styles" in {
      for (name, sv) <- schemas; style <- Seq(DocsLinkStyle.File, DocsLinkStyle.Folder) do {
        given SchemaView = sv
        val pages = HtmlDocsGenerator().generateFiles(DocsGeneratorOptions(linkStyle = style))
        val paths = pages.map(_.path).toSet
        pages.foreach { page =>
          localLinks(page.content).foreach { href =>
            withClue(s"$name, $style, ${page.path}, $href: ") {
              paths should contain(resolve(page.path, href, style))
            }
          }
        }
      }
    }

    // The text comparison above passes even when a list is left open before a heading
    "close every tag, and put no heading where it can't be, in every slot layout" in {
      val layouts = Seq(DocsSlotLayout.List, DocsSlotLayout.Grouped, DocsSlotLayout.Table)
      for (name, sv) <- schemas; layout <- layouts do {
        given SchemaView = sv
        val options = DocsGeneratorOptions(pruningMode = PruningMode.Skip, slotLayout = layout)
        HtmlDocsGenerator().generateFiles(options).foreach { page =>
          withClue(s"$name, $layout, ${page.path}: ")(tagProblems(page.content) shouldBe empty)
        }
      }
    }

    "return a page's title separately from its content, and the sidebar" in {
      given SchemaView = ModelCatalogue.inheritance.model
      val generator = HtmlDocsGenerator()
      val files = generator.generateFiles(DocsGeneratorOptions()).map(_.toTuple).toMap
      val page = generator.page("classes/child_class.html").get
      page.title shouldBe "Class: ChildClass"
      page.html should not include "<h1"
      // The file has the generated header and the title heading before the same content
      files("classes/child_class.html") should endWith(page.html)
      generator.page("index.html").get.html should not include "<h1"
      generator.page("classes/child_class.md") shouldBe None
      val nav = generator.nav()
      nav.head.label shouldBe "Classes"
      nav.head.pages.map(_.label) should contain("ChildClass")
      nav.flatMap(_.pages).map(_.file).toSet shouldBe files.keySet - "index.html"
    }

    "write one page alone, and no page for a path it doesn't have" in {
      given SchemaView = ModelCatalogue.inheritance.model
      val all = HtmlDocsGenerator().generateFiles(DocsGeneratorOptions()).map(_.toTuple).toMap
      val one = HtmlDocsGenerator().generateFiles(
        DocsGeneratorOptions(onlyFile = Some("classes/child_class.html")),
      )
      one.map(_.toTuple) shouldBe Seq("classes/child_class.html" -> all("classes/child_class.html"))
      HtmlDocsGenerator().generateFiles(
        DocsGeneratorOptions(onlyFile = Some("classes/child_class.md")),
      ) shouldBe empty
    }

    "write the same pages with format html, and no single file" in {
      given SchemaView = ModelCatalogue.inheritance.model
      val html = DocsGeneratorOptions(format = DocsFormat.Html)
      val expected = HtmlDocsGenerator().generateFiles(DocsGeneratorOptions())
      DocsGenerator().generateFiles(html) shouldBe expected
      DocsGenerator().generateFiles(html.copy(singleFile = true)) shouldBe expected
      an[IllegalArgumentException] should be thrownBy DocsGenerator().serialize(html)
      an[IllegalArgumentException] should be thrownBy HtmlDocsGenerator().serialize()
    }

    "write the same pages when threads share the generator" in {
      given SchemaView = schemas.find(_._1 == "metamodel").get._2
      given ExecutionContext = ExecutionContext.global
      val expected = HtmlDocsGenerator().generateFiles(DocsGeneratorOptions()).map(_.toTuple).toMap
      val generator = HtmlDocsGenerator()
      val written = Future.traverse(expected.keys.toSeq) { path =>
        Future {
          val page = generator.generateFiles(DocsGeneratorOptions(onlyFile = Some(path))).head
          (page.path, page.content)
        }
      }
      Await.result(written, 5.minutes).toMap shouldBe expected
    }
  }
}

object DocsHtmlSpec {

  private val Tag = "<[^>]*>".r

  private val Href = "href=\"([^\"]*)\"".r

  /** An opening or closing tag, with its name and attributes. Comments don't match. */
  private val TagParts = "<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>".r

  private val VoidTags = Set("br", "wbr", "hr", "img")

  /** Tags that a heading can't be in */
  private val InlineTags =
    Set("p", "td", "th", "a", "strong", "em", "code", "span", "h1", "h2", "h3", "h4", "h5", "h6")

  /** Returns the problems with the tags of [[html]]:
    *   - a closing tag that doesn't close the innermost open one,
    *   - tags left open at the end,
    *   - a heading in a paragraph, a table cell, inline text or another heading,
    *   - an `<h1>` or `<h2>` inside another element. Only the generator writes these levels, always
    *     at the top level. Headings from descriptions start at `<h3>`, and can be in a list item or
    *     a block quote.
    */
  def tagProblems(html: String): Seq[String] = {
    val problems = Seq.newBuilder[String]
    val open = mutable.ArrayBuffer.empty[String]
    TagParts.findAllMatchIn(html).foreach { m =>
      val name = m.group(2).toLowerCase(java.util.Locale.ROOT)
      val attributes = m.group(3)
      if (!VoidTags(name) && !attributes.endsWith("/")) {
        if (m.group(1) == "/") {
          if (open.lastOption.contains(name)) open.dropRightInPlace(1)
          else problems += s"</$name> closes <${open.lastOption.getOrElse("nothing")}>"
        } else {
          if (
            name.matches("h[1-6]") &&
            (open.exists(InlineTags) || ((name == "h1" || name == "h2") && open.nonEmpty))
          ) problems += s"<$name> is inside <${open.mkString("> <")}>"
          open += name
        }
      }
    }
    if (open.nonEmpty) problems += s"<${open.mkString("> <")}> left open"
    problems.result()
  }

  /** Returns the text that [[html]] shows, with each run of whitespace as one space. Tags count as
    * spaces, except `<wbr>`. The zero-width spaces that [[Markdown]] adds to schema text are left
    * out.
    */
  def visibleText(html: String): String =
    Tag.replaceAllIn(html.replace("<wbr>", ""), " ")
      .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
      .replace("​", "")
      .split("[\\s\u2028\u2029]+").filter(_.nonEmpty).mkString(" ")

  /** Returns the targets of the links in [[html]] that lead to other pages. URLs with a scheme and
    * links to a section are left out.
    */
  def localLinks(html: String): Seq[String] =
    Href.findAllMatchIn(html).map(_.group(1)).filterNot(h => h.contains(":") || h.startsWith("#"))
      .toSeq

  /** Returns the path of the page that [[href]] on the page [[from]] leads to, such as
    * `classes/person.html`.
    */
  def resolve(from: String, href: String, style: DocsLinkStyle): String = {
    // With folders, each page but the index is a folder of its own
    val base =
      if (style == DocsLinkStyle.Folder && from != "index.html") from.stripSuffix(".html") + "/"
      else from
    val resolved = java.net.URI.create("https://docs.invalid/" + base).resolve(href).getPath
      .stripPrefix("/")
    if (style == DocsLinkStyle.Folder && resolved.endsWith("/"))
      resolved.stripSuffix("/") + ".html"
    else resolved
  }
}
