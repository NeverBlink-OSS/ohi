package eu.neverblink.linkml.csv

import eu.neverblink.linkml.csv.GeneratedCsv.Place
import eu.neverblink.linkml.runtime.{LocalizedText, MultilingualText, PlainText}

import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer

/** Collects the rows of a value that generated code writes. */
final class CsvOutput(val tables: Array[CsvTable]) {
  private val rows = Array.fill(tables.length)(ArrayBuffer.empty[OutRow])

  /** Adds a row to the table of `p`. `parent` is null for a row without a parent. */
  def row(p: Place, parent: OutRow): OutRow = {
    val table = rows(p.table)
    val r = new OutRow(this, p.table, table.size + 1, parent)
    table.addOne(r)
    r
  }

  def files(): Seq[(String, String)] =
    tables.indices.collect {
      // The table of a single object has no file if the object has no columns
      case i if rows(i).nonEmpty && tables(i).header.nonEmpty =>
        tables(i).fileName -> text(tables(i), rows(i))
    }

  private def text(t: CsvTable, rows: ArrayBuffer[OutRow]): String = {
    checkKeys(t, rows)
    val languages = t.columns.indices.map(c =>
      if (!t.textColumns.contains(c)) Nil
      else rows.iterator.flatMap(_.languages(c).keysIterator).toSeq.distinct.sorted,
    )
    val sb = new java.lang.StringBuilder
    CsvText.writeRow(
      t.links ++ t.numberColumn ++ t.columns.zip(languages).flatMap((name, tags) =>
        name +: tags.map(tag => s"$name@$tag"),
      ),
      sb,
    )
    rows.foreach { r =>
      val links = if (r.parent eq null) Nil else r.parent.key
      CsvText.writeRow(
        links ++ t.numberColumn.map(_ => r.number.toString) ++
          t.columns.indices.flatMap(c =>
            r.cells(c) +: languages(c).map(tag => r.languages(c).getOrElse(tag, null)),
          ),
        sb,
      )
    }
    sb.toString
  }

  private def checkKeys(t: CsvTable, rows: ArrayBuffer[OutRow]): Unit = t.key match {
    case CsvKey.Identifier(_) =>
      val seen = mutable.HashSet.empty[Seq[String]]
      rows.foreach(r =>
        if (!seen.add(r.key))
          throw CsvException(s"${t.name} would have two rows with the key ${r.key.mkString(", ")}"),
      )
    case _ =>
  }
}

/** A row that generated code writes to. */
final class OutRow(out: CsvOutput, table: Int, val number: Int, val parent: OutRow) {
  private def spec: CsvTable = out.tables(table)
  private[csv] val cells = new Array[String](spec.columns.size)
  private val texts = new Array[Map[String, String]](spec.columns.size)

  private var written = 0

  private[csv] def languages(column: Int): Map[String, String] =
    if (texts(column) eq null) Map.empty else texts(column)

  /** The values of the links of a child of this row. */
  private[csv] def key: Seq[String] = spec.key match {
    case CsvKey.RowNumber(_) => Seq(number.toString)
    case CsvKey.Identifier(c) => (if (parent eq null) Nil else parent.key) :+ cells(c)
    case CsvKey.NoKey => Nil
  }

  private def fail(message: String): Nothing =
    throw CsvException(s"This value can't be written as CSV. In ${spec.name}: $message")

  def set(column: Int, text: String): Unit = {
    cells(column) = text
    if (text ne null) written += 1
  }

  def list(column: Int, items: Iterable[String]): Unit = set(column, CsvText.joinList(items))

  def text(column: Int, x: LocalizedText): Unit = x match {
    case PlainText(s) => set(column, s)
    case MultilingualText(m) =>
      texts(column) = m
      written += 1
  }

  /** Adds a row for an object in a child table. */
  def child(p: Place): OutRow = {
    written += 1
    out.row(p, this)
  }

  /** Adds a row for an object that this row refers to by its number. */
  def linked(p: Place): OutRow = out.row(p, null)

  /** Writes an optional object in this row. An empty one can't be told apart from none. */
  inline def optional(slot: String)(inline write: Unit): Unit = {
    val before = valueCount
    write
    if (valueCount == before) emptyObject(slot)
  }

  /** How many cells and child rows this row has. */
  def valueCount: Int = written

  def emptyObject(slot: String): Nothing =
    fail(s"'$slot' is an object with no values, which would be read as no object")

  /** Fails because an empty cell would be read as the default value of the slot. */
  def notDefault(slot: String): Nothing =
    fail(s"'$slot' is empty, which would be read as its default value")

  /** Writes the key of a dict entry over the identifier of its object. The two can be spelled
    * differently, such as a CURIE and its URI. `canonical` reads and writes the key as an
    * identifier.
    */
  def dictKey(column: Int, key: String, canonical: String => String): Unit =
    if (cells(column) != key) {
      if (canonical(key) != cells(column))
        fail(s"the object with the key '$key' has another identifier, '${cells(column)}'")
      cells(column) = key
    }

  /** Fails because the text of a slot with several possible types is read as another type. */
  def ambiguous(text: String): Nothing =
    fail(s"'$text' would be read as a value of another type of the union")
}
