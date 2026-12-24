package eu.neverblink.linkml.generator.docs

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks what [[MarkdownHtml]] does on purpose differently from CommonMark: what it keeps out of
  * the page for safety, and its limits. `CommonMarkSpecSpec` checks the rest against the spec, on
  * the JVM.
  */
class MarkdownHtmlSpec extends AnyWordSpec, Matchers {
  import MarkdownHtml.{blocks, inlines}

  "MarkdownHtml" should {
    "keep a link with a safe URL" in {
      blocks("[spec](https://example.org/x)") shouldBe
        "<p><a href=\"https://example.org/x\">spec</a></p>\n"
    }

    "leave a link with an unsafe scheme as text" in {
      blocks("[x](javascript:alert(1))") shouldBe "<p>[x](javascript:alert(1))</p>\n"
    }

    "find an unsafe scheme behind a character reference" in {
      blocks("[x](&#106;avascript:alert(1))") shouldBe "<p>[x](javascript:alert(1))</p>\n"
    }

    "keep autolinks with a safe scheme only" in {
      blocks("<https://example.org> <javascript:alert(1)>") shouldBe
        "<p><a href=\"https://example.org\">https://example.org</a> " +
        "&lt;javascript:alert(1)&gt;</p>\n"
    }

    "escape tags other than plain formatting" in {
      blocks("<script>alert(1)</script>") shouldBe
        "<p>&lt;script&gt;alert(1)&lt;/script&gt;</p>\n"
      blocks("<b onclick=\"x\">bold</b>") shouldBe
        "<p>&lt;b onclick=&quot;x&quot;&gt;bold&lt;/b&gt;</p>\n"
    }

    "keep plain formatting tags, and close the ones left open" in {
      blocks("H<sub>2</sub>O and <b>bold") shouldBe "<p>H<sub>2</sub>O and <b>bold</b></p>\n"
    }

    "leave a closing tag without an opening one as text" in {
      blocks("a</i>") shouldBe "<p>a&lt;/i&gt;</p>\n"
    }

    "show an image as a link" in {
      blocks("![logo](https://example.org/logo.png)") shouldBe
        "<p>!<a href=\"https://example.org/logo.png\">logo</a></p>\n"
    }

    "link bare URLs, without the punctuation after them" in {
      blocks("See www.example.org.") shouldBe
        "<p>See <a href=\"http://www.example.org\">www.example.org</a>.</p>\n"
      blocks("(https://example.org/a_(b))") shouldBe
        "<p>(<a href=\"https://example.org/a_(b)\">https://example.org/a_(b)</a>)</p>\n"
    }

    "link bare email addresses" in {
      blocks("Write to data_team+ohi@example.org.") shouldBe
        "<p>Write to <a href=\"mailto:data_team+ohi@example.org\">data_team+ohi@example.org</a>." +
        "</p>\n"
      blocks("Not @here, nor a@b, nor a@b.c-") shouldBe "<p>Not @here, nor a@b, nor a@b.c-</p>\n"
    }

    "decode the known character references, and leave other named ones to the browser" in {
      blocks("&copy; &eacute; &#65;") shouldBe "<p>© &eacute; A</p>\n"
      blocks("&1x; & x &x") shouldBe "<p>&amp;1x; &amp; x &amp;x</p>\n"
    }

    "write tables with their alignment" in {
      blocks("| a | b |\n| :- | -: |\n| 1 | 2 |") shouldBe
        "<table>\n<thead>\n<tr>\n<th align=\"left\">a</th>\n<th align=\"right\">b</th>\n" +
        "</tr>\n</thead>\n<tbody>\n<tr>\n<td align=\"left\">1</td>\n" +
        "<td align=\"right\">2</td>\n</tr>\n</tbody>\n</table>\n"
    }

    "write tight and loose lists" in {
      blocks("- a\n- b") shouldBe "<ul>\n<li>a</li>\n<li>b</li>\n</ul>\n"
      blocks("- a\n\n- b") shouldBe
        "<ul>\n<li>\n<p>a</p>\n</li>\n<li>\n<p>b</p>\n</li>\n</ul>\n"
    }

    "nest block quotes at most MaxDepth deep" in {
      val html = blocks("> " * (MarkdownHtml.MaxDepth + 8) + "a")
      html.split("<blockquote>", -1).length - 1 shouldBe MarkdownHtml.MaxDepth
    }

    "keep at most MaxDepth inline tags open, and write the rest as text" in {
      val html = inlines("<b>" * (MarkdownHtml.MaxDepth + 8) + "x")
      html.split("<b>", -1).length - 1 shouldBe MarkdownHtml.MaxDepth
      html.split("&lt;b&gt;", -1).length - 1 shouldBe 8
    }

    // Each input would take minutes with work that grows quadratically, and takes milliseconds
    // when it grows linearly. The limit is generous, so that a slow machine doesn't fail the test.
    "take linear time on inputs that could take quadratic time" in {
      val inputs = Seq(
        // Each link marks the `[` below it inactive
        "unclosed brackets" -> ("[" * 100000 + "[a](b)" * 50000),
        // Each closing tag looks for its opening tag among the open ones
        "open tags" -> ("<b>" * 50000 + "</i>" * 50000),
      )
      inputs.foreach { (name, input) =>
        val start = System.nanoTime()
        inlines(input)
        val seconds = (System.nanoTime() - start) / 1e9
        withClue(s"$name: ")(seconds should be < 3.0)
      }
    }

    "write inline text without a paragraph" in {
      inlines("first *line*\nsecond") shouldBe "first <em>line</em>\nsecond"
    }

    "close the tags opened in a link's text inside the link" in {
      blocks("[<b>x](https://example.org) y</b>") shouldBe
        "<p><a href=\"https://example.org\"><b>x</b></a> y&lt;/b&gt;</p>\n"
      blocks("<b>[x](a.html) y</b>") shouldBe "<p><b><a href=\"a.html\">x</a> y</b></p>\n"
    }

    "mark links to other sites as external, also without a scheme" in {
      val external = " class=\"external\""
      blocks("[a](//example.org) [b](/\\example.org) [c](../c.html)", external) shouldBe
        "<p><a href=\"//example.org\" class=\"external\">a</a> " +
        "<a href=\"/%5Cexample.org\" class=\"external\">b</a> <a href=\"../c.html\">c</a></p>\n"
    }

    "give headings the id that headingId makes of their text" in {
      blocks("> # A *b* &amp; c", headingId = text => s"[$text]") shouldBe
        "<blockquote>\n<h1 id=\"[A b &amp; c]\">A <em>b</em> &amp; c</h1>\n</blockquote>\n"
    }

    "move headings down by headingShift, to h6 at most" in {
      blocks("# A\n\n##### B", headingShift = 2) shouldBe "<h3>A</h3>\n<h6>B</h6>\n"
    }
  }
}
