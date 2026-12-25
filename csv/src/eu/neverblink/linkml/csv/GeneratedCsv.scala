package eu.neverblink.linkml.csv

import eu.neverblink.linkml.runtime.*

/** The parts of a CSV codec that don't depend on the classes. Only generated code calls this. */
object GeneratedCsv {

  /** Where a class is stored: the methods of a class are the same wherever it is used, and get the
    * columns from here.
    *
    * @param table
    *   the index of the table
    * @param columns
    *   the column of each field that has one. For a class with a type designator, the column of the
    *   designator, and of the identifier or -1.
    * @param nested
    *   the places of objects that are in the same row. For a class with a type designator, one for
    *   each class that a value can be.
    * @param rows
    *   the places of objects that have their own row in a child table
    * @param linked0
    *   the places of objects of a class that can hold itself. A column has their row numbers.
    */
  final class Place(
      val table: Int,
      val columns: Array[Int],
      val nested: Array[Place],
      val rows: Array[Place],
      linked0: => Array[Place],
  ) {
    lazy val linked: Array[Place] = linked0
  }

  final class Of[T](
      override val tables: Seq[CsvTable],
      write: (T, CsvOutput, PrefixMap) => Unit,
      read: (CsvInput, PrefixMap) => T,
  ) extends CsvCodec[T] {
    override def encode(x: T, prefixes: PrefixMap): Seq[(String, String)] = {
      val out = new CsvOutput(tables.toArray)
      write(x, out, prefixes)
      out.files()
    }

    override def decode(files: Map[String, String], prefixes: PrefixMap): T = {
      val in = new CsvInput(tables.toArray, files)
      val x = read(in, prefixes)
      in.checkAllRead()
      x
    }
  }

  // --- Values to text ---

  def writeDouble(x: Double): String =
    if (x.isNaN) "NaN"
    else if (x.isInfinite) { if (x > 0) "INF" else "-INF" }
    else x.toString

  def writeFloat(x: Float): String =
    if (x.isNaN || x.isInfinite) writeDouble(x.toDouble) else x.toString

  /** The text of a [[LinkmlAny]] is YAML and ends with a line break, which a cell doesn't need. */
  def writeAny(x: LinkmlAny): String = x.value.stripSuffix("\n")

  // --- Text to values ---

  def readInt(s: String, r: InRow, column: Int): Int =
    s.toIntOption.getOrElse(r.bad(column, s, "an integer"))

  def readDouble(s: String, r: InRow, column: Int): Double = s match {
    case "NaN" => Double.NaN
    case "INF" => Double.PositiveInfinity
    case "-INF" => Double.NegativeInfinity
    case _ =>
      decimalOrNull(s) match {
        case null => r.bad(column, s, "a number")
        case d => d.toDouble
      }
  }

  def readFloat(s: String, r: InRow, column: Int): Float = s match {
    case "NaN" | "INF" | "-INF" => readDouble(s, r, column).toFloat
    case _ =>
      decimalOrNull(s) match {
        case null => r.bad(column, s, "a number")
        case d => d.toFloat
      }
  }

  def readDecimal(s: String, r: InRow, column: Int): BigDecimal = decimalOrNull(s) match {
    case null => r.bad(column, s, "a number")
    case d => d
  }

  private def decimalOrNull(s: String): BigDecimal =
    try BigDecimal.exact(s)
    catch { case _: NumberFormatException => null }

  // Whether text can be read as each type, for the types that a union tries first
  def isInt(s: String): Boolean = s.toIntOption.isDefined
  def isBigDecimal(s: String): Boolean = decimalOrNull(s) ne null
  def isFloat(s: String): Boolean = isDouble(s)
  def isDouble(s: String): Boolean =
    s == "NaN" || s == "INF" || s == "-INF" || (decimalOrNull(s) ne null)
  def isBoolean(s: String): Boolean = s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false")

  /** Spreadsheets write `TRUE` and `FALSE`. */
  def readBoolean(s: String, r: InRow, column: Int): Boolean =
    if (isBoolean(s)) s.equalsIgnoreCase("true") else r.bad(column, s, "true or false")

  def readAny(s: String): LinkmlAny = LinkmlAny(s.concat("\n"))

  /** Makes a map of the objects in `rows`, by the text of their identifier. */
  def dict[V](rows: Seq[InRow], idColumn: Int)(read: InRow => V): Map[String, V] = {
    val b = scala.collection.immutable.VectorMap.newBuilder[String, V]
    val seen = scala.collection.mutable.HashSet.empty[String]
    rows.foreach { r =>
      val value = read(r)
      val id = r.cell(idColumn)
      if (!seen.add(id)) r.fail(s"there is another object with the identifier '$id'")
      b.addOne(id -> value)
    }
    b.result()
  }
}
