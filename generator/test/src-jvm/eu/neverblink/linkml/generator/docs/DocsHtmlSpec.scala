package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{
  DocsFormat,
  DocsGeneratorOptions,
  DocsLinkStyle,
  PruningMode,
}
import eu.neverblink.linkml.generator.util.GeneratedHeader
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}

/** Compares the pages of [[HtmlDocsGenerator]] with those of [[DocsGenerator]] rendered by
  * [[MarkdownHtml]], for the schemas of the model catalogue and the metamodel: the same pages, with
  * the same text. Also checks that the HTML pages link only to pages that exist.
  *
  * JVM-only, like `DocsMarkdownSpec`, as it writes many pages.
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

    "give a page's title apart from its content, and the sidebar" in {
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

  /** The text that [[html]] shows, with each run of whitespace as one space. Tags count as spaces,
    * except `<wbr>`. The zero-width spaces that [[Markdown]] adds to schema text are left out.
    */
  def visibleText(html: String): String =
    Tag.replaceAllIn(html.replace("<wbr>", ""), " ")
      .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
      .replace("​", "")
      .split("\\s+").filter(_.nonEmpty).mkString(" ")

  /** The targets of the links in [[html]] to other pages, not to a URL with a scheme or a section.
    */
  def localLinks(html: String): Seq[String] =
    Href.findAllMatchIn(html).map(_.group(1)).filterNot(h => h.contains(":") || h.startsWith("#"))
      .toSeq

  /** The path of the page that [[href]] on the page [[from]] leads to, such as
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
