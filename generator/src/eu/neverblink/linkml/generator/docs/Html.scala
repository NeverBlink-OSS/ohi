package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.rdf.io.{CharSink, StringSink}

import java.util.Locale
import scala.collection.mutable

/** Writes the documentation pages as HTML. A page has no `<html>` or `<body>`, so that it can go
  * into a site's template. [[MarkdownHtml]] converts the Markdown from the schema.
  *
  * The HTML matches the output of a CommonMark renderer for the [[Markdown]] pages, with these
  * differences:
  *   - Headings have an `id` made in the same way as on GitHub, so links can lead to them. The
  *     page's headings and the headings in Markdown from the schema share one counter, so every
  *     `id` is unique.
  *   - Headings in Markdown from the schema are 2 levels lower, under the headings of the page.
  *   - The first cell of each table row, usually a name, is in `<span class="md-name">`, with
  *     `<wbr>` between its words, so that a long name can wrap. The playground's styles use the
  *     class.
  *   - Links to other sites have the attributes in [[Html.external]], because their URLs come from
  *     the schema.
  *   - A [[badge]] is `<em class="badge">`.
  *
  * A list item ends when the next item starts or the list ends, as in [[Markdown]]. Starting an
  * item at a lower depth closes the deeper lists.
  */
final class Html private[docs] (sink: CharSink) extends DocWriter {
  import Html.*

  /** Where the inline methods write. This is [[sink]], or a buffer for a heading or the first cell
    * of a table row. The heading's `id` and the cell's word breaks are made from the whole text.
    */
  private var target: CharSink = sink

  private def write(s: String): Unit = target.append(s)

  // Headings

  private var headingLevel = 0

  /** The HTML of the heading being written */
  private val headingHtml = new StringSink

  /** The text of the heading being written, for its id */
  private val headingText = java.lang.StringBuilder()

  /** The ids used so far, with the number of times each was repeated, counted as on GitHub */
  private val ids = mutable.HashMap.empty[String, Int]

  def heading(level: Int, title: String): Unit = {
    startHeading(level)
    plain(title)
    endHeading()
  }

  def startHeading(level: Int): Unit = {
    headingLevel = level
    headingHtml.clear()
    headingText.setLength(0)
    target = headingHtml
  }

  def endHeading(): Unit = {
    target = sink
    write(s"<h$headingLevel id=\"")
    write(escape(id(headingText.toString)))
    write("\">")
    write(headingHtml.result)
    write(s"</h$headingLevel>\n")
  }

  /** Returns a unique id for a heading with [[text]], made in the same way as on GitHub: in lower
    * case, with spaces as `-`, and without punctuation other than `-` and `_`. A repeated id gets
    * `-1`, `-2` and so on. For text with only punctuation, the id is `section`, because an id can't
    * be empty.
    */
  private def id(text: String): String = {
    val base = java.lang.StringBuilder()
    text.toLowerCase(Locale.ROOT).foreach { c =>
      if (c == ' ') base.append('-')
      else if (c == '-' || c == '_' || Character.isLetterOrDigit(c) || isMark(c)) base.append(c)
    }
    val slug = if (base.length == 0) "section" else base.toString
    var unique = slug
    var count = ids.getOrElse(slug, 0)
    while (ids.contains(unique)) {
      count += 1
      unique = s"$slug-$count"
    }
    ids(slug) = count
    ids(unique) = 0
    unique
  }

  /** Adds [[text]] to the text that the current heading's id is made from. Does nothing outside a
    * heading.
    */
  private def collect(text: String): Unit = if (target eq headingHtml) headingText.append(text)

  // Blocks

  def paragraph(markdown: String): Unit =
    write(MarkdownHtml.blocks(markdown, external, SchemaHeadingShift, id))

  def note(label: String, markdown: String): Unit = {
    val html = MarkdownHtml.blocks(markdown, external, SchemaHeadingShift, id)
    val strong = s"<strong>${escape(label)}:</strong>"
    write("<blockquote>\n")
    if (html.startsWith("<p>")) write(s"<p>$strong ${html.substring(3)}")
    else write(s"<p>$strong</p>\n$html")
    write("</blockquote>\n")
  }

  def codeBlock(language: String, text: String): Unit = {
    write("<pre><code")
    if (language.nonEmpty) write(s" class=\"language-${escape(language)}\"")
    write(">")
    write(escape(if (text.endsWith("\n")) text else text + "\n"))
    write("</code></pre>\n")
  }

  // Lists

  /** Whether an item is open in each open list, outermost list first */
  private val lists = mutable.ArrayBuffer.empty[Boolean]

  /** Whether a paragraph of a spaced item is open */
  private var inParagraph = false

  def item(label: String, value: String): Unit = {
    startItem(label, 0)
    plain(value)
    endItem()
  }

  def startItem(label: String, depth: Int): Unit = {
    startNestedItem(depth)
    write(s"<strong>${escape(label)}:</strong> ")
  }

  def startNestedItem(depth: Int): Unit = {
    endParagraph()
    while (lists.length > depth + 1) closeList()
    if (lists.length == depth + 1) {
      if (lists.last) write("</li>\n")
    } else {
      if (lists.nonEmpty) write("\n")
      while (lists.length < depth + 1) {
        write("<ul>\n")
        lists += false
      }
    }
    write("<li>")
    lists(depth) = true
  }

  def startSpacedItem(): Unit = {
    startNestedItem(0)
    write("<p>")
    inParagraph = true
  }

  def itemParagraph(): Unit = {
    endParagraph()
    write("\n<p>")
    inParagraph = true
  }

  def startNestedList(): Unit = endParagraph()

  def endItem(): Unit = endParagraph()

  def endList(): Unit = {
    endParagraph()
    while (lists.nonEmpty) closeList()
  }

  private def endParagraph(): Unit =
    if (inParagraph) {
      write("</p>")
      inParagraph = false
    }

  /** Closes the innermost list, and its item if one is open. */
  private def closeList(): Unit = {
    if (lists.last) write("</li>\n")
    write("</ul>\n")
    lists.dropRightInPlace(1)
  }

  // Tables

  /** Whether the table being written has a `<tbody>` yet */
  private var inBody = false

  /** The index of the current cell in its row, from 0 */
  private var cell = 0

  /** The HTML of the first cell of the current row */
  private val nameCell = new StringSink

  def tableHeader(columns: String*): Unit = {
    write("<table>\n<thead>\n<tr>\n")
    columns.foreach(column => write(s"<th>${escape(column)}</th>\n"))
    write("</tr>\n</thead>\n")
    inBody = false
  }

  def startRow(): Unit = {
    if (!inBody) {
      write("<tbody>\n")
      inBody = true
    }
    write("<tr>\n<td>")
    cell = 0
    nameCell.clear()
    target = nameCell
  }

  def nextCell(): Unit = {
    endCell()
    write("<td>")
    cell += 1
  }

  def endRow(): Unit = {
    endCell()
    write("</tr>\n")
  }

  private def endCell(): Unit =
    if (cell == 0) {
      target = sink
      write(s"<span class=\"md-name\">${addWordBreaks(nameCell.result)}</span></td>\n")
    } else write("</td>\n")

  def endTable(): Unit = {
    if (inBody) write("</tbody>\n")
    write("</table>\n")
  }

  // Inline

  def plain(text: String): Unit = {
    collect(text)
    write(escape(text))
  }

  def text(value: String): Unit = plain(value.replace('\n', ' ').replace('\r', ' '))

  def oneLine(markdown: String): Unit =
    paragraphs(markdown, 1).headOption.foreach(p => write(MarkdownHtml.inlines(p, external)))

  def allOnOneLine(markdown: String): Unit =
    write(paragraphs(markdown).map(MarkdownHtml.inlines(_, external)).mkString("<br /><br />"))

  def code(text: String): Unit = {
    val oneLine = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
    collect(oneLine)
    write(s"<code>${escape(oneLine)}</code>")
  }

  def number(n: Int): Unit = plain(n.toString)

  def link(href: CharSink => Unit)(label: => Unit): Unit = {
    val url = new StringSink
    href(url)
    write(s"<a href=\"${escape(url.result)}\"")
    if (hasScheme(url.result)) write(external)
    write(">")
    label
    write("</a>")
  }

  def startStrong(): Unit = write("<strong>")

  def endStrong(): Unit = write("</strong>")

  def startEmphasis(): Unit = write("<em>")

  def endEmphasis(): Unit = write("</em>")

  def badge(text: String): Unit = {
    write("<em class=\"badge\">")
    plain(text)
    write("</em>")
  }
}

object Html {

  /** How many levels lower the headings in Markdown from the schema are. The page's title is `<h1>`
    * and its sections `<h2>`, so a description's `#` becomes `<h3>`.
    */
  private val SchemaHeadingShift = 2

  /** The attributes of a link to a URL with a scheme. Such a URL comes from a schema, and its
    * domain may have a new owner, so search engines should not follow it. The class lets a site
    * mark the link as external.
    */
  val external: String = " class=\"external\" rel=\"nofollow ugc noopener noreferrer\""

  /** Escapes `&`, `<`, `>` and `"` in [[text]], for text and attribute values. */
  def escape(text: String): String = {
    var i = 0
    while (i < text.length && "&<>\"".indexOf(text.charAt(i)) < 0) i += 1
    if (i == text.length) text
    else {
      val out = java.lang.StringBuilder(text.length + 16)
      escape(text, out)
      out.toString
    }
  }

  /** Writes [[text]] into [[out]], escaped like the other [[escape]]. */
  private[docs] def escape(text: String, out: java.lang.StringBuilder): Unit = {
    var i = 0
    while (i < text.length) {
      escape(text.charAt(i), out)
      i += 1
    }
  }

  /** Writes [[c]] into [[out]], escaped like the other [[escape]]. */
  private[docs] def escape(c: Char, out: java.lang.StringBuilder): Unit = c match {
    case '&' => out.append("&amp;")
    case '<' => out.append("&lt;")
    case '>' => out.append("&gt;")
    case '"' => out.append("&quot;")
    case _ => out.append(c)
  }

  /** Splits [[markdown]] into paragraphs at blank lines, without the whitespace around each. Reads
    * only the first [[max]] paragraphs.
    */
  private def paragraphs(markdown: String, max: Int = Int.MaxValue): Seq[String] = {
    val result = Vector.newBuilder[String]
    var count = 0
    val paragraph = java.lang.StringBuilder()
    def end(): Unit =
      if (paragraph.length > 0) {
        result += paragraph.toString.trim
        paragraph.setLength(0)
        count += 1
      }
    val n = markdown.length
    var start = 0
    while (start <= n && count < max) {
      // The line from start to the next `\n`, `\r\n` or `\r`
      var stop = start
      while (stop < n && markdown.charAt(stop) != '\n' && markdown.charAt(stop) != '\r') stop += 1
      val line = markdown.substring(start, stop)
      if (line.trim.isEmpty) end()
      else {
        if (paragraph.length > 0) paragraph.append('\n')
        paragraph.append(line)
      }
      start =
        if (stop + 1 < n && markdown.charAt(stop) == '\r' && markdown.charAt(stop + 1) == '\n')
          stop + 2
        else stop + 1
    }
    if (count < max) end()
    result.result()
  }

  /** Checks whether [[url]] starts with `http://`, `https://` or `mailto:`. The generator writes no
    * links with other schemes.
    */
  private def hasScheme(url: String): Boolean =
    url.regionMatches(true, 0, "http://", 0, 7) || url.regionMatches(true, 0, "https://", 0, 8) ||
      url.regionMatches(true, 0, "mailto:", 0, 7)

  /** Checks whether [[c]] is a Unicode mark, such as a combining accent. Heading ids keep marks. */
  private def isMark(c: Char): Boolean = {
    val t = Character.getType(c)
    t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK ||
    t == Character.ENCLOSING_MARK
  }

  /** Adds `<wbr>` between the words in the text of [[html]], so that a browser can break the line
    * there. A word starts at a capital letter after a small letter or a digit, as in
    * `RegisteredShare`, and after `_`, as in `share_class`. Tags and character references stay
    * unchanged, and end the current word.
    */
  private[docs] def addWordBreaks(html: String): String = {
    val out = java.lang.StringBuilder(html.length + 16)
    var i = 0
    var previous = ' '
    while (i < html.length) {
      val c = html.charAt(i)
      if (c == '<' || c == '&') {
        // A tag up to `>`, or a character reference up to `;`
        val end = html.indexOf(if (c == '<') '>' else ';', i)
        val stop = if (end < 0) html.length else end + 1
        out.append(html, i, stop)
        i = stop
        previous = ' '
      } else {
        val lowerOrDigit =
          (previous >= 'a' && previous <= 'z') || (previous >= '0' && previous <= '9')
        if ((c >= 'A' && c <= 'Z' && lowerOrDigit) || previous == '_') out.append("<wbr>")
        out.append(c)
        previous = c
        i += 1
      }
    }
    out.toString
  }
}
