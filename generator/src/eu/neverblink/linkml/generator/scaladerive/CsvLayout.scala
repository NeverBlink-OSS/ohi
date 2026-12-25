package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaModel
import eu.neverblink.linkml.generator.scala.ScalaModel.*

import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer

/** The CSV tables that hold a document, and where each slot goes. No cell holds JSON:
  *   - A slot with one scalar, enum value or reference is a column.
  *   - A slot with a list of these is a column with the items separated by `|`.
  *   - A slot with one object has a column for each slot of the object, such as `address.city`.
  *   - A slot with several objects is a table of its own, such as `persons.addresses`. Its rows
  *     have the key of the row that holds them.
  *   - Objects of a class that can hold itself, directly or not, are in one table for the class, as
  *     there is no limit to how deep they go. The slot has their row numbers.
  *   - A class with a type designator has the columns of all the classes that a value can be.
  *   - Text in several languages has a column for each language, such as `label@en`.
  *
  * The only structured text left is in slots with the range `linkml:Any`, as the schema doesn't say
  * what their values hold. Such a cell is YAML.
  *
  * The key of a row is its identifier, with the key of the row that holds it, as a `key` slot is
  * unique only there. Objects without an identifier are numbered if other rows refer to them.
  *
  * @param tables
  *   the tables, with the document's own first
  * @param root
  *   the place of the document's objects
  * @param places
  *   every place, by its [[CsvLayout.Place.id]]
  */
private[scaladerive] final case class CsvLayout(
    tables: Seq[CsvLayout.Table],
    root: CsvLayout.Place,
    places: Seq[CsvLayout.Place],
)

private[scaladerive] object CsvLayout {

  /** A schema that has no CSV layout, and why. */
  final class Unsupported(why: String) extends RuntimeException(why)

  /** How a field is stored. */
  enum Kind {

    /** A column with one value. */
    case Cell

    /** A column with a list. */
    case Items

    /** A column for text in several languages. */
    case Text

    /** Columns in the same row, for an object. */
    case Nested

    /** Rows in a child table, for objects. */
    case Rows

    /** Rows in a child table with one column, for values that can't be in a list cell. */
    case Values

    /** A column with row numbers, for objects of a class that can hold itself. */
    case Linked

    def hasColumn: Boolean = this match {
      case Cell | Items | Text | Linked => true
      case _ => false
    }
  }

  /** A field and how it is stored.
    *
    * @param column
    *   the index of its column in [[Place.columns]], if its kind has one
    * @param place
    *   the index of its place in [[Place.nested]], [[Place.rows]] or [[Place.linked]], if its kind
    *   has one
    */
  final case class Slot(field: Field, kind: Kind, column: Int, place: Int)

  final class Table(val name: String, val parent: Option[Table], val id: Option[Int]) {
    val columns: ArrayBuffer[String] = ArrayBuffer.empty
    val textColumns: mutable.LinkedHashSet[Int] = mutable.LinkedHashSet.empty
    val open: mutable.LinkedHashSet[String] = mutable.LinkedHashSet.empty

    /** Whether other tables have links to this one. */
    var hasChildren = false

    /** Whether the table has one row, for a document that is one object. */
    var single = false

    /** Whether slots refer to the rows by number. */
    var linked = false

    def column(name: String): Int = columns.indexOf(name) match {
      case -1 =>
        columns.addOne(name)
        columns.size - 1
      case i => i
    }

    /** The name of the column with row numbers, if the table has one. */
    def number: Option[String] =
      Option.when(linked || (!single && (columns.isEmpty || (hasChildren && id.isEmpty))))(
        free("_row"),
      )

    /** The names of the columns with the key of the parent row. */
    def links: Seq[String] = parent.toSeq.flatMap(_.keyNames).map(free)

    /** The names that children give to the columns of this table's key. */
    private def keyNames: Seq[String] = number match {
      case Some(n) => Seq(s"$name.$n")
      case None => id.toSeq.flatMap(i => links :+ s"$name.${columns(i)}")
    }

    private def free(name: String): String =
      Iterator.iterate(name)(_.concat("_")).find(!columns.contains(_)).get
  }

  /** Where a class is stored. See `GeneratedCsv.Place`. */
  final class Place(val id: Int, val table: Table) {
    var columns: Seq[Int] = Nil
    val nested: ArrayBuffer[Place] = ArrayBuffer.empty
    val rows: ArrayBuffer[Place] = ArrayBuffer.empty
    val linked: ArrayBuffer[Place] = ArrayBuffer.empty
  }
}

/** Finds the [[CsvLayout]] of the documents of `model`. */
private[scaladerive] final class CsvLayoutBuilder(model: ScalaModel) {
  import CsvLayout.*

  private def fail(why: String): Nothing = throw Unsupported(why)

  // --- What a type is ---

  private def isObject(v: ValueType): Boolean = v match {
    case ValueType.Impl(_) | ValueType.Interface(_) => true
    case _ => false
  }

  def classOf(v: ValueType): ClassDef = v match {
    case ValueType.Impl(n) => model.classByImpl(n)
    case ValueType.Interface(n) => model.classByName(n)
    case _ => throw IllegalArgumentException(s"$v is not a class")
  }

  def members(c: ClassDef): Seq[ValueType] = c.designator match {
    case Some(d) => d.members.map(m => ValueType.Impl(m._1))
    case None => fail(s"'${c.name}' is abstract and has no type designator")
  }

  private def children(v: ValueType): Seq[ValueType] = v match {
    case ValueType.Impl(_) =>
      classOf(v).fields.map(_.valueType.dealiased).filter(isObject)
    case ValueType.Interface(_) => members(classOf(v))
    case _ => Nil
  }

  private val recursive = mutable.HashMap.empty[ValueType, Boolean]

  /** Whether an object of type `v` can hold another one. */
  private def isRecursive(v: ValueType): Boolean = recursive.getOrElseUpdate(
    v, {
      val seen = mutable.HashSet.empty[ValueType]
      val todo = mutable.Queue.from(children(v))
      while (todo.nonEmpty && !seen.contains(v)) {
        val t = todo.dequeue()
        if (seen.add(t)) todo.enqueueAll(children(t))
      }
      seen.contains(v)
    },
  )

  /** Whether a value can be anything, so that its text can't be told from that of other types. */
  private def isAny(v: ValueType): Boolean = v match {
    case ValueType.Scalar(Builtin.Any | Builtin.Unknown(_), _) => true
    case _ => false
  }

  private def kindOf(f: Field): Kind = {
    val v = f.valueType.dealiased
    val single = f.wrapper.shape match {
      case Shape.One | Shape.Opt => true
      case _ => false
    }
    v match {
      case _ if isObject(v) =>
        if (isRecursive(v)) Kind.Linked else if (single) Kind.Nested else Kind.Rows
      case ValueType.Scalar(Builtin.Unknown(base), _) if base != "Unknown" && base != "LinkmlAny" =>
        fail(s"the slot '${f.key}' has values of the unknown type '$base'")
      case ValueType.Scalar(Builtin.Text, _) => if (single) Kind.Text else Kind.Values
      case _ if isAny(v) => if (single) Kind.Cell else Kind.Values
      case ValueType.Union(members, _) =>
        if (members.exists(m => isAny(m) || m == ValueType.Scalar(Builtin.Text)))
          fail(s"the slot '${f.key}' has a union with text in several languages or any value")
        if (single) Kind.Cell else Kind.Items
      case _ => if (single) Kind.Cell else Kind.Items
    }
  }

  private val slotsOfClass = mutable.HashMap.empty[ClassDef, Seq[Slot]]

  /** Returns how each field of a case class is stored. */
  def slots(c: ClassDef): Seq[Slot] = slotsOfClass.getOrElseUpdate(
    c, {
      var columns, nested, rows, linked = 0
      c.fields.map { f =>
        val kind = kindOf(f)
        if (f.key.contains('.') || f.key.contains('@'))
          fail(s"the name of the slot '${f.key}' has a '.' or '@', which column names use")
        val column = if (kind.hasColumn) { columns += 1; columns - 1 }
        else -1
        val place = kind match {
          case Kind.Nested => nested += 1; nested - 1
          case Kind.Rows | Kind.Values => rows += 1; rows - 1
          case Kind.Linked => linked += 1; linked - 1
          case _ => -1
        }
        Slot(f, kind, column, place)
      }
    },
  )

  /** Returns the identifier of a class, if each object has one that a column can hold. */
  def idField(v: ValueType): Option[Field] =
    classOf(v).idField.filter(f => f.wrapper == Wrapper.Plain && kindOf(f) == Kind.Cell)

  // --- Tables and places ---

  private val tables = ArrayBuffer.empty[Table]
  private val tableByPath = mutable.HashMap.empty[(Option[Table], String), Table]
  private val places = ArrayBuffer.empty[Place]

  private def newTable(path: String, parent: Option[Table], id: Option[String]): Table = {
    // Some file systems don't tell upper and lower case apart
    val name = Iterator.iterate(path)(_.concat("_"))
      .find(n => !tables.exists(_.name.equalsIgnoreCase(n))).get
    val t = Table(name, parent, id.map(_ => 0))
    // The identifier is the first column, wherever the slot is in the class
    id.foreach(t.column)
    tables.addOne(t)
    t
  }

  private def newPlace(table: Table): Place = {
    val p = Place(places.size, table)
    places.addOne(p)
    p
  }

  /** Returns the table for the objects of the slot at `path` in `parent`. Slots with the same name
    * in the classes that a value can be share a table.
    */
  private def childTable(parent: Table, path: String, id: Option[String]): Table = {
    val t = tableByPath.getOrElseUpdate(
      (Some(parent), path), {
        val prefix = if (parent.single) "" else s"${parent.name}."
        newTable(s"$prefix$path", Some(parent), id)
      },
    )
    if (t.id.map(t.columns(_)) != id)
      fail(s"the classes with the slot '$path' have objects with different identifiers in it")
    parent.hasChildren = true
    t
  }

  private val placeOfClass = mutable.HashMap.empty[ValueType, Place]

  /** Returns the place in the class's own table, for a class that can hold itself. */
  private def classPlace(v: ValueType): Place = placeOfClass.get(v) match {
    case Some(p) => p
    case None =>
      val t = newTable(classOf(v).linkmlName, None, None)
      t.linked = true
      val p = newPlace(t)
      // Before its slots, as they can refer to it
      placeOfClass(v) = p
      fill(p, v, "")
      p
  }

  /** Sets the columns and places of `v`, whose columns start with `prefix`. */
  private def fill(p: Place, v: ValueType, prefix: String): Unit = {
    val c = classOf(v)
    val t = p.table
    v match {
      case ValueType.Interface(_) =>
        // Before the columns, as it fails if there is no designator
        val types = members(c)
        val id = idField(v)
        p.columns = Seq(
          t.column(s"$prefix${c.designator.get.key}"),
          id.fold(-1)(f => t.column(s"$prefix${f.key}")),
        )
        types.foreach { m =>
          val q = newPlace(t)
          p.nested.addOne(q)
          fill(q, m, prefix)
        }
      case _ =>
        if (c.extraSlotsAllowed) t.open.add(prefix)
        val columns = Seq.newBuilder[Int]
        slots(c).foreach { s =>
          val name = s"$prefix${s.field.key}"
          val fv = s.field.valueType.dealiased
          if (s.kind.hasColumn) {
            val column = t.column(name)
            columns.addOne(column)
            if (s.kind == Kind.Text) t.textColumns.add(column)
          }
          s.kind match {
            case Kind.Nested =>
              val q = newPlace(t)
              p.nested.addOne(q)
              fill(q, fv, s"$name.")
            case Kind.Rows =>
              val q = newPlace(childTable(t, name, idField(fv).map(_.key)))
              p.rows.addOne(q)
              fill(q, fv, "")
            case Kind.Values =>
              val q = newPlace(childTable(t, name, None))
              p.rows.addOne(q)
              q.columns = Seq(q.table.column("value"))
              if (!isAny(fv)) q.table.textColumns.add(q.columns.head)
            case Kind.Linked => p.linked.addOne(classPlace(fv))
            case _ =>
          }
        }
        p.columns = columns.result()
    }
  }

  /** Returns the layout of a document.
    *
    * @param root
    *   the type of the objects in the document
    * @param single
    *   whether the document is one object, not a list or a dict
    * @throws CsvLayout.Unsupported
    *   if the document can't be stored in tables
    */
  def build(root: ValueType, single: Boolean): CsvLayout = {
    val id = if (single) None else idField(root).map(_.key)
    val t = newTable(classOf(root).linkmlName, None, id)
    t.single = single
    val p = newPlace(t)
    fill(p, root, "")
    CsvLayout(tables.toSeq, p, places.toSeq)
  }
}
