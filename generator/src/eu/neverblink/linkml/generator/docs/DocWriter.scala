package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.rdf.io.CharSink

/** Writes the pages of [[DocsGenerator]] in one output format, which is [[Markdown]] or [[Html]].
  *
  * Block methods write headings, paragraphs, lists and tables. Inline methods write into the
  * current heading, list item or table cell.
  *
  * There are three kinds of text, and each method takes one of them:
  *
  * | Kind     | What it is                                         | Written with                |
  * |:---------|:---------------------------------------------------|:----------------------------|
  * | fixed    | Text of the generator, like `, ` or ` (reference)` | [[plain]], labels, headings |
  * | text     | Names and values from the schema, shown as written | [[text]], [[code]]          |
  * | Markdown | Descriptions from the schema, which hold Markdown  | [[paragraph]], [[oneLine]]  |
  *
  * [[Markdown]] doesn't escape fixed text, so fixed text must not contain Markdown syntax such as
  * `*required*`. Use [[startEmphasis]] instead.
  */
trait DocWriter {

  // Blocks

  /** Writes a heading with fixed text. */
  def heading(level: Int, title: String): Unit

  /** Starts a heading. Write its text with the inline methods, then call [[endHeading]]. */
  def startHeading(level: Int): Unit

  def endHeading(): Unit

  /** Writes a paragraph of Markdown from the schema, or of fixed Markdown such as "like
    * `prefix:name`".
    */
  def paragraph(markdown: String): Unit

  /** Writes a notice: a fixed bold label, such as "Deprecated", then Markdown from the schema. */
  def note(label: String, markdown: String): Unit

  /** Writes a code block of [[text]] in [[language]], such as `mermaid` for a diagram. */
  def codeBlock(language: String, text: String): Unit

  // Lists

  /** Writes one item of a bullet list, with a fixed bold label and a fixed value. Call [[endList]]
    * after the last item.
    */
  def item(label: String, value: String): Unit

  /** Starts an item of a bullet list with a fixed bold label, indented by [[depth]] levels. Write
    * its value with the inline methods, then call [[endItem]].
    */
  def startItem(label: String, depth: Int = 0): Unit

  /** Starts an item of a bullet list without a label, indented by [[depth]] levels. Write its text
    * with the inline methods, then call [[endItem]].
    */
  def startNestedItem(depth: Int): Unit

  /** Starts a top-level item of a loose list. The items of a loose list are separated by blank
    * lines and can have several paragraphs (see [[itemParagraph]]). Write the first line with the
    * inline methods, then call [[endItem]].
    */
  def startSpacedItem(): Unit

  /** Starts a new paragraph in the current list item, after its first line. Write it with the
    * inline methods.
    */
  def itemParagraph(): Unit

  /** Starts a list inside the current item, after its paragraphs. Write its items one level deeper.
    * The [[endItem]] of the last nested item also ends the outer item, so don't call it again.
    */
  def startNestedList(): Unit

  def endItem(): Unit

  def endList(): Unit

  // Tables

  /** Writes the header row of a table, with fixed column names. Write the rows with [[startRow]]
    * and end the table with [[endTable]].
    */
  def tableHeader(columns: String*): Unit

  /** Starts a row of a table. Write each cell with the inline methods, separate the cells with
    * [[nextCell]], and end the row with [[endRow]].
    */
  def startRow(): Unit

  def nextCell(): Unit

  def endRow(): Unit

  def endTable(): Unit

  // Inline

  /** Writes fixed text, such as `, ` or ` (reference)`. */
  def plain(text: String): Unit

  /** Writes a name or value from the schema on one line, shown exactly as in the schema. */
  def text(value: String): Unit

  /** Writes the first paragraph of Markdown from the schema on one line, as a summary in a table
    * cell or a list item.
    */
  def oneLine(markdown: String): Unit

  /** Writes all paragraphs of Markdown from the schema in one table cell, with a break between
    * them.
    */
  def allOnOneLine(markdown: String): Unit

  /** Writes [[text]] as inline code, on one line. */
  def code(text: String): Unit

  def number(n: Int): Unit

  /** Writes a link. [[label]] writes its text. [[href]] writes its target into the given sink, as a
    * URL or as a path relative to the current page, such as `../slots/name.md`.
    */
  def link(href: CharSink => Unit)(label: => Unit): Unit

  def startStrong(): Unit

  def endStrong(): Unit

  def startEmphasis(): Unit

  def endEmphasis(): Unit

  /** Writes a short fixed label, such as `required`, that a site can style as a badge. */
  def badge(text: String): Unit
}
