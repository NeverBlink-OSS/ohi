package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.rdf.io.CharSink

/** Writes the pages of [[DocsGenerator]] in one output format: [[Markdown]] or [[Html]].
  *
  * Block methods write headings, paragraphs, lists and tables. Inline methods write into the
  * current heading, list item or table cell.
  *
  * Text comes in three kinds, and each method says which one it takes:
  *
  * | Kind     | What it is                                         | Written with                |
  * |:---------|:---------------------------------------------------|:----------------------------|
  * | fixed    | Text of the generator, like `, ` or ` (reference)` | [[plain]], labels, headings |
  * | text     | Names and values from the schema, shown as written | [[text]], [[code]]          |
  * | Markdown | Descriptions from the schema, with Markdown in it  | [[paragraph]], [[oneLine]]  |
  *
  * [[Markdown]] writes fixed text as it is, so fixed text must not form Markdown syntax, like
  * `*required*`. Use [[startEmphasis]] for that. Other formats escape fixed text as they need.
  */
trait DocWriter {

  // Blocks

  /** A heading with fixed text. */
  def heading(level: Int, title: String): Unit

  /** Start a heading. Write its text with the inline methods, then call [[endHeading]]. */
  def startHeading(level: Int): Unit

  def endHeading(): Unit

  /** A paragraph of Markdown from the schema, or of fixed Markdown such as "like `prefix:name`". */
  def paragraph(markdown: String): Unit

  /** A notice that starts with a fixed bold label, such as "Deprecated", followed by Markdown from
    * the schema.
    */
  def note(label: String, markdown: String): Unit

  /** A code block of [[text]] in [[language]], such as `mermaid` for a diagram. */
  def codeBlock(language: String, text: String): Unit

  // Lists

  /** One item of a bullet list, as a fixed bold label and a fixed value. Call [[endList]] after the
    * last item.
    */
  def item(label: String, value: String): Unit

  /** Start an item of a bullet list with a fixed bold label, indented by [[depth]] levels. Write
    * its value with the inline methods, then call [[endItem]].
    */
  def startItem(label: String, depth: Int = 0): Unit

  /** Start an item of a bullet list without a label, indented by [[depth]] levels. Write its text
    * with the inline methods, then call [[endItem]].
    */
  def startNestedItem(depth: Int): Unit

  /** Start a top-level item of a loose list, whose items are separated by blank lines and can have
    * paragraphs of their own (see [[itemParagraph]]). Write its first line with the inline methods,
    * then call [[endItem]].
    */
  def startSpacedItem(): Unit

  /** Start a new paragraph in the current list item, after its first line. Write it with the inline
    * methods.
    */
  def itemParagraph(): Unit

  /** Start a list inside the current item, after its paragraphs. Write its items one level deeper.
    * The [[endItem]] of the last of them also ends the outer item, so don't call it again.
    */
  def startNestedList(): Unit

  def endItem(): Unit

  def endList(): Unit

  // Tables

  /** The header row of a table, with fixed column names. Write the rows with [[startRow]] and end
    * the table with [[endTable]].
    */
  def tableHeader(columns: String*): Unit

  /** Start a row of a table. Write each cell with the inline methods, separate the cells with
    * [[nextCell]], and end the row with [[endRow]].
    */
  def startRow(): Unit

  def nextCell(): Unit

  def endRow(): Unit

  def endTable(): Unit

  // Inline

  /** Fixed text, such as `, ` or ` (reference)`. */
  def plain(text: String): Unit

  /** A name or value from the schema, shown exactly as written, on one line. */
  def text(value: String): Unit

  /** The first paragraph of Markdown from the schema, on one line, as a summary in a table cell or
    * a list item.
    */
  def oneLine(markdown: String): Unit

  /** All paragraphs of Markdown from the schema in one table cell, with a break between them. */
  def allOnOneLine(markdown: String): Unit

  /** [[text]] as inline code, on one line. */
  def code(text: String): Unit

  def number(n: Int): Unit

  /** A link with the text that [[label]] writes. [[href]] writes the link's target to the sink it
    * gets: a URL, or a path relative to the current page, such as `../slots/name.md`.
    */
  def link(href: CharSink => Unit)(label: => Unit): Unit

  def startStrong(): Unit

  def endStrong(): Unit

  def startEmphasis(): Unit

  def endEmphasis(): Unit

  /** A short fixed label, such as `required`, that a site can style as a badge. */
  def badge(text: String): Unit
}
