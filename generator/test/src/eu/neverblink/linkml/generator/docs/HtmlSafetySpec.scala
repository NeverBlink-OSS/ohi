package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{DocsGeneratorOptions, DocsSlotLayout}
import eu.neverblink.linkml.schemaview.SchemaView
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks that the HTML pages of a hostile schema have no HTML that runs code. Schema text is
  * untrusted, and sites put these pages in their templates as they are.
  */
class HtmlSafetySpec extends AnyWordSpec, Matchers {
  import HtmlSafety.*

  /** Returns text for one field of [[schema]] that tries to close tags and attributes, add tags and
    * link to code. It starts with [[field]], so that the test can find it on the pages. It is in
    * single quotes for YAML, so the text can't have single quotes.
    */
  private def bad(field: String): String =
    s"""'$field"><img src=x onerror=alert(1)></code></td><script>alert(1)</script>""" +
      """<b onclick="x">[a](javascript:alert(1)) [b](//evil.example) <javascript:alert(1)> -->'"""

  /** The fields of [[schema]] that have [[bad]] text, except the names of elements. */
  private val fields = Seq(
    "schemaTitle",
    "schemaDescription",
    "version",
    "license",
    "classTitle",
    "classDescription",
    "classAlias",
    "classDeprecated",
    "slotTitle",
    "slotDescription",
    "slotAlias",
    "slotPattern",
    "slotEquals",
    "slotDefault",
    "exampleValue",
    "exampleDescription",
    "enumDescription",
    "valueName",
    "valueDescription",
    "typeDescription",
    "typePattern",
    "subsetDescription",
  )

  /** The elements of [[schema]] that have [[bad]] text as their name.
    *
    * | Part  | What it is                                                |
    * |:------|:----------------------------------------------------------|
    * | Key   | The field name given to [[bad]]                           |
    * | Value | How the title of the element's page starts, before a `: ` |
    */
  private val names = Seq(
    "className" -> "Class",
    "slotName" -> "Slot",
    "enumName" -> "Enum",
    "typeName" -> "Type",
    "subsetName" -> "Subset",
  )

  /** Returns [[bad]] without its YAML quotes. */
  private def raw(field: String): String = bad(field).stripPrefix("'").stripSuffix("'")

  private val schema =
    s"""id: https://neverblink.eu/test/
       |name: test
       |title: ${bad("schemaTitle")}
       |description: ${bad("schemaDescription")}
       |version: ${bad("version")}
       |license: ${bad("license")}
       |default_range: string
       |subsets:
       |  ${bad("subsetName")}:
       |    description: ${bad("subsetDescription")}
       |types:
       |  string:
       |    base: str
       |  ${bad("typeName")}:
       |    typeof: string
       |    description: ${bad("typeDescription")}
       |    pattern: ${bad("typePattern")}
       |slots:
       |  ${bad("slotName")}:
       |    title: ${bad("slotTitle")}
       |    description: ${bad("slotDescription")}
       |    aliases: [${bad("slotAlias")}]
       |    pattern: ${bad("slotPattern")}
       |    examples:
       |      - value: ${bad("exampleValue")}
       |        description: ${bad("exampleDescription")}
       |  fixed:
       |    equals_string: ${bad("slotEquals")}
       |  preset:
       |    ifabsent: ${bad("slotDefault")}
       |  kind:
       |    range: ${bad("enumName")}
       |  code:
       |    range: ${bad("typeName")}
       |enums:
       |  ${bad("enumName")}:
       |    description: ${bad("enumDescription")}
       |    permissible_values:
       |      ${bad("valueName")}:
       |        description: ${bad("valueDescription")}
       |classes:
       |  ${bad("className")}:
       |    title: ${bad("classTitle")}
       |    description: ${bad("classDescription")}
       |    aliases: [${bad("classAlias")}]
       |    deprecated: ${bad("classDeprecated")}
       |    in_subset: [${bad("subsetName")}]
       |    slots: [${bad("slotName")}, fixed, preset, kind, code]
       |""".stripMargin

  private def load(yaml: String): SchemaView =
    SchemaView.loadSchemaViewFromString(yaml).fold(p => fail(p.map(_.infer()).toString), identity)

  "the HTML documentation of a hostile schema" should {
    for (layout <- Seq(DocsSlotLayout.List, DocsSlotLayout.Grouped, DocsSlotLayout.Table))
      s"have only safe tags, attributes and links, with the slot layout $layout" in {
        given SchemaView = load(schema)
        val options = DocsGeneratorOptions(slotLayout = layout)
        val generator = HtmlDocsGenerator()
        val pages = generator.generateFiles(options)
        pages.foreach { page =>
          withClue(s"${page.path}: ") {
            problems(page.content) shouldBe empty
            problems(generator.page(page.path, options).get.html) shouldBe empty
          }
        }
        // Every field must be on the pages, otherwise the checks above don't cover it. Names have
        // `<wbr>` between their words.
        val contents = pages.map(_.content.replace("<wbr>", ""))
        (fields ++ names.map(_._1)).filterNot(f => contents.exists(_.contains(f))) shouldBe empty
      }
  }

  "HtmlDocsGenerator" should {
    // Sites escape these values themselves. If the generator escaped them too, readers would see
    // `&lt;`.
    "return titles and sidebar labels as plain text, as the schema has them" in {
      given SchemaView = load(schema)
      val generator = HtmlDocsGenerator()
      generator.page("index.html").get.title shouldBe raw("schemaTitle")
      val pages = generator.nav().flatMap(_.pages)
      for ((name, kind) <- names) withClue(s"$name: ") {
        val page = pages.find(_.label == raw(name)).get
        generator.page(page.file).get.title shouldBe s"$kind: ${raw(name)}"
        // The file name is used in URLs and paths, so it can't have markup or lead to another folder
        page.file should fullyMatch regex "[a-z]+/[^/<>\"'&]+\\.html"
      }
    }
  }

  "a schema whose id would end the comment at the top of the page" should {
    "not load" in {
      SchemaView.loadSchemaViewFromString(
        "id: 'https://neverblink.eu/--><img src=x onerror=alert(1)>'\nname: test\n",
      ).isLeft shouldBe true
    }
  }

  "HtmlSafety.problems" should {
    "find unsafe HTML" in {
      for (
        html <- Seq(
          "<script>",
          "<img src=\"x\">",
          "<b onclick=\"x\">",
          "<p class=\"x\">",
          "<code class=\"language-a badge\">",
          "<a href=\"javascript:alert(1)\">",
          "<a href=\" java\tscript:alert(1)\">",
          "<a href=\"javascript&colon;alert(1)\">",
          "<a href=\"//evil.example\">",
          "<a href=\"/docs/hotels.html\">",
          "a < b",
        )
      ) withClue(s"$html: ")(problems(html) should not be empty)
    }

    "accept what the generator writes" in {
      problems(
        "<h2 id=\"a\">A</h2><p>a &lt; b<br /><wbr><a href=\"../b.html\">b</a> <a href=" +
          "\"https://example.org/?a&amp;b\"" + Html.external + ">c</a></p>",
      ) shouldBe empty
    }
  }
}

/** Unsafe URLs and a check for unsafe HTML, for the tests of the HTML and Markdown docs. */
object HtmlSafety {

  /** URLs with a scheme that links can't have, as written in Markdown. Some of them hide the
    * scheme.
    */
  val unsafeUrls: Seq[String] = Seq(
    "javascript:alert(1)",
    "JaVaScRiPt:alert(1)",
    " javascript:alert(1)",
    "java\tscript:alert(1)",
    "javascript\\:alert(1)",
    "&#106;avascript:alert(1)",
    "&#x6A;avascript:alert(1)",
    "&#0000106avascript:alert(1)",
    "javascript&#58;alert(1)",
    "javascript&colon;alert(1)",
    "data:text/html,x",
    "vbscript:x",
    "httpsx:x",
  )

  /** The tags that a page can have, with the attributes that each can have. */
  private val allowed: Map[String, Set[String]] =
    Seq(
      "p",
      "strong",
      "em",
      "code",
      "pre",
      "blockquote",
      "ul",
      "ol",
      "li",
      "hr",
      "br",
      "wbr",
      "table",
      "thead",
      "tbody",
      "tr",
      "th",
      "td",
      "span",
      "b",
      "i",
      "u",
      "s",
      "del",
      "sub",
      "sup",
      "small",
      "mark",
      "kbd",
    ).map(_ -> Set.empty[String]).toMap ++
      (1 to 6).map(n => s"h$n" -> Set("id")) ++ Map(
        "a" -> Set("href", "title", "class", "rel"),
        "em" -> Set("class"),
        "span" -> Set("class"),
        "code" -> Set("class"),
        "ol" -> Set("start"),
        "th" -> Set("align"),
        "td" -> Set("align"),
      )

  private val Comment = "^<!--[^>]*-->\n".r

  private val Tag = "</?([a-z][a-z0-9]*)((?: [a-z]+=\"[^\"<>]*\")*)(?: /)?>".r

  private val Attribute = "([a-z]+)=\"([^\"]*)\"".r

  private val Class = "external|md-name|badge|language-[^\\s]+".r

  /** Returns a message for each thing in [[html]] that a page must not have:
    *   - a tag or an attribute that isn't in [[allowed]],
    *   - a `<` or `>` outside a tag,
    *   - a class that the generator doesn't write,
    *   - a link that isn't safe (see [[isSafeHref]]).
    */
  def problems(html: String): Seq[String] = {
    val body = Comment.replaceFirstIn(html, "")
    val stray = Tag.replaceAllIn(body, "").filter(c => c == '<' || c == '>').map(c => s"stray $c")
    stray ++ Tag.findAllMatchIn(body).flatMap { tag =>
      val name = tag.group(1)
      if (!allowed.contains(name)) Seq(s"tag $name")
      else
        Attribute.findAllMatchIn(tag.group(2)).flatMap { a =>
          val (key, value) = (a.group(1), a.group(2))
          if (!allowed(name)(key)) Some(s"attribute $key of $name")
          else if (key == "href" && !isSafeHref(value)) Some(s"link to $value")
          else if (key == "class" && !Class.matches(value)) Some(s"class $value")
          else None
        }
    }
  }

  /** Checks whether [[href]] is a URL relative to the page, or an `http`, `https` or `mailto` URL.
    * Spaces and control characters are ignored, as in browsers. Any character reference except
    * `&amp;` is rejected, because it could hide a scheme.
    */
  private def isSafeHref(href: String): Boolean = {
    // NUL is a placeholder for `&amp;`, so any `&` left starts another character reference
    val url = href.replace("&amp;", "\u0000").filter(c => c > ' ' || c == '\u0000')
    !url.contains('&') && !url.startsWith("/") && !url.startsWith("\\") &&
    "^([a-zA-Z][a-zA-Z0-9+.-]*):".r.findFirstMatchIn(url).forall { m =>
      Set("http", "https", "mailto")(m.group(1).toLowerCase(java.util.Locale.ROOT))
    }
  }
}
