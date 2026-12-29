package eu.neverblink.linkml.generator.docs

import scala.collection.mutable

/** Converts Markdown from a schema, such as a description, into HTML. It uses no libraries, so it
  * works the same on every platform.
  *
  * It follows CommonMark 0.31, plus the tables, bare URLs and bare email addresses of GitHub
  * Flavored Markdown (GFM). The syntax below is left out. It shows as text unless noted:
  *
  * | Left out                   | Why                                                       |
  * |:---------------------------|:----------------------------------------------------------|
  * | HTML blocks and raw HTML   | Unsafe. Only [[inlineTags]] without attributes are kept   |
  * | Images                     | Shown as links. Pages show no images from schemas         |
  * | Link reference definitions | Rare in descriptions                                      |
  * | Most named entities        | Only [[entities]] are decoded. The browser decodes others |
  * | Strikethrough              | Rare in descriptions                                      |
  *
  * A link is kept only if its URL is relative or starts with `http:`, `https:` or `mailto:`, as in
  * [[Markdown]]. Other links show as text. Links like `//example.org` also show as text, because
  * they lead to another site. [[Markdown]] keeps those.
  *
  * Schema text is untrusted, so the running time must grow linearly with its length. For this
  * reason, containers and [[inlineTags]] nest at most [[MaxDepth]] deep, and a link's destination
  * and title are at most [[MaxLinkLength]] long.
  *
  * `CommonMarkSpecSpec` runs the examples of both specs and lists the ones that fail. It also
  * checks the running time for input that makes Markdown parsers slow.
  */
private[docs] object MarkdownHtml {
  import Html.escape
  import Markdown.{inlineTags, isAsciiLetter, isAsciiLetterOrDigit}

  /** The maximum nesting depth of block quotes and list items, and of [[inlineTags]]. Deeper
    * markers and tags show as text.
    */
  val MaxDepth: Int = 32

  /** The maximum length of a link's destination and title together, counted from the `(`. A longer
    * link shows as text.
    */
  val MaxLinkLength: Int = 4096

  /** Converts [[markdown]] to HTML blocks, such as paragraphs, lists and tables.
    *
    * @param external
    *   Attributes for each link whose URL has a scheme, such as ` class="external"`. They go after
    *   its `href`, and must be escaped already.
    * @param headingShift
    *   How many levels lower headings go, down to `<h6>`, so that the headings of a description
    *   come under the headings of the page
    * @param headingId
    *   Returns the `id` of a heading for its visible text, which has no tags and has character
    *   references decoded. If null, headings have no `id`.
    */
  def blocks(
      markdown: String,
      external: String = "",
      headingShift: Int = 0,
      headingId: String => String = null,
  ): String = {
    val out = java.lang.StringBuilder()
    renderBlocks(
      parse(lines(markdown), 0).blocks,
      out,
      tight = false,
      external,
      headingShift,
      headingId,
    )
    out.toString
  }

  /** Converts [[markdown]] to the content of one paragraph, without the `<p>`.
    *
    * @param external
    *   See [[blocks]]
    */
  def inlines(markdown: String, external: String = ""): String = {
    val out = java.lang.StringBuilder()
    InlineParser(paragraphText(lines(markdown)), external).render(out)
    out.toString
  }

  // Lines

  /** Splits [[text]] into lines at `\n`, `\r\n` and `\r`, and cleans up each with [[prepare]]. */
  private def lines(text: String): collection.IndexedSeq[String] = {
    val result = mutable.ArrayBuffer.empty[String]
    val n = text.length
    var start = 0
    var i = 0
    while (i < n) {
      val c = text.charAt(i)
      if (c == '\n' || c == '\r') {
        result += prepare(text, start, i)
        if (c == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') i += 1
        start = i + 1
      }
      i += 1
    }
    if (start < n) result += prepare(text, start, n)
    result
  }

  /** Returns the characters of [[text]] from [[from]] to [[to]] as a line. Tabs in its indentation
    * become spaces up to the next multiple of 4 columns. NUL becomes U+FFFD, as CommonMark
    * requires.
    */
  private def prepare(text: String, from: Int, to: Int): String = {
    val sb = java.lang.StringBuilder(to - from)
    var leading = true
    var i = from
    while (i < to) {
      val c = text.charAt(i)
      if (c == '\t' && leading) {
        var k = 4 - sb.length % 4
        while (k > 0) {
          sb.append(' ')
          k -= 1
        }
      } else {
        if (c != ' ') leading = false
        sb.append(if (c == '\u0000') '�' else c)
      }
      i += 1
    }
    sb.toString
  }

  private def isSpaceOrTab(c: Char): Boolean = c == ' ' || c == '\t'

  private def indentOf(line: String): Int = {
    var i = 0
    while (i < line.length && line.charAt(i) == ' ') i += 1
    i
  }

  private def isBlank(line: String): Boolean = {
    var i = 0
    while (i < line.length && isSpaceOrTab(line.charAt(i))) i += 1
    i == line.length
  }

  /** Parses [[line]] as an ATX heading, such as `## Title`. Returns null if it isn't one. */
  private def atxHeading(line: String): Heading = {
    val indent = indentOf(line)
    if (indent > 3) return null
    var i = indent
    while (i < line.length && line.charAt(i) == '#') i += 1
    val level = i - indent
    if (level == 0 || level > 6) return null
    if (i < line.length && !isSpaceOrTab(line.charAt(i))) return null
    var end = line.length
    while (end > i && isSpaceOrTab(line.charAt(end - 1))) end -= 1
    // A closing sequence of `#` after a space is left out, as in `## Title ##`
    var hashes = end
    while (hashes > i && line.charAt(hashes - 1) == '#') hashes -= 1
    if (hashes < end && isSpaceOrTab(line.charAt(hashes - 1))) {
      end = hashes
      while (end > i && isSpaceOrTab(line.charAt(end - 1))) end -= 1
    }
    var start = i
    while (start < end && isSpaceOrTab(line.charAt(start))) start += 1
    Heading(level, line.substring(start, end))
  }

  /** Checks whether [[line]] is a thematic break, such as `---` or `* * *`. */
  private def isThematicBreak(line: String): Boolean = {
    val indent = indentOf(line)
    if (indent > 3 || indent >= line.length) return false
    val c = line.charAt(indent)
    if (c != '*' && c != '-' && c != '_') return false
    var count = 0
    var i = indent
    while (i < line.length) {
      val d = line.charAt(i)
      if (d == c) count += 1
      else if (!isSpaceOrTab(d)) return false
      i += 1
    }
    count >= 3
  }

  /** Returns the level of the setext heading that [[line]] underlines: 1 for `===`, 2 for `---`.
    * Returns 0 if [[line]] doesn't underline a heading.
    */
  private def setextLevel(line: String): Int = {
    val indent = indentOf(line)
    if (indent > 3 || indent >= line.length) return 0
    val c = line.charAt(indent)
    if (c != '=' && c != '-') return 0
    var i = indent
    while (i < line.length && line.charAt(i) == c) i += 1
    while (i < line.length && isSpaceOrTab(line.charAt(i))) i += 1
    if (i < line.length) 0 else if (c == '=') 1 else 2
  }

  /** The opening fence of a fenced code block.
    *
    * @param indent
    *   How many spaces are before the fence. Up to that many are removed from each line of the
    *   code.
    * @param info
    *   The text after the fence, such as the language
    */
  private final class Fence(val char: Char, val length: Int, val indent: Int, val info: String)

  /** Parses [[line]] as an opening fence. Returns null if it isn't one. */
  private def fenceOpen(line: String): Fence = {
    val indent = indentOf(line)
    if (indent > 3 || indent >= line.length) return null
    val c = line.charAt(indent)
    if (c != '`' && c != '~') return null
    var i = indent
    while (i < line.length && line.charAt(i) == c) i += 1
    if (i - indent < 3) return null
    val info = line.substring(i).trim
    if (c == '`' && info.indexOf('`') >= 0) return null
    Fence(c, i - indent, indent, info)
  }

  /** Checks whether [[line]] closes the code block that [[fence]] opened. */
  private def isFenceClose(line: String, fence: Fence): Boolean = {
    val indent = indentOf(line)
    if (indent > 3) return false
    var i = indent
    while (i < line.length && line.charAt(i) == fence.char) i += 1
    if (i - indent < fence.length) return false
    while (i < line.length && isSpaceOrTab(line.charAt(i))) i += 1
    i == line.length
  }

  private def isQuoteStart(line: String): Boolean = {
    val indent = indentOf(line)
    indent <= 3 && indent < line.length && line.charAt(indent) == '>'
  }

  /** Removes the `>` of a block quote, and the space after it, from the start of [[line]]. */
  private def stripQuote(line: String): String = {
    val i = indentOf(line) + 1
    if (i < line.length && line.charAt(i) == '\t') {
      // One column of the tab is the space after `>`. The other columns stay as spaces.
      val rest = " " * (3 - i % 4) + line.substring(i + 1)
      prepare(rest, 0, rest.length)
    } else if (i < line.length && line.charAt(i) == ' ') prepare(line, i + 1, line.length)
    else prepare(line, i, line.length)
  }

  /** The marker of a list item, such as `-` or `1.`, at the start of a line.
    *
    * @param char
    *   `-`, `+` or `*` for a bullet list, `.` or `)` for an ordered one
    * @param width
    *   The column where the item's content starts. Lines indented this far continue the item.
    * @param content
    *   The rest of the line, which is the first line of the item's content
    */
  private final class Marker(
      val ordered: Boolean,
      val char: Char,
      val start: Int,
      val width: Int,
      val content: String,
  ) {
    def empty: Boolean = isBlank(content)

    def sameList(other: Marker): Boolean = ordered == other.ordered && char == other.char
  }

  /** Parses the list marker at the start of [[line]]. Returns null if there is none. */
  private def listMarker(line: String): Marker = {
    val indent = indentOf(line)
    if (indent > 3 || indent >= line.length) return null
    var i = indent
    val c = line.charAt(i)
    var ordered = false
    var char = c
    var start = 1
    if (c == '-' || c == '+' || c == '*') i += 1
    else if (c >= '0' && c <= '9') {
      var number = 0
      while (i < line.length && i - indent < 9 && isDigit(line.charAt(i))) {
        number = number * 10 + (line.charAt(i) - '0')
        i += 1
      }
      if (i >= line.length || (line.charAt(i) != '.' && line.charAt(i) != ')')) return null
      ordered = true
      char = line.charAt(i)
      start = number
      i += 1
    } else return null
    val markerEnd = i
    if (i < line.length && !isSpaceOrTab(line.charAt(i))) return null
    // The columns of whitespace after the marker. A tab goes to the next multiple of 4.
    var column = markerEnd
    while (i < line.length && isSpaceOrTab(line.charAt(i))) {
      column = if (line.charAt(i) == '\t') column + 4 - column % 4 else column + 1
      i += 1
    }
    val spaces = column - markerEnd
    if (i >= line.length) Marker(ordered, char, start, markerEnd + 1, "")
    // With 5 or more spaces, the content is indented code that starts one space after the marker
    else if (spaces > 4)
      Marker(ordered, char, start, markerEnd + 1, " " * (spaces - 1) + line.substring(i))
    else Marker(ordered, char, start, column, line.substring(i))
  }

  /** Checks whether [[line]] starts a block that ends the paragraph before it. A list item ends a
    * paragraph only if it isn't empty. An ordered item must also start at 1. At [[MaxDepth]],
    * container markers are text and don't end a paragraph.
    */
  private def interruptsParagraph(line: String, depth: Int): Boolean =
    indentOf(line) <= 3 && (
      atxHeading(line) != null || fenceOpen(line) != null || isThematicBreak(line) ||
        (depth < MaxDepth && (isQuoteStart(line) || {
          val marker = listMarker(line)
          marker != null && !marker.empty && (!marker.ordered || marker.start == 1)
        }))
    )

  /** Splits a table row into cells, without the pipes at its ends. `\|` is a pipe in a cell. */
  private def cells(line: String): Array[String] = {
    var s = line.trim
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|") && !s.endsWith("\\|")) s = s.substring(0, s.length - 1)
    val result = mutable.ArrayBuffer.empty[String]
    val cell = java.lang.StringBuilder()
    var i = 0
    while (i < s.length) {
      val c = s.charAt(i)
      if (c == '\\' && i + 1 < s.length && s.charAt(i + 1) == '|') {
        cell.append('|')
        i += 2
      } else {
        if (c == '|') {
          result += cell.toString.trim
          cell.setLength(0)
        } else cell.append(c)
        i += 1
      }
    }
    result += cell.toString.trim
    result.toArray
  }

  /** Parses [[line]] as the delimiter row of a table, such as `| --- | :-: |`. Returns the
    * alignment of each column, which is `left`, `center`, `right` or null. Returns null if [[line]]
    * isn't a delimiter row.
    */
  private def delimiterRow(line: String): Array[String] = {
    if (line.indexOf('|') < 0) return null
    val row = cells(line)
    val aligns = new Array[String](row.length)
    var k = 0
    while (k < row.length) {
      val cell = row(k)
      val left = cell.startsWith(":")
      val right = cell.length > 1 && cell.endsWith(":")
      val from = if (left) 1 else 0
      val to = if (right) cell.length - 1 else cell.length
      if (to <= from) return null
      var i = from
      while (i < to) {
        if (cell.charAt(i) != '-') return null
        i += 1
      }
      aligns(k) =
        if (left && right) "center" else if (left) "left" else if (right) "right" else null
      k += 1
    }
    aligns
  }

  /** Joins [[lines]] into the content of a paragraph, without the indentation of each line and the
    * whitespace at the end.
    */
  private def paragraphText(lines: collection.Seq[String]): String = {
    val sb = java.lang.StringBuilder()
    lines.foreach { line =>
      if (sb.length > 0) sb.append('\n')
      var i = 0
      while (i < line.length && isSpaceOrTab(line.charAt(i))) i += 1
      sb.append(line.substring(i))
    }
    var end = sb.length
    while (end > 0 && Character.isWhitespace(sb.charAt(end - 1))) end -= 1
    sb.setLength(end)
    sb.toString
  }

  // Blocks

  private sealed trait Block

  private final class Paragraph(val text: String) extends Block

  private final class Heading(val level: Int, val text: String) extends Block

  private object ThematicBreak extends Block

  private final class Code(val info: String, val text: String) extends Block

  private final class Quote(val children: Seq[Block]) extends Block

  /** @param tight
    *   Whether no blank lines separate the items or the blocks in them. The paragraphs of a tight
    *   list have no `<p>`.
    */
  private final class ListBlock(
      val ordered: Boolean,
      val start: Int,
      val tight: Boolean,
      val items: Seq[Seq[Block]],
  ) extends Block

  /** @param aligns
    *   The alignment of each column, from [[delimiterRow]]
    */
  private final class Table(
      val aligns: Array[String],
      val header: Array[String],
      val rows: Seq[Array[String]],
  ) extends Block

  /** The blocks of some lines.
    *
    * @param blankBetween
    *   Whether a blank line separates two of the blocks. If so, the list they are in is loose.
    */
  private final class Parsed(val blocks: Vector[Block], val blankBetween: Boolean)

  /** Parses [[lines]] into blocks. [[depth]] is the number of containers that the lines are in. */
  private def parse(lines: collection.IndexedSeq[String], depth: Int): Parsed = {
    val blocks = Vector.newBuilder[Block]
    var any = false
    var blank = false
    var blankBetween = false
    var i = 0
    while (i < lines.length) {
      if (isBlank(lines(i))) {
        blank = any
        i += 1
      } else {
        if (blank) blankBetween = true
        blank = false
        i = block(lines, i, depth, blocks)
        any = true
      }
    }
    Parsed(blocks.result(), blankBetween)
  }

  /** Parses the block that starts at line [[start]] of [[lines]], and adds it to [[out]].
    *
    * @return
    *   The index of the line after the block
    */
  private def block(
      lines: collection.IndexedSeq[String],
      start: Int,
      depth: Int,
      out: mutable.Growable[Block],
  ): Int = {
    val line = lines(start)
    if (indentOf(line) >= 4) return indentedCode(lines, start, out)
    val fence = fenceOpen(line)
    if (fence ne null) return fencedCode(lines, start, fence, out)
    val heading = atxHeading(line)
    if (heading ne null) {
      out += heading
      return start + 1
    }
    if (isThematicBreak(line)) {
      out += ThematicBreak
      return start + 1
    }
    if (depth < MaxDepth) {
      if (isQuoteStart(line)) return quote(lines, start, depth, out)
      val marker = listMarker(line)
      if (marker ne null) return list(lines, start, marker, depth, out)
    }
    paragraph(lines, start, depth, out)
  }

  private def indentedCode(
      lines: collection.IndexedSeq[String],
      start: Int,
      out: mutable.Growable[Block],
  ): Int = {
    // Blank lines inside the block are kept, the ones after it are not
    var last = start
    var i = start
    while (i < lines.length && (isBlank(lines(i)) || indentOf(lines(i)) >= 4)) {
      if (!isBlank(lines(i))) last = i
      i += 1
    }
    val text = java.lang.StringBuilder()
    i = start
    while (i <= last) {
      val line = lines(i)
      text.append(line.substring(Math.min(4, indentOf(line)))).append('\n')
      i += 1
    }
    out += Code("", text.toString)
    last + 1
  }

  /** Parses a fenced code block. Without a closing fence, it ends at the end of its container. */
  private def fencedCode(
      lines: collection.IndexedSeq[String],
      start: Int,
      fence: Fence,
      out: mutable.Growable[Block],
  ): Int = {
    val text = java.lang.StringBuilder()
    var i = start + 1
    while (i < lines.length && !isFenceClose(lines(i), fence)) {
      val line = lines(i)
      text.append(line.substring(Math.min(fence.indent, indentOf(line)))).append('\n')
      i += 1
    }
    out += Code(fence.info, text.toString)
    if (i < lines.length) i + 1 else i
  }

  /** Parses a paragraph. If a setext underline follows, it is a heading. If the delimiter row of a
    * table follows, its last line is the header row of the table.
    */
  private def paragraph(
      lines: collection.IndexedSeq[String],
      start: Int,
      depth: Int,
      out: mutable.Growable[Block],
  ): Int = {
    val text = mutable.ArrayBuffer(lines(start))
    var i = start + 1
    while (i < lines.length) {
      val line = lines(i)
      if (isBlank(line)) {
        out += Paragraph(paragraphText(text))
        return i
      }
      if (indentOf(line) <= 3) {
        val level = setextLevel(line)
        if (level > 0) {
          out += Heading(level, paragraphText(text))
          return i + 1
        }
        val aligns = delimiterRow(line)
        if (aligns ne null) {
          val header = cells(text.last)
          if (header.length == aligns.length) {
            if (text.length > 1) out += Paragraph(paragraphText(text.init))
            return table(lines, i + 1, header, aligns, depth, out)
          }
        }
        if (interruptsParagraph(line, depth)) {
          out += Paragraph(paragraphText(text))
          return i
        }
      }
      text += line
      i += 1
    }
    out += Paragraph(paragraphText(text))
    i
  }

  /** Parses the rows of a table, from line [[start]] to a blank line or the start of another block.
    * Each row gets as many cells as the header. Missing cells are empty, and extra cells are left
    * out.
    */
  private def table(
      lines: collection.IndexedSeq[String],
      start: Int,
      header: Array[String],
      aligns: Array[String],
      depth: Int,
      out: mutable.Growable[Block],
  ): Int = {
    val rows = Vector.newBuilder[Array[String]]
    var i = start
    while (i < lines.length && !isBlank(lines(i)) && !interruptsParagraph(lines(i), depth)) {
      val row = cells(lines(i))
      rows += Array.tabulate(header.length)(k => if (k < row.length) row(k) else "")
      i += 1
    }
    out += Table(aligns, header, rows.result())
    i
  }

  /** Parses a block quote. Its lines start with `>`, except for lazy continuation lines, which
    * continue a paragraph in the quote.
    */
  private def quote(
      lines: collection.IndexedSeq[String],
      start: Int,
      depth: Int,
      out: mutable.Growable[Block],
  ): Int = {
    val content = mutable.ArrayBuffer.empty[String]
    val state = OpenParagraph(depth)
    var i = start
    var open = true
    while (open && i < lines.length) {
      val line = lines(i)
      if (isQuoteStart(line)) {
        val stripped = stripQuote(line)
        content += stripped
        state.update(stripped)
        i += 1
      } else if (!isBlank(line) && state.isOpen && !endsContainer(line, depth)) {
        content += line
        i += 1
      } else open = false
    }
    out += Quote(parse(content, depth + 1).blocks)
    i
  }

  /** Parses a list. All its items have the same kind of marker, such as `-` or `1.`. The list ends
    * at the first line that isn't in an item.
    */
  private def list(
      lines: collection.IndexedSeq[String],
      start: Int,
      first: Marker,
      depth: Int,
      out: mutable.Growable[Block],
  ): Int = {
    val items = Vector.newBuilder[Seq[Block]]
    var loose = false
    var marker = first
    var i = start
    var more = true
    while (more) {
      val (content, end) = item(lines, i, marker, depth)
      val parsed = parse(content, depth + 1)
      if (parsed.blankBetween) loose = true
      items += parsed.blocks
      // The next item can come after blank lines, which make the list loose
      var next = end
      while (next < lines.length && isBlank(lines(next))) next += 1
      val nextMarker =
        if (next < lines.length && !isThematicBreak(lines(next))) listMarker(lines(next)) else null
      if ((nextMarker ne null) && first.sameList(nextMarker)) {
        if (next > end) loose = true
        marker = nextMarker
        i = next
      } else {
        more = false
        i = end
      }
    }
    out += ListBlock(first.ordered, first.start, !loose, items.result())
    i
  }

  /** Returns the content lines of the list item at [[start]], without the indentation of the item,
    * and the index of the line after the item. Blank lines at the end are left out.
    */
  private def item(
      lines: collection.IndexedSeq[String],
      start: Int,
      marker: Marker,
      depth: Int,
  ): (collection.IndexedSeq[String], Int) = {
    val content = mutable.ArrayBuffer(marker.content)
    val state = OpenParagraph(depth)
    state.update(marker.content)
    var last = start
    var i = start + 1
    var open = true
    while (open && i < lines.length) {
      val line = lines(i)
      if (isBlank(line)) {
        // An item can start with at most one blank line
        if (marker.empty && i == start + 1) open = false
        else {
          content += ""
          state.update("")
          i += 1
        }
      } else if (indentOf(line) >= marker.width) {
        val stripped = prepare(line, marker.width, line.length)
        content += stripped
        state.update(stripped)
        last = i
        i += 1
      } else if (state.isOpen && !endsContainer(line, depth)) {
        // A lazy continuation line of the paragraph the item ends with
        content += line
        last = i
        i += 1
      } else open = false
    }
    content.dropRightInPlace(content.length - (last - start + 1))
    (content, last + 1)
  }

  /** Checks whether [[line]], which is outside the container at [[depth]], ends the container. If
    * not, it continues the paragraph at the end of the container.
    *
    * A line ends the container if it starts a list item or another block that ends a paragraph.
    * This includes an ordered item that doesn't start at 1, because the item is outside the
    * paragraph's container.
    */
  private def endsContainer(line: String, depth: Int): Boolean =
    interruptsParagraph(line, depth + 1) || (depth < MaxDepth && (listMarker(line) ne null))

  /** Reads the content of a container line by line, and tracks whether it ends in a paragraph that
    * a lazy continuation line can continue.
    *
    * @param depth
    *   The depth of the container
    */
  private final class OpenParagraph(depth: Int) {
    private var fence: Fence = null

    var isOpen = false

    def update(line: String): Unit = {
      // The content is at depth + 1, so at most MaxDepth - depth - 1 more containers nest in it
      val content = innerContent(line, MaxDepth - depth - 1)
      if (fence ne null) {
        if (isFenceClose(content, fence)) fence = null
        isOpen = false
      } else if (isBlank(content)) isOpen = false
      else if (!isOpen && indentOf(content) >= 4) isOpen = false
      else {
        fence = fenceOpen(content)
        isOpen = (fence eq null) && (atxHeading(content) eq null) && !isThematicBreak(content) &&
          !(isOpen && setextLevel(content) > 0)
      }
    }
  }

  /** Removes the block quote markers and list markers from the start of [[line]], at most
    * [[levels]] of them. The markers after those are text, as in [[parse]].
    */
  private def innerContent(line: String, levels: Int): String = {
    var s = line
    var more = true
    var n = 0
    while (more && n < levels) {
      if (isQuoteStart(s)) s = stripQuote(s)
      else {
        val marker = if (isThematicBreak(s)) null else listMarker(s)
        if (marker ne null) s = marker.content else more = false
      }
      n += 1
    }
    s
  }

  // Rendering blocks

  /** Writes a line break, unless [[out]] is empty or ends with one. */
  private def cr(out: java.lang.StringBuilder): Unit =
    if (out.length > 0 && out.charAt(out.length - 1) != '\n') out.append('\n')

  /** Writes the HTML of [[blocks]] into [[out]].
    *
    * @param tight
    *   Whether the blocks are the content of an item of a tight list
    * @param external
    *   See [[blocks]]
    * @param headingShift
    *   See [[blocks]]
    * @param headingId
    *   See [[blocks]]
    */
  private def renderBlocks(
      blocks: Seq[Block],
      out: java.lang.StringBuilder,
      tight: Boolean,
      external: String,
      headingShift: Int,
      headingId: String => String,
  ): Unit =
    blocks.foreach(render(_, out, tight, external, headingShift, headingId))

  private def render(
      block: Block,
      out: java.lang.StringBuilder,
      tight: Boolean,
      external: String,
      headingShift: Int,
      headingId: String => String,
  ): Unit =
    block match {
      case p: Paragraph =>
        if (tight) InlineParser(p.text, external).render(out)
        else {
          cr(out)
          out.append("<p>")
          InlineParser(p.text, external).render(out)
          out.append("</p>\n")
        }
      case h: Heading =>
        val level = Math.min(6, h.level + headingShift)
        val content = java.lang.StringBuilder()
        InlineParser(h.text, external).render(content)
        cr(out)
        out.append("<h").append(level)
        if (headingId ne null) {
          out.append(" id=\"")
          escape(headingId(textOf(content)), out)
          out.append('"')
        }
        out.append('>').append(content)
        out.append("</h").append(level).append(">\n")
      case ThematicBreak =>
        cr(out)
        out.append("<hr />\n")
      case c: Code =>
        cr(out)
        out.append("<pre><code")
        // Cut again after decoding, because a space from `&#32;` would add another class
        val language = firstWord(unescape(firstWord(c.info)))
        if (language.nonEmpty) {
          out.append(" class=\"language-")
          escape(language, out)
          out.append('"')
        }
        out.append('>')
        escape(c.text, out)
        out.append("</code></pre>\n")
      case q: Quote =>
        cr(out)
        out.append("<blockquote>\n")
        renderBlocks(q.children, out, tight = false, external, headingShift, headingId)
        cr(out)
        out.append("</blockquote>\n")
      case l: ListBlock =>
        cr(out)
        if (!l.ordered) out.append("<ul>\n")
        else if (l.start == 1) out.append("<ol>\n")
        else out.append("<ol start=\"").append(l.start).append("\">\n")
        l.items.foreach { item =>
          out.append("<li>")
          renderBlocks(item, out, l.tight, external, headingShift, headingId)
          out.append("</li>\n")
        }
        out.append(if (l.ordered) "</ol>\n" else "</ul>\n")
      case t: Table =>
        cr(out)
        out.append("<table>\n<thead>\n")
        row(t.header, t.aligns, "th", out, external)
        out.append("</thead>\n")
        if (t.rows.nonEmpty) {
          out.append("<tbody>\n")
          t.rows.foreach(row(_, t.aligns, "td", out, external))
          out.append("</tbody>\n")
        }
        out.append("</table>\n")
    }

  private def row(
      cells: Array[String],
      aligns: Array[String],
      tag: String,
      out: java.lang.StringBuilder,
      external: String,
  ): Unit = {
    out.append("<tr>\n")
    var k = 0
    while (k < cells.length) {
      out.append('<').append(tag)
      if (aligns(k) ne null) out.append(" align=\"").append(aligns(k)).append('"')
      out.append('>')
      InlineParser(cells(k), external).render(out)
      out.append("</").append(tag).append(">\n")
      k += 1
    }
    out.append("</tr>\n")
  }

  /** Returns [[text]] up to its first space or control character. */
  private def firstWord(text: String): String = {
    var i = 0
    while (i < text.length && text.charAt(i) > ' ') i += 1
    text.substring(0, i)
  }

  /** Returns the visible text of [[html]], which [[InlineParser]] wrote. Tags are left out, and
    * `&amp;`, `&lt;`, `&gt;` and `&quot;` are decoded. Other named references are left out, because
    * [[InlineParser]] leaves them for the browser to decode.
    */
  private def textOf(html: java.lang.CharSequence): String = {
    val text = java.lang.StringBuilder(html.length)
    var i = 0
    while (i < html.length) {
      val c = html.charAt(i)
      if (c == '<' || c == '&') {
        var end = i + 1
        val close = if (c == '<') '>' else ';'
        while (end < html.length && html.charAt(end) != close) end += 1
        if (c == '&') html.subSequence(i, Math.min(end + 1, html.length)).toString match {
          case "&amp;" => text.append('&')
          case "&lt;" => text.append('<')
          case "&gt;" => text.append('>')
          case "&quot;" => text.append('"')
          case _ =>
        }
        i = end + 1
      } else {
        text.append(c)
        i += 1
      }
    }
    text.toString
  }

  // Characters

  private def isDigit(c: Char): Boolean = c >= '0' && c <= '9'

  private def isAsciiPunctuation(c: Char): Boolean =
    (c >= '!' && c <= '/') || (c >= ':' && c <= '@') || (c >= '[' && c <= '`') ||
      (c >= '{' && c <= '~')

  /** Checks whether [[c]] is whitespace in CommonMark's rules for emphasis. Callers pass `\n` for
    * the start and end of the text.
    */
  private def isWhitespace(c: Char): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' ||
      Character.getType(c) == Character.SPACE_SEPARATOR

  /** Checks whether [[c]] is punctuation in CommonMark's rules for emphasis: ASCII punctuation, or
    * Unicode punctuation and symbols.
    */
  private def isPunctuation(c: Char): Boolean = isAsciiPunctuation(c) || {
    val t = Character.getType(c)
    t == Character.CONNECTOR_PUNCTUATION || t == Character.DASH_PUNCTUATION ||
    t == Character.START_PUNCTUATION || t == Character.END_PUNCTUATION ||
    t == Character.INITIAL_QUOTE_PUNCTUATION || t == Character.FINAL_QUOTE_PUNCTUATION ||
    t == Character.OTHER_PUNCTUATION || t == Character.MATH_SYMBOL ||
    t == Character.CURRENCY_SYMBOL || t == Character.MODIFIER_SYMBOL ||
    t == Character.OTHER_SYMBOL
  }

  /** The named character references that are decoded, such as `&amp;`. In a link's URL or title,
    * others stay text. Elsewhere, they go to the browser unchanged (see [[namedReference]]).
    */
  private val entities: Map[String, String] = Map(
    "amp" -> "&",
    "lt" -> "<",
    "gt" -> ">",
    "quot" -> "\"",
    "apos" -> "'",
    "nbsp" -> "\u00a0",
    "shy" -> "\u00ad",
    "copy" -> "©",
    "reg" -> "®",
    "trade" -> "™",
    "deg" -> "°",
    "plusmn" -> "±",
    "times" -> "×",
    "divide" -> "÷",
    "micro" -> "µ",
    "middot" -> "·",
    "para" -> "¶",
    "sect" -> "§",
    "laquo" -> "«",
    "raquo" -> "»",
    "lsquo" -> "‘",
    "rsquo" -> "’",
    "ldquo" -> "“",
    "rdquo" -> "”",
    "ndash" -> "–",
    "mdash" -> "—",
    "hellip" -> "…",
    "bull" -> "•",
    "euro" -> "€",
    "pound" -> "£",
    "yen" -> "¥",
    "cent" -> "¢",
  )

  /** Decodes the character reference at [[from]] of [[text]], such as `&amp;` or `&#123;`, into
    * [[out]].
    *
    * @return
    *   The index after the reference, or -1 if there is none. For -1, nothing is written.
    */
  private def entity(text: String, from: Int, out: java.lang.StringBuilder): Int = {
    var i = from + 1
    if (i < text.length && text.charAt(i) == '#') {
      i += 1
      val hex = i < text.length && (text.charAt(i) | 0x20) == 'x'
      if (hex) i += 1
      val digitsStart = i
      var code = 0
      while (
        i < text.length && i - digitsStart < (if (hex) 6 else 7) && {
          val c = text.charAt(i)
          isDigit(c) || (hex && (c | 0x20) >= 'a' && (c | 0x20) <= 'f')
        }
      ) {
        val c = text.charAt(i)
        code = code * (if (hex) 16 else 10) + (if (isDigit(c)) c - '0' else (c | 0x20) - 'a' + 10)
        i += 1
      }
      if (i == digitsStart || i >= text.length || text.charAt(i) != ';') return -1
      if (code == 0 || code > 0x10ffff || (code >= 0xd800 && code <= 0xdfff)) out.append('�')
      else out.appendCodePoint(code)
      i + 1
    } else {
      while (i < text.length && i - from <= 32 && isAsciiLetterOrDigit(text.charAt(i))) i += 1
      if (i == from + 1 || i >= text.length || text.charAt(i) != ';') return -1
      val value = entities.getOrElse(text.substring(from + 1, i), null)
      if (value eq null) return -1
      out.append(value)
      i + 1
    }
  }

  /** Returns the index after the named character reference at [[from]] of [[text]], such as
    * `&eacute;`, or -1 if there is none. Checks only the form of the reference, not whether HTML
    * defines the name.
    *
    * The reference stays unchanged in the HTML, and the browser decodes it. The browser shows an
    * undefined name as text. The exception is a name that starts with an old one, such as
    * `&notit;`. Browsers decode the `&not` in it, which needs no `;`.
    */
  private def namedReference(text: String, from: Int): Int = {
    var i = from + 1
    if (i >= text.length || !isAsciiLetter(text.charAt(i))) return -1
    while (i < text.length && i - from <= 32 && isAsciiLetterOrDigit(text.charAt(i))) i += 1
    if (i < text.length && text.charAt(i) == ';') i + 1 else -1
  }

  /** Decodes the backslash escapes and character references in [[text]], which is a link's URL or
    * title, or a code block's language.
    */
  private def unescape(text: String): String =
    if (text.indexOf('\\') < 0 && text.indexOf('&') < 0) text
    else {
      val out = java.lang.StringBuilder()
      var i = 0
      while (i < text.length) {
        val c = text.charAt(i)
        if (c == '\\' && i + 1 < text.length && isAsciiPunctuation(text.charAt(i + 1))) {
          out.append(text.charAt(i + 1))
          i += 2
        } else if (c == '&') {
          val end = entity(text, i, out)
          if (end < 0) {
            out.append(c)
            i += 1
          } else i = end
        } else {
          out.append(c)
          i += 1
        }
      }
      out.toString
    }

  /** Checks whether a link can have [[scheme]]: `http`, `https` or `mailto`, in any case. */
  private def isSafeScheme(scheme: String): Boolean =
    Markdown.isSafeScheme(scheme, 0, scheme.length)

  /** Checks whether a link can have [[url]]. The URL must have a safe scheme (see
    * [[isSafeScheme]]), or be relative and stay on the same site. It must be decoded already.
    */
  private def isSafeUrl(url: String): Boolean = {
    val s = scheme(url)
    if (s eq null) !startsWithTwoSlashes(url) else isSafeScheme(s)
  }

  /** Checks whether [[url]] starts with two slashes, as in `//example.org`. Such a URL leads to
    * another site. It must be decoded already.
    *
    * Browsers read `\` as `/` in this position. They skip spaces and control characters at the
    * start, and tabs and line breaks anywhere.
    */
  private def startsWithTwoSlashes(url: String): Boolean = {
    var i = 0
    while (i < url.length && url.charAt(i) <= ' ') i += 1
    var slashes = 0
    while (
      i < url.length && slashes < 2 && {
        val c = url.charAt(i)
        c == '/' || c == '\\' || c == '\t' || c == '\n' || c == '\r'
      }
    ) {
      if (url.charAt(i) == '/' || url.charAt(i) == '\\') slashes += 1
      i += 1
    }
    slashes == 2
  }

  /** Returns the scheme of [[url]], or null if it has none. The URL must be decoded already. Spaces
    * and control characters are skipped, as in browsers.
    */
  private def scheme(url: String): String = {
    val name = java.lang.StringBuilder()
    var i = 0
    while (i < url.length) {
      val c = url.charAt(i)
      if (c <= ' ' || c == '\u007f') {
        // Skipped
      } else if (c == ':') return name.toString
      else if (
        isAsciiLetter(c) || (name.length > 0 && (isDigit(c) || c == '+' || c == '-' || c == '.'))
      ) name.append(c)
      else return null
      i += 1
    }
    null
  }

  /** Writes [[url]] as the value of an `href`. Characters that a URL can't have are percent-encoded
    * as UTF-8, and `&` becomes `&amp;`. An existing `%XX` stays unchanged.
    */
  private def href(url: String, out: java.lang.StringBuilder): Unit = {
    var i = 0
    while (i < url.length) {
      val c = url.charAt(i)
      if (
        c == '%' && i + 2 < url.length && isHexDigit(url.charAt(i + 1)) &&
        isHexDigit(url.charAt(i + 2))
      ) {
        out.append(url, i, i + 3)
        i += 3
      } else {
        if (c == '&') out.append("&amp;")
        else if (isAsciiLetterOrDigit(c) || ";/?:@=+$,-_.!~*'()#".indexOf(c) >= 0) out.append(c)
        else {
          val code = url.codePointAt(i)
          if (Character.charCount(code) == 2) i += 1
          percentEncode(code, out)
        }
        i += 1
      }
    }
  }

  private def isHexDigit(c: Char): Boolean = isDigit(c) || ((c | 0x20) >= 'a' && (c | 0x20) <= 'f')

  /** Writes [[code]] as UTF-8 bytes, each as `%XX`. */
  private def percentEncode(code: Int, out: java.lang.StringBuilder): Unit = {
    def byte(b: Int): Unit = {
      out.append('%')
      out.append("0123456789ABCDEF".charAt((b >> 4) & 0xf))
      out.append("0123456789ABCDEF".charAt(b & 0xf))
    }
    if (code < 0x80) byte(code)
    else if (code < 0x800) {
      byte(0xc0 | (code >> 6))
      byte(0x80 | (code & 0x3f))
    } else if (code < 0x10000) {
      byte(0xe0 | (code >> 12))
      byte(0x80 | ((code >> 6) & 0x3f))
      byte(0x80 | (code & 0x3f))
    } else {
      byte(0xf0 | (code >> 18))
      byte(0x80 | ((code >> 12) & 0x3f))
      byte(0x80 | ((code >> 6) & 0x3f))
      byte(0x80 | (code & 0x3f))
    }
  }

  // Inlines

  /** A node of the linked list that holds the HTML of some inline text. It is a piece of HTML, or a
    * run of `*` or `_` that may become emphasis. Runs are also in the stack of delimiters, through
    * [[prevDelim]] and [[nextDelim]].
    */
  private final class Node(var html: String) {
    var prev: Node = null
    var next: Node = null

    /** `*` or `_` for a run, otherwise 0 */
    var delim: Char = 0

    /** How many characters of the run are not used for emphasis yet */
    var count = 0

    /** How many characters the run had at the start */
    var origCount = 0

    var canOpen = false
    var canClose = false
    var prevDelim: Node = null
    var nextDelim: Node = null

    def text: String = if (delim == 0) html else delim.toString * count
  }

  /** A `[` that may start a link.
    *
    * @param bottom
    *   The top of the stack of delimiters when the `[` was read. Emphasis in the link's text uses
    *   only the delimiters above it.
    * @param tags
    *   How many [[inlineTags]] were opened before the `[`. Tags opened after it are closed at the
    *   end of the link's text.
    */
  private final class Bracket(val node: Node, val bottom: Node, val prev: Bracket, val tags: Int) {

    /** False once a link closes after this `[`, because a link can't contain another link */
    var active = true
  }

  private final class Link(val destination: String, val title: String, val end: Int)

  /** Converts inline Markdown into HTML with the algorithm from the appendix of the CommonMark
    * spec. It reads the text once, with a stack of `*` and `_` runs and a stack of `[`. It matches
    * emphasis each time a link closes, and at the end of the text.
    */
  private final class InlineParser(text: String, external: String) {
    private val n = text.length
    private var head: Node = null
    private var tail: Node = null
    private var lastDelim: Node = null
    private var brackets: Bracket = null

    /** HTML that is not in a node yet */
    private val pending = java.lang.StringBuilder()

    /** The [[inlineTags]] that are open, innermost last. They are closed at the end of the text. */
    private val openTags = mutable.ArrayBuffer.empty[String]

    /** For each tag in [[openTags]], how many tags were opened before it */
    private val tagNumbers = mutable.ArrayBuffer.empty[Int]

    /** How many tags were opened so far */
    private var tagsOpened = 0

    /** The starts of the runs of backticks, by the length of the run. Runs that already closed a
      * code span are removed. The map is filled at the first code span, so finding closing runs
      * takes one pass over the text.
      */
    private var backtickRuns: mutable.HashMap[Int, mutable.ArrayDeque[Int]] = null

    def render(out: java.lang.StringBuilder): Unit = {
      var i = 0
      while (i < n) i = step(i)
      flush()
      processEmphasis(null)
      var node = head
      while (node ne null) {
        out.append(node.text)
        node = node.next
      }
      var k = openTags.length - 1
      while (k >= 0) {
        out.append("</").append(openTags(k)).append('>')
        k -= 1
      }
    }

    /** Parses the syntax or character that starts at [[i]].
      *
      * @return
      *   The index after it
      */
    private def step(i: Int): Int = {
      val c = text.charAt(i)
      if (c == '\\') backslash(i)
      else if (c == '`') codeSpan(i)
      else if (c == '*' || c == '_') delimiterRun(i)
      else if (c == '[') {
        flush()
        val node = add(Node("["))
        brackets = Bracket(node, lastDelim, brackets, tagsOpened)
        i + 1
      } else if (c == ']') closeBracket(i)
      else if (c == '<') angle(i)
      else if (c == '&') {
        val decoded = java.lang.StringBuilder()
        val end = entity(text, i, decoded)
        if (end >= 0) {
          escape(decoded.toString, pending)
          end
        } else {
          val other = namedReference(text, i)
          if (other >= 0) {
            pending.append(text, i, other)
            other
          } else {
            pending.append("&amp;")
            i + 1
          }
        }
      } else if (c == '\n') lineBreak(i)
      else if ((c == 'h' || c == 'H' || c == 'w') && startsBareUrl(i)) bareUrl(i)
      else if (c == '@' && (brackets eq null)) bareEmail(i)
      else {
        escape(c, pending)
        i + 1
      }
    }

    private def flush(): Unit =
      if (pending.length > 0) {
        add(Node(pending.toString))
        pending.setLength(0)
      }

    private def add(node: Node): Node = {
      if (tail eq null) head = node
      else {
        tail.next = node
        node.prev = tail
      }
      tail = node
      node
    }

    private def insertAfter(at: Node, html: String): Unit = {
      val node = Node(html)
      node.prev = at
      node.next = at.next
      if (at.next ne null) at.next.prev = node else tail = node
      at.next = node
    }

    private def insertBefore(at: Node, html: String): Unit = {
      val node = Node(html)
      node.next = at
      node.prev = at.prev
      if (at.prev ne null) at.prev.next = node else head = node
      at.prev = node
    }

    private def unlink(node: Node): Unit = {
      if (node.prev ne null) node.prev.next = node.next else head = node.next
      if (node.next ne null) node.next.prev = node.prev else tail = node.prev
    }

    /** Removes [[d]] from the stack of delimiters. Its node stays in the list, as text. */
    private def removeDelim(d: Node): Unit = {
      if (d.prevDelim ne null) d.prevDelim.nextDelim = d.nextDelim
      if (d.nextDelim ne null) d.nextDelim.prevDelim = d.prevDelim else lastDelim = d.prevDelim
    }

    private def skipSpaces(from: Int): Int = {
      var i = from
      while (i < n && isSpaceOrTab(text.charAt(i))) i += 1
      i
    }

    private def backslash(i: Int): Int = {
      if (i + 1 < n) {
        val next = text.charAt(i + 1)
        if (next == '\n') {
          pending.append("<br />\n")
          return skipSpaces(i + 2)
        }
        if (isAsciiPunctuation(next)) {
          escape(next, pending)
          return i + 2
        }
      }
      pending.append('\\')
      i + 1
    }

    /** Parses a line break. After two or more spaces it is a hard break, otherwise a soft one. The
      * spaces around it are left out.
      */
    private def lineBreak(i: Int): Int = {
      var spaces = 0
      while (spaces < pending.length && pending.charAt(pending.length - 1 - spaces) == ' ')
        spaces += 1
      pending.setLength(pending.length - spaces)
      pending.append(if (spaces >= 2) "<br />\n" else "\n")
      skipSpaces(i + 1)
    }

    /** Parses a code span, from a run of backticks to the next run of the same length. Without such
      * a run, the backticks are text.
      */
    private def codeSpan(i: Int): Int = {
      var j = i
      while (j < n && text.charAt(j) == '`') j += 1
      val length = j - i
      val close = closingBackticks(length, j)
      if (close < 0) {
        pending.append(text, i, j)
        return j
      }
      // Line breaks become spaces. If both ends have a space, one is removed from each.
      var content = text.substring(j, close).replace('\n', ' ')
      if (
        content.length >= 2 && content.charAt(0) == ' ' &&
        content.charAt(content.length - 1) == ' ' && !isBlank(content)
      ) content = content.substring(1, content.length - 1)
      pending.append("<code>")
      escape(content, pending)
      pending.append("</code>")
      close + length
    }

    /** Returns the start of the first run of exactly [[length]] backticks at or after [[from]], or
      * -1. Removes the run from [[backtickRuns]].
      */
    private def closingBackticks(length: Int, from: Int): Int = {
      if (backtickRuns eq null) {
        backtickRuns = mutable.HashMap.empty
        var i = 0
        while (i < n) {
          if (text.charAt(i) == '`') {
            val start = i
            while (i < n && text.charAt(i) == '`') i += 1
            backtickRuns.getOrElseUpdate(i - start, mutable.ArrayDeque.empty) += start
          } else i += 1
        }
      }
      val runs = backtickRuns.getOrElse(length, null)
      if (runs eq null) return -1
      while (runs.nonEmpty && runs.head < from) runs.removeHead()
      if (runs.isEmpty) -1 else runs.removeHead()
    }

    /** Parses a run of `*` or `_`. CommonMark's flanking rules decide whether it can open or close
      * emphasis.
      */
    private def delimiterRun(i: Int): Int = {
      val c = text.charAt(i)
      var j = i
      while (j < n && text.charAt(j) == c) j += 1
      val before = if (i == 0) '\n' else text.charAt(i - 1)
      val after = if (j >= n) '\n' else text.charAt(j)
      val left = !isWhitespace(after) &&
        (!isPunctuation(after) || isWhitespace(before) || isPunctuation(before))
      val right = !isWhitespace(before) &&
        (!isPunctuation(before) || isWhitespace(after) || isPunctuation(after))
      val canOpen = if (c == '*') left else left && (!right || isPunctuation(before))
      val canClose = if (c == '*') right else right && (!left || isPunctuation(after))
      // A run that can neither open nor close is text, as in `share_class`
      if (!canOpen && !canClose) {
        pending.append(text, i, j)
        return j
      }
      flush()
      val node = add(Node(null))
      node.delim = c
      node.count = j - i
      node.origCount = j - i
      node.canOpen = canOpen
      node.canClose = canClose
      node.prevDelim = lastDelim
      if (lastDelim ne null) lastDelim.nextDelim = node
      lastDelim = node
      j
    }

    /** Matches the delimiters above [[bottom]] into emphasis, then removes them from the stack. If
      * [[bottom]] is null, processes the whole stack.
      */
    private def processEmphasis(bottom: Node): Unit = {
      // For each kind of closer, the delimiter where the search for an opener stops. The kind is
      // the closer's character, whether it can also open, and its length modulo 3. This keeps the
      // search linear.
      val openersBottom = Array.fill[Node](12)(bottom)
      // The first delimiter above the bottom
      var closer: Node = null
      var d = lastDelim
      while ((d ne null) && (d ne bottom)) {
        closer = d
        d = d.prevDelim
      }
      while (closer ne null) {
        if (!closer.canClose) closer = closer.nextDelim
        else {
          val kind = (if (closer.delim == '_') 6 else 0) + (if (closer.canOpen) 3 else 0) +
            closer.origCount % 3
          var opener = closer.prevDelim
          var found = false
          while (
            !found && (opener ne null) && (opener ne bottom) && (opener ne openersBottom(kind))
          ) {
            // CommonMark's rule of 3: if either run can both open and close, their lengths must
            // not add up to a multiple of 3, unless both lengths are multiples of 3
            val oddMatch = (closer.canOpen || opener.canClose) && closer.origCount % 3 != 0 &&
              (opener.origCount + closer.origCount) % 3 == 0
            if (opener.delim == closer.delim && opener.canOpen && !oddMatch) found = true
            else opener = opener.prevDelim
          }
          if (found) {
            val use = if (closer.count >= 2 && opener.count >= 2) 2 else 1
            opener.count -= use
            closer.count -= use
            insertAfter(opener, if (use == 2) "<strong>" else "<em>")
            insertBefore(closer, if (use == 2) "</strong>" else "</em>")
            var between = closer.prevDelim
            while (between ne opener) {
              val prev = between.prevDelim
              removeDelim(between)
              between = prev
            }
            if (opener.count == 0) {
              unlink(opener)
              removeDelim(opener)
            }
            if (closer.count == 0) {
              val next = closer.nextDelim
              unlink(closer)
              removeDelim(closer)
              closer = next
            }
          } else {
            openersBottom(kind) = closer.prevDelim
            val next = closer.nextDelim
            if (!closer.canOpen) removeDelim(closer)
            closer = next
          }
        }
      }
      while (lastDelim ne bottom) removeDelim(lastDelim)
    }

    /** Parses a `]`. It closes a link if a `[` is open and the `(...)` of an inline link follows.
      */
    private def closeBracket(i: Int): Int = {
      val opener = brackets
      if (opener eq null) {
        pending.append(']')
        return i + 1
      }
      brackets = opener.prev
      val link = if (opener.active) inlineLink(i + 1) else null
      if (link eq null) {
        pending.append(']')
        return i + 1
      }
      flush()
      processEmphasis(opener.bottom)
      val html = java.lang.StringBuilder("<a href=\"")
      href(link.destination, html)
      html.append('"')
      if (link.title ne null) {
        html.append(" title=\"")
        escape(link.title, html)
        html.append('"')
      }
      if (scheme(link.destination) ne null) html.append(external)
      html.append('>')
      var node = opener.node.next
      while (node ne null) {
        html.append(node.text)
        node = node.next
      }
      // Tags opened in the link's text are closed before `</a>`, so that the HTML nests correctly
      while (tagNumbers.nonEmpty && tagNumbers.last >= opener.tags) {
        html.append("</").append(openTags.last).append('>')
        openTags.dropRightInPlace(1)
        tagNumbers.dropRightInPlace(1)
      }
      html.append("</a>")
      opener.node.next = null
      tail = opener.node
      opener.node.html = html.toString
      // Inactive brackets are always at the bottom of the stack, so the loop stops at the first one
      var b = brackets
      while ((b ne null) && b.active) {
        b.active = false
        b = b.prev
      }
      link.end
    }

    private def skipWhitespace(from: Int): Int = {
      var i = from
      while (i < n && (isSpaceOrTab(text.charAt(i)) || text.charAt(i) == '\n')) i += 1
      i
    }

    /** Parses the `(destination "title")` of an inline link at [[from]]. Returns null if there is
      * none, or if its destination isn't safe (see [[isSafeUrl]]).
      */
    private def inlineLink(from: Int): Link = {
      if (from >= n || text.charAt(from) != '(') return null
      val limit = Math.min(n, from + MaxLinkLength)
      var i = skipWhitespace(from + 1)
      var destination = ""
      if (i < n && text.charAt(i) == '<') {
        var j = i + 1
        while (j < limit && ">\n<".indexOf(text.charAt(j)) < 0)
          j += (if (text.charAt(j) == '\\') 2 else 1)
        if (j >= limit || text.charAt(j) != '>') return null
        destination = unescape(text.substring(i + 1, j))
        i = j + 1
      } else {
        // Ends at whitespace, a control character, or a `)` outside balanced parentheses
        var j = i
        var depth = 0
        var going = true
        while (going && j < limit) {
          val c = text.charAt(j)
          if (c == '\\' && j + 1 < n && isAsciiPunctuation(text.charAt(j + 1))) j += 2
          else if (c == '(') {
            depth += 1
            if (depth > 32) return null
            j += 1
          } else if (c == ')') {
            if (depth == 0) going = false
            else {
              depth -= 1
              j += 1
            }
          } else if (c <= ' ' || c == '\u007f') going = false
          else j += 1
        }
        if (going || depth != 0) return null
        destination = unescape(text.substring(i, j))
        i = j
      }
      val afterDestination = i
      i = skipWhitespace(i)
      var title: String = null
      if (i < n && i > afterDestination) {
        val open = text.charAt(i)
        if (open == '"' || open == '\'' || open == '(') {
          val close = if (open == '(') ')' else open
          var j = i + 1
          while (j < limit && text.charAt(j) != close) {
            if (open == '(' && text.charAt(j) == '(') return null
            j += (if (text.charAt(j) == '\\') 2 else 1)
          }
          if (j >= limit) return null
          title = unescape(text.substring(i + 1, j))
          i = skipWhitespace(j + 1)
        }
      }
      if (i >= n || text.charAt(i) != ')' || !isSafeUrl(destination)) return null
      Link(destination, title, i + 1)
    }

    /** Parses a `<`, which starts an autolink or one of [[inlineTags]]. Otherwise it is text. */
    private def angle(i: Int): Int = {
      val autolink = uriAutolink(i)
      if (autolink > 0) return autolink
      val email = emailAutolink(i)
      if (email > 0) return email
      val tag = inlineTag(i)
      if (tag > 0) return tag
      pending.append("&lt;")
      i + 1
    }

    /** Parses an autolink like `<https://w3id.org/linkml>` at [[i]]. Writes it as a link if its
      * scheme is safe, otherwise as text.
      *
      * @return
      *   The index after it, or -1 if there is none
      */
    private def uriAutolink(i: Int): Int = {
      val schemeStart = i + 1
      if (schemeStart >= n || !isAsciiLetter(text.charAt(schemeStart))) return -1
      var j = schemeStart + 1
      while (
        j < n && j - schemeStart < 32 && {
          val c = text.charAt(j)
          isAsciiLetterOrDigit(c) || c == '+' || c == '-' || c == '.'
        }
      ) j += 1
      if (j >= n || text.charAt(j) != ':' || j - schemeStart < 2) return -1
      val scheme = text.substring(schemeStart, j)
      j += 1
      while (
        j < n && {
          val c = text.charAt(j)
          c > ' ' && c != '<' && c != '>' && c != '\u007f'
        }
      ) j += 1
      if (j >= n || text.charAt(j) != '>') return -1
      val uri = text.substring(schemeStart, j)
      if (isSafeScheme(scheme)) {
        pending.append("<a href=\"")
        href(uri, pending)
        pending.append('"').append(external).append('>')
        escape(uri, pending)
        pending.append("</a>")
      } else {
        pending.append("&lt;")
        escape(uri, pending)
        pending.append("&gt;")
      }
      j + 1
    }

    /** Parses an autolink like `<someone@example.org>` at [[i]], and writes it as a `mailto` link.
      *
      * @return
      *   The index after it, or -1 if there is none
      */
    private def emailAutolink(i: Int): Int = {
      var j = i + 1
      while (
        j < n && (isAsciiLetterOrDigit(text.charAt(j)) ||
          ".!#$%&'*+/=?^_`{|}~-".indexOf(text.charAt(j)) >= 0)
      ) j += 1
      if (j == i + 1 || j >= n || text.charAt(j) != '@') return -1
      j += 1
      // Labels of letters, digits and inner hyphens, up to 63 long, separated by dots
      var going = true
      while (going) {
        val start = j
        while (
          j < n && j - start < 63 && (isAsciiLetterOrDigit(text.charAt(j)) || text.charAt(j) == '-')
        ) j += 1
        if (j == start || text.charAt(start) == '-' || text.charAt(j - 1) == '-') return -1
        if (j < n && text.charAt(j) == '.') j += 1 else going = false
      }
      if (j >= n || text.charAt(j) != '>') return -1
      val address = text.substring(i + 1, j)
      pending.append("<a href=\"mailto:")
      href(address, pending)
      pending.append('"').append(external).append('>')
      escape(address, pending)
      pending.append("</a>")
      j + 1
    }

    /** Parses one of [[inlineTags]] at [[i]], like `<sub>` or `</sub>`, or `<br>`. Other tags are
      * text.
      *
      * A closing tag must match a tag that is open. The tags opened after that one are closed
      * first. At most [[MaxDepth]] tags are open at once, so the search for the matching tag is
      * short.
      *
      * @return
      *   The index after it, or -1 if there is none
      */
    private def inlineTag(i: Int): Int = {
      var j = i + 1
      val closing = j < n && text.charAt(j) == '/'
      if (closing) j += 1
      val nameStart = j
      while (j < n && isAsciiLetterOrDigit(text.charAt(j))) j += 1
      val length = j - nameStart
      while (j < n && text.charAt(j) == ' ') j += 1
      val selfClosing = !closing && j < n && text.charAt(j) == '/'
      if (selfClosing) j += 1
      if (j >= n || text.charAt(j) != '>') return -1
      if (length == 2 && text.regionMatches(true, nameStart, "br", 0, 2)) {
        if (closing) return -1
        pending.append("<br />")
        return j + 1
      }
      if (selfClosing) return -1
      var name: String = null
      var t = 0
      while ((name eq null) && t < inlineTags.length) {
        val tag = inlineTags(t)
        if (tag.length == length && text.regionMatches(true, nameStart, tag, 0, length)) name = tag
        t += 1
      }
      if (name eq null) return -1
      if (!closing) {
        if (openTags.length >= MaxDepth) return -1
        pending.append('<').append(name).append('>')
        openTags += name
        tagNumbers += tagsOpened
        tagsOpened += 1
      } else {
        val open = openTags.lastIndexOf(name)
        if (open < 0) return -1
        while (openTags.length > open) {
          pending.append("</").append(openTags.last).append('>')
          openTags.dropRightInPlace(1)
          tagNumbers.dropRightInPlace(1)
        }
      }
      j + 1
    }

    /** Checks whether a bare URL can start at [[i]]. GFM allows it at the start of the text, after
      * whitespace, and after `*`, `_`, `~` and `(`. It can't be in a link's text.
      */
    private def startsBareUrl(i: Int): Boolean =
      (brackets eq null) && (i == 0 || {
        val before = text.charAt(i - 1)
        isWhitespace(before) || before == '*' || before == '_' || before == '~' || before == '('
      })

    /** Parses a bare URL at [[i]], which starts with `http://`, `https://` or `www.`, and writes it
      * as a link. Without a valid domain, the first character is text.
      *
      * The URL ends at whitespace or `<`. As GFM requires, trailing punctuation, an unbalanced `)`
      * and a character reference at the end are not part of the URL.
      */
    private def bareUrl(i: Int): Int = {
      val www = text.startsWith("www.", i)
      val domainStart =
        if (www) i
        else if (text.regionMatches(true, i, "https://", 0, 8)) i + 8
        else if (text.regionMatches(true, i, "http://", 0, 7)) i + 7
        else -1
      if (domainStart < 0) {
        escape(text.charAt(i), pending)
        return i + 1
      }
      var domainEnd = domainStart
      while (
        domainEnd < n && {
          val c = text.charAt(domainEnd)
          isAsciiLetterOrDigit(c) || c == '-' || c == '_' || c == '.' || c >= '\u0080'
        }
      ) domainEnd += 1
      var end = domainEnd
      var opens = 0
      var closes = 0
      while (end < n && !isWhitespace(text.charAt(end)) && text.charAt(end) != '<') {
        if (text.charAt(end) == '(') opens += 1 else if (text.charAt(end) == ')') closes += 1
        end += 1
      }
      // Trailing punctuation is left out, also at the end of the domain, as in `www.example.org.`
      var trimming = true
      while (trimming && end > domainStart) {
        val c = text.charAt(end - 1)
        if ("?!.,:*_~".indexOf(c) >= 0) end -= 1
        else if (c == ')' && closes > opens) {
          closes -= 1
          end -= 1
        } else if (c == ';') {
          var a = end - 2
          while (a > domainStart && isAsciiLetterOrDigit(text.charAt(a))) a -= 1
          if (a < end - 2 && text.charAt(a) == '&') end = a else trimming = false
        } else trimming = false
      }
      if (!isValidDomain(domainStart, Math.min(end, domainEnd))) {
        escape(text.charAt(i), pending)
        return i + 1
      }
      val url = text.substring(i, end)
      pending.append("<a href=\"")
      href(if (www) "http://" + url else url, pending)
      pending.append('"').append(external).append('>')
      escape(url, pending)
      pending.append("</a>")
      end
    }

    /** Parses a bare email address around the `@` at [[i]], and writes it as a `mailto` link, as
      * GFM requires.
      *
      * | Part       | What it is                                                                  |
      * |:-----------|:----------------------------------------------------------------------------|
      * | Local part | Letters, digits, `.`, `_`, `+` and `-` right before the `@`, in [[pending]] |
      * | Domain     | Letters, digits, `-`, `_` and at least one dot. Can't end with `-` or `_`   |
      *
      * A dot at the end of the domain is left out. Without a local part or a domain, the `@` is
      * text.
      */
    private def bareEmail(i: Int): Int = {
      var local = pending.length
      while (local > 0 && isEmailLocal(pending.charAt(local - 1))) local -= 1
      var end = i + 1
      while (
        end < n && {
          val c = text.charAt(end)
          isAsciiLetterOrDigit(c) || c == '-' || c == '_' || c == '.'
        }
      ) end += 1
      while (end > i + 1 && text.charAt(end - 1) == '.') end -= 1
      val domain = text.substring(i + 1, end)
      if (
        local == pending.length || domain.indexOf('.') < 0 || domain.endsWith("-") ||
        domain.endsWith("_")
      ) {
        pending.append('@')
        return i + 1
      }
      val address = pending.substring(local) + "@" + domain
      pending.setLength(local)
      pending.append("<a href=\"mailto:")
      href(address, pending)
      pending.append('"').append(external).append('>')
      escape(address, pending)
      pending.append("</a>")
      end
    }

    private def isEmailLocal(c: Char): Boolean =
      isAsciiLetterOrDigit(c) || c == '.' || c == '_' || c == '+' || c == '-'

    /** Checks whether the text from [[from]] to [[to]] is a valid domain of a bare URL in GFM. It
      * must have at least one dot, no empty segments between dots, and no `_` in the last two
      * segments.
      */
    private def isValidDomain(from: Int, to: Int): Boolean = {
      var dots = 0
      var underscoreInSegment = false
      var underscoreBeforeLast = false
      var segment = 0
      var i = from
      while (i < to) {
        val c = text.charAt(i)
        if (c == '.') {
          if (segment == 0) return false
          dots += 1
          underscoreBeforeLast = underscoreInSegment
          underscoreInSegment = false
          segment = 0
        } else {
          if (c == '_') underscoreInSegment = true
          segment += 1
        }
        i += 1
      }
      dots > 0 && segment > 0 && !underscoreInSegment && !underscoreBeforeLast
    }
  }
}
