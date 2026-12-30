package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.rdf.io.StringSink
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks the HTML that [[Html]] writes for each method of [[DocWriter]]. `DocsHtmlSpec` compares
  * whole pages with the Markdown ones.
  */
class HtmlSpec extends AnyWordSpec, Matchers {

  private def html(write: Html => Unit): String = {
    val sink = new StringSink
    write(new Html(sink))
    sink.result
  }

  "Html" should {
    "give each heading an id from its text, and a repeated one a number" in {
      html { h =>
        h.startHeading(1)
        h.plain("Class: ")
        h.text("Person")
        h.endHeading()
        h.heading(2, "Slots")
        h.heading(2, "Slots")
      } shouldBe "<h1 id=\"class-person\">Class: Person</h1>\n" +
        "<h2 id=\"slots\">Slots</h2>\n<h2 id=\"slots-1\">Slots</h2>\n"
    }

    "give the headings of descriptions ids that the page's own headings don't have" in {
      html { h =>
        h.heading(2, "Examples")
        h.paragraph("# Examples\n\n## *Use* & reuse")
      } shouldBe "<h2 id=\"examples\">Examples</h2>\n<h3 id=\"examples-1\">Examples</h3>\n" +
        "<h4 id=\"use--reuse\"><em>Use</em> &amp; reuse</h4>\n"
    }

    "escape text from the schema" in {
      html(_.text("a<b>&\"\nc")) shouldBe "a&lt;b&gt;&amp;&quot; c"
    }

    "escape every kind of text, also in attributes" in {
      val bad = "\"><script>alert(1)</script>"
      val escaped = "&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;"
      html(_.plain(bad)) shouldBe escaped
      html(_.code(bad)) shouldBe s"<code>$escaped</code>"
      html(_.badge(bad)) shouldBe s"<em class=\"badge\">$escaped</em>"
      html(_.heading(2, bad)) shouldBe s"<h2 id=\"scriptalert1script\">$escaped</h2>\n"
      html(_.codeBlock("yaml", bad)) shouldBe
        s"<pre><code class=\"language-yaml\">$escaped\n</code></pre>\n"
      html(_.link(_.append("https://example.org/" + bad))(())) shouldBe
        s"<a href=\"https://example.org/$escaped\"" + Html.external + "></a>"
      html(_.note(bad, bad)) shouldBe
        s"<blockquote>\n<p><strong>$escaped:</strong> $escaped</p>\n</blockquote>\n"
      html { h =>
        h.item(bad, bad)
        h.endList()
      } shouldBe s"<ul>\n<li><strong>$escaped:</strong> $escaped</li>\n</ul>\n"
      html { h =>
        h.tableHeader(bad)
        h.startRow()
        h.text(bad)
        h.endRow()
        h.endTable()
      } shouldBe s"<table>\n<thead>\n<tr>\n<th>$escaped</th>\n</tr>\n</thead>\n<tbody>\n<tr>\n" +
        s"<td><span class=\"md-name\">$escaped</span></td>\n</tr>\n</tbody>\n</table>\n"
    }

    "nest lists by depth, and close them at the end" in {
      html { h =>
        h.startItem("URI", 0)
        h.code("ex:x")
        h.endItem()
        h.startNestedItem(1)
        h.plain("y")
        h.endItem()
        h.startNestedItem(0)
        h.plain("z")
        h.endItem()
        h.endList()
      } shouldBe "<ul>\n<li><strong>URI:</strong> <code>ex:x</code>\n<ul>\n<li>y</li>\n</ul>\n" +
        "</li>\n<li>z</li>\n</ul>\n"
    }

    "put the paragraphs of spaced items in <p>" in {
      html { h =>
        h.startSpacedItem()
        h.plain("a")
        h.itemParagraph()
        h.oneLine("The *first* paragraph.\n\nThe second.")
        h.endItem()
        h.startSpacedItem()
        h.plain("b")
        h.endItem()
        h.endList()
      } shouldBe "<ul>\n<li><p>a</p>\n<p>The <em>first</em> paragraph.</p></li>\n" +
        "<li><p>b</p></li>\n</ul>\n"
    }

    "mark the first cell of each row as a name, with word breaks" in {
      html { h =>
        h.tableHeader("Name", "Description")
        h.startRow()
        h.text("RegisteredShare")
        h.nextCell()
        h.allOnOneLine("A *share*.\n\nOf a fund.")
        h.endRow()
        h.endTable()
      } shouldBe "<table>\n<thead>\n<tr>\n<th>Name</th>\n<th>Description</th>\n</tr>\n</thead>\n" +
        "<tbody>\n<tr>\n<td><span class=\"md-name\">Registered<wbr>Share</span></td>\n" +
        "<td>A <em>share</em>.<br /><br />Of a fund.</td>\n</tr>\n</tbody>\n</table>\n"
    }

    "put word breaks between words only" in {
      Html.addWordBreaks("hasPart2Of") shouldBe "has<wbr>Part2<wbr>Of"
      Html.addWordBreaks("has_part_") shouldBe "has_<wbr>part_"
      Html.addWordBreaks("ABCShare") shouldBe "ABCShare"
    }

    "leave tags and character references unchanged when adding word breaks" in {
      Html.addWordBreaks("<a href=\"#aB\">fooBar</a> &amp;Copy &ApplyFunction;") shouldBe
        "<a href=\"#aB\">foo<wbr>Bar</a> &amp;Copy &ApplyFunction;"
    }

    "mark links to URLs with a scheme as external" in {
      html { h =>
        h.link(_.append("https://example.org/?a&b"))(h.text("site"))
        h.link(_.append("../slots/name.html"))(h.text("name"))
      } shouldBe "<a href=\"https://example.org/?a&amp;b\"" + Html.external + ">site</a>" +
        "<a href=\"../slots/name.html\">name</a>"
    }

    "write a note with its label in the first paragraph" in {
      html(_.note("Deprecated", "Use *other*.")) shouldBe
        "<blockquote>\n<p><strong>Deprecated:</strong> Use <em>other</em>.</p>\n</blockquote>\n"
    }

    "give a heading of punctuation alone an id that isn't empty" in {
      html(_.heading(2, "?!")) shouldBe "<h2 id=\"section\">?!</h2>\n"
    }

    "put the headings of schema Markdown under the ones of the page" in {
      html(_.paragraph("# Notes\n\nText.")) shouldBe "<h3 id=\"notes\">Notes</h3>\n<p>Text.</p>\n"
    }

    "write a badge with a class" in {
      html(_.badge("required")) shouldBe "<em class=\"badge\">required</em>"
    }

    "write only the first paragraph on one line" in {
      html(_.oneLine("First\r\nline.\r\n\r\nSecond.")) shouldBe "First\nline."
    }
  }
}
