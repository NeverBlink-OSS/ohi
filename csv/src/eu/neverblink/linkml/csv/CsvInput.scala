package eu.neverblink.linkml.csv

import eu.neverblink.linkml.csv.GeneratedCsv.Place
import eu.neverblink.linkml.runtime.{LocalizedText, MultilingualText, PlainText}

import scala.collection.mutable

/** The rows of the files that generated code reads a value from. */
final class CsvInput(val tables: Array[CsvTable], files: Map[String, String]) {
  files.keys.find(f => !tables.exists(_.fileName == f)).foreach(f =>
    throw CsvException(s"$f is not one of the tables: ${tables.map(_.fileName).mkString(", ")}"),
  )

  private val rows: Array[Seq[InRow]] =
    tables.indices.map(i => files.get(tables(i).fileName).fold(Nil)(load(i, _))).toArray

  private val byParent = new Array[Map[Seq[String], Seq[InRow]]](tables.length)
  private val byNumber = new Array[Map[String, InRow]](tables.length)

  private def load(index: Int, text: String): Seq[InRow] = {
    val t = tables(index)
    def fail(line: Int, message: String) =
      throw CsvException(s"${t.fileName}, line $line: $message")
    val lines =
      try CsvText.parse(text)
      catch { case e: CsvException => throw CsvException(s"${t.fileName}: ${e.getMessage}") }
    if (lines.isEmpty) return Nil
    val header = lines.head.cells
    header.groupBy(identity).foreach((name, same) =>
      if (same.length > 1) fail(1, s"there are ${same.length} columns named '$name'"),
    )
    // For each cell of a line, where it goes in the row
    val targets: Array[(InRow, String) => Unit] = header.map { name =>
      val at = if (name eq null) -1 else name.lastIndexOf('@')
      val link = t.links.indexOf(name)
      val column = t.columns.indexOf(name)
      val textColumn = if (at < 0) -1 else t.columns.indexOf(name.substring(0, at))
      if (link >= 0) (r, s) => r.links(link) = s
      else if (t.numberColumn.contains(name)) (r, s) => r.number = s
      else if (column >= 0) (r, s) => r.cells(column) = s
      else if (t.textColumns.contains(textColumn))
        val tag = name.substring(at + 1)
        (r, s) => if (s ne null) r.addText(textColumn, tag, s)
      else if ((name ne null) && t.open.exists(name.startsWith)) (_, _) => ()
      else
        fail(
          1,
          s"unknown column '${if (name eq null) "" else name}'. The columns are: " +
            t.header.mkString(", "),
        )
    }
    val result = lines.tail.collect {
      // With one column, a blank line is a row with an empty cell
      case line if header.length == 1 || line.cells.length > 1 || (line.cells(0) ne null) =>
        if (line.cells.length != header.length)
          fail(line.line, s"${line.cells.length} cells, but the header has ${header.length}")
        val r = new InRow(this, index, line.line)
        targets.indices.foreach(i => targets(i)(r, line.cells(i)))
        r
    }
    val seen = mutable.HashSet.empty[Seq[String]]
    if (t.key != CsvKey.NoKey) result.foreach { r =>
      // A number can be left out if no row refers to it
      if (!r.key.contains(null) && !seen.add(r.key))
        fail(r.line, s"another row has the same key, ${r.key.mkString(", ")}")
    }
    result
  }

  /** The row of a document that is one object. It is empty if the file is missing or has no rows.
    */
  def single(p: Place): InRow = rows(p.table) match {
    case Seq() => new InRow(this, p.table, 1)
    case Seq(r) => r.use()
    case more => more(1).fail("there can be only one row")
  }

  /** The row of a document that is an optional object. */
  def atMostOne(p: Place): Option[InRow] =
    if (rows(p.table).isEmpty) None else Some(single(p))

  /** The rows of a document that is a list or a dict. */
  def all(p: Place): Seq[InRow] = rows(p.table).map(_.use())

  private[csv] def children(table: Int, key: Seq[String]): Seq[InRow] = {
    if (byParent(table) eq null) byParent(table) = rows(table).groupBy(_.links.toSeq)
    byParent(table).getOrElse(key, Nil)
  }

  private[csv] def numbered(table: Int, number: String): Option[InRow] = {
    if (byNumber(table) eq null) byNumber(table) = rows(table).map(r => r.number -> r).toMap
    byNumber(table).get(number)
  }

  /** Checks that the value that was read holds every row and cell of the files. */
  private[csv] def checkAllRead(): Unit = rows.foreach(_.foreach(_.checkRead()))
}

/** A row that generated code reads from. */
final class InRow(in: CsvInput, table: Int, val line: Int) {
  private def spec: CsvTable = in.tables(table)
  private[csv] val cells = new Array[String](spec.columns.size)
  private[csv] val links = new Array[String](spec.links.size)
  private[csv] var number: String = null
  private val texts = new Array[Map[String, String]](spec.columns.size)
  private val read = new Array[Boolean](spec.columns.size)
  private var used = false
  private var reading = false

  private[csv] def addText(column: Int, tag: String, s: String): Unit =
    texts(column) = (if (texts(column) eq null) Map.empty else texts(column)).updated(tag, s)

  private[csv] def key: Seq[String] = spec.key match {
    case CsvKey.RowNumber(_) => Seq(number)
    case CsvKey.Identifier(c) => links.toSeq :+ cells(c)
    case CsvKey.NoKey => Nil
  }

  private[csv] def use(): InRow = {
    used = true
    this
  }

  def fail(message: String): Nothing =
    throw CsvException(s"${spec.fileName}, line $line: $message")

  def bad(column: Int, s: String, expected: String): Nothing =
    fail(s"expected $expected in column '${spec.columns(column)}', but it has '$s'")

  /** Fails because a required slot has no value. */
  def missing(column: Int): Nothing =
    fail(s"column '${spec.columns(column)}' is required, but it is empty")

  /** Fails because a required slot has no rows in its table. */
  def missingRows(p: Place): Nothing =
    fail(s"at least one row for this one is required in ${in.tables(p.table).fileName}")

  /** The text of a cell, or null if it is empty. */
  def cell(column: Int): String = {
    read(column) = true
    cells(column)
  }

  /** The text of a cell that can be in several languages, or null if there is none. */
  def text(column: Int): LocalizedText = {
    val plain = cell(column)
    val byLanguage = texts(column)
    if (byLanguage eq null) { if (plain eq null) null else PlainText(plain) }
    else if (plain ne null)
      fail(s"'${spec.columns(column)}' has text both with and without a language")
    else MultilingualText(byLanguage)
  }

  /** The rows of the objects that this row holds in a child table. */
  def children(p: Place): Seq[InRow] = in.children(p.table, key).map(_.use())

  /** Reads the object in the row with this number, which `column` of this row refers to. */
  def linked[T](column: Int, number: String, p: Place)(read: InRow => T): T =
    in.numbered(p.table, number) match {
      case None =>
        fail(
          s"column '${spec.columns(column)}' refers to row '$number', which is not in " +
            in.tables(p.table).fileName,
        )
      case Some(r) =>
        if (r.reading) r.fail("this object holds itself")
        r.reading = true
        val x = read(r.use())
        r.reading = false
        x
    }

  /** Reads the objects in the rows with these numbers as a dict, by their identifiers. */
  def linkedDict[V](column: Int, numbers: Seq[String], p: Place, idColumn: Int)(
      read: InRow => V,
  ): Map[String, V] = {
    val b = scala.collection.immutable.VectorMap.newBuilder[String, V]
    val seen = mutable.HashSet.empty[String]
    numbers.foreach(linked(column, _, p) { r =>
      val value = read(r)
      val id = r.cell(idColumn)
      if (!seen.add(id)) r.fail(s"there is another object with the identifier '$id'")
      b.addOne(id -> value)
    })
    b.result()
  }

  /** Whether there is any value for the object at `p`, in this row or in child tables. */
  def has(p: Place): Boolean =
    p.columns.exists(c => c >= 0 && ((cells(c) ne null) || (texts(c) ne null))) ||
      p.nested.exists(has) || p.rows.exists(q => in.children(q.table, key).nonEmpty)

  private[csv] def checkRead(): Unit = {
    if (!used) {
      val where =
        if (spec.links.isEmpty) "no row refers to it"
        else {
          val key = spec.links.zip(links).map((name, value) => s"$name = $value").mkString(", ")
          s"there is no object in ${spec.parent.getOrElse("")}.csv for it, with $key"
        }
      fail(s"this row is not part of the document: $where")
    }
    cells.indices.foreach(c =>
      if (!read(c) && ((cells(c) ne null) || (texts(c) ne null)))
        fail(s"column '${spec.columns(c)}' has a value, but objects of this type don't have it"),
    )
  }
}
