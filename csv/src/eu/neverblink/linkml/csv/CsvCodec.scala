package eu.neverblink.linkml.csv

import eu.neverblink.linkml.runtime.PrefixMap

/** Encodes values of `T` as a set of CSV files, and decodes them back. */
abstract class CsvCodec[T] {

  /** The tables that a value can have rows in. The first has the document's own rows. */
  def tables: Seq[CsvTable]

  /** Returns the files, as (file name, content) pairs. Tables without rows have no file.
    *
    * @throws CsvException
    *   if reading the files would give a different value
    */
  def encode(x: T, prefixes: PrefixMap = PrefixMap.empty): Seq[(String, String)]

  /** Reads a value from files by name. A table whose file is missing has no rows.
    *
    * @throws CsvException
    *   if the files don't hold a valid value, or have a file, column, row or cell that the value
    *   has no place for
    */
  def decode(files: Map[String, String], prefixes: PrefixMap = PrefixMap.empty): T
}

/** A table of a [[CsvCodec]].
  *
  * @param name
  *   the name of the file without `.csv`
  * @param columns
  *   the columns that hold slots
  * @param key
  *   how the rows of other tables refer to a row of this one
  * @param links
  *   the columns with the key of the parent row, in the order of its key columns
  * @param parent
  *   the name of the table that [[links]] refers to
  * @param textColumns
  *   the indexes of [[columns]] with text that can be in several languages. Such a column, `label`,
  *   holds text without a language, and `label@en` the English text.
  * @param open
  *   prefixes of columns that aren't in this table but are allowed and ignored, because the class
  *   allows extra slots. `""` allows every column.
  */
final case class CsvTable(
    name: String,
    columns: Seq[String],
    key: CsvKey = CsvKey.NoKey,
    links: Seq[String] = Nil,
    parent: Option[String] = None,
    textColumns: Set[Int] = Set.empty,
    open: Seq[String] = Nil,
) {
  def fileName: String = s"$name.csv"

  /** The columns of the file, without those for languages. */
  def header: Seq[String] = links ++ numberColumn ++ columns

  private[csv] def numberColumn: Option[String] = key match {
    case CsvKey.RowNumber(column) => Some(column)
    case _ => None
  }
}

/** The key of the rows of a [[CsvTable]]. */
enum CsvKey {

  /** Nothing refers to a row of this table. */
  case NoKey

  /** The identifier of the object, in the column with this index, with the links to the parent. */
  case Identifier(column: Int)

  /** A column with a number that the codec gives to each row. Any unique text can be read. */
  case RowNumber(column: String)
}
