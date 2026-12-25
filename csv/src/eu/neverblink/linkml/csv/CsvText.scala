package eu.neverblink.linkml.csv

import scala.collection.mutable.ArrayBuffer

/** CSV data that can't be read, or a value that can't be written as CSV. */
final class CsvException(message: String) extends RuntimeException(message)

/** Reads and writes the text of one CSV file, as RFC 4180 describes it.
  *
  * An empty cell is null. An empty cell in quotes, `""`, is the empty string, as in PostgreSQL.
  */
object CsvText {

  /** A row of cells.
    *
    * @param line
    *   the line of the file that the row starts on, from 1
    */
  final case class Row(line: Int, cells: Array[String])

  /** Reads all rows, with the header as the first. A blank line is a row with one null cell. */
  def parse(text: String): Seq[Row] = {
    val rows = ArrayBuffer.empty[Row]
    val cells = ArrayBuffer.empty[String]
    val length = text.length
    // Spreadsheets often start a file with a byte order mark
    var i = if (length > 0 && text.charAt(0) == '\uFEFF') 1 else 0
    var line = 1
    var rowLine = 1

    def quoted(): String = {
      val start = line
      val sb = new java.lang.StringBuilder
      i += 1
      var open = true
      while (open) {
        if (i >= length) throw CsvException(s"Line $start: a quoted cell is not closed")
        val c = text.charAt(i)
        if (c != '"') {
          if (c == '\n') line += 1
          sb.append(c)
          i += 1
        } else if (i + 1 < length && text.charAt(i + 1) == '"') {
          sb.append('"')
          i += 2
        } else {
          open = false
          i += 1
        }
      }
      if (i < length && !isEnd(text.charAt(i)))
        throw CsvException(s"Line $line: there is text after the closing quote of a cell")
      sb.toString
    }

    while (i < length) {
      val cell =
        if (text.charAt(i) == '"') quoted()
        else {
          val start = i
          while (i < length && !isEnd(text.charAt(i))) i += 1
          if (i == start) null else text.substring(start, i)
        }
      cells.addOne(cell)
      if (i < length && text.charAt(i) == ',') {
        i += 1
        // A comma at the end of the file is followed by an empty cell
        if (i == length) cells.addOne(null)
      } else if (i < length) {
        i += (if (text.startsWith("\r\n", i)) 2 else 1)
        line += 1
        rows.addOne(Row(rowLine, cells.toArray))
        cells.clear()
        rowLine = line
      }
    }
    if (cells.nonEmpty) rows.addOne(Row(rowLine, cells.toArray))
    rows.toSeq
  }

  private def isEnd(c: Char): Boolean = c == ',' || c == '\n' || c == '\r'

  /** Appends a row of cells and a line break. */
  def writeRow(cells: Iterable[String], out: java.lang.StringBuilder): Unit = {
    var first = true
    cells.foreach { cell =>
      if (!first) out.append(',')
      first = false
      if (cell ne null) {
        if (cell.isEmpty || cell.exists(c => isEnd(c) || c == '"') || cell.charAt(0) == '\uFEFF')
          out.append('"').append(cell.replace("\"", "\"\"")).append('"')
        else out.append(cell)
      }
    }
    out.append('\n')
  }

  /** Writes the items of a list as one cell, separated by `|`. A `|` or `\` in an item gets a `\`
    * before it. An empty list is an empty cell, and a list of one empty string is `""`.
    */
  def joinList(items: Iterable[String]): String =
    if (items.isEmpty) null
    else items.map(_.replace("\\", "\\\\").replace("|", "\\|")).mkString("|")

  /** Reads the items that [[joinList]] wrote. A `\` before any other character is kept, so that a
    * file written by hand can have it without escaping.
    */
  def splitList(cell: String): Seq[String] =
    if (cell eq null) Nil
    else {
      val items = Seq.newBuilder[String]
      val sb = new java.lang.StringBuilder
      var i = 0
      while (i < cell.length) {
        val c = cell.charAt(i)
        val next = if (i + 1 < cell.length) cell.charAt(i + 1) else ' '
        if (c == '\\' && (next == '\\' || next == '|')) {
          sb.append(next)
          i += 1
        } else if (c == '|') {
          items.addOne(sb.toString)
          sb.setLength(0)
        } else sb.append(c)
        i += 1
      }
      items.addOne(sb.toString).result()
    }
}
