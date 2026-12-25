package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import eu.neverblink.linkml.generator.scaladerive.CsvLayout.{Kind, Place, Slot, Table}

import scala.collection.mutable

/** Generates a codec that stores a whole document as a set of CSV files, as plain Scala.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  *
  * Nested objects get columns or tables of their own, not JSON in a cell: see [[CsvLayout]]. The
  * codec reports a value that the files can't hold as an error, so that nothing is lost silently.
  *
  * A schema without a tree root gets no codec, nor does one with an abstract class without a type
  * designator. A comment in the object states the reason.
  */
final case class CsvCodecDerivation() extends Derivation {

  override def files(model: ScalaModel): Seq[(String, String)] = {
    val name = CsvCodecDerivation.objectName(model)
    Seq(s"$name.scala" -> CsvCodecWriter(model, name).write())
  }
}

object CsvCodecDerivation {

  /** Returns the name of the object with the codec, such as `MetaCsv`. */
  def objectName(model: ScalaModel): String = Derivation.objectName(model, "Csv")
}

/** Writes the source of the object with the CSV codec of the documents of `model`. */
private final class CsvCodecWriter(model: ScalaModel, objectName: String) {
  private val layouts = CsvLayoutBuilder(model)

  private def lit(s: String): String = ScalaGenerator.scalaStringLiteral(s)

  private val methods = new java.lang.StringBuilder(1 << 14)
  private val requested = mutable.HashSet.empty[String]
  private val pending = mutable.Queue.empty[() => String]

  /** Returns `name`, the name of a method that `body` writes, and writes it once. */
  private def method(name: String)(body: => String): String = {
    if (requested.add(name)) pending.enqueue(() => body)
    name
  }

  // --- Scalars ---

  /** Returns the expression of the text of `x`, a scalar of type `v`. */
  private def textOf(v: ValueType, x: String): String = v match {
    case ValueType.Scalar(s, _) =>
      s match {
        case Builtin.Str | Builtin.NcName => x
        case Builtin.Int32 | Builtin.Bool | Builtin.Decimal => s"$x.toString"
        case Builtin.Float32 => s"CGen.writeFloat($x)"
        case Builtin.Float64 => s"CGen.writeDouble($x)"
        case Builtin.Any | Builtin.Unknown(_) => s"CGen.writeAny($x)"
        case Builtin.UriOrCurie => s"UriOrCurie.compacted($x, prefixes)"
        case Builtin.Uri | Builtin.Curie => s"$x.original"
        case Builtin.Date | Builtin.Time | Builtin.DateTime => s"$x.value"
        case Builtin.Text => throw IllegalStateException("Text can need several columns")
      }
    case ValueType.Ref(_) => s"$x.value"
    case ValueType.Enum(n) => s"${enumText(n)}($x)"
    case u: ValueType.Union => s"${unionText(u)}($x, r, prefixes)"
    case _ => throw IllegalStateException(s"$v is not a scalar")
  }

  /** Returns the expression that reads the text `s`, from `column` of row `r`, as a `v`. */
  private def parse(v: ValueType, s: String, column: String): String = v match {
    case ValueType.Scalar(b, _) =>
      b match {
        case Builtin.Str | Builtin.NcName => s
        case Builtin.Int32 => s"CGen.readInt($s, r, $column)"
        case Builtin.Bool => s"CGen.readBoolean($s, r, $column)"
        case Builtin.Decimal => s"CGen.readDecimal($s, r, $column)"
        case Builtin.Float32 => s"CGen.readFloat($s, r, $column)"
        case Builtin.Float64 => s"CGen.readDouble($s, r, $column)"
        case Builtin.Any | Builtin.Unknown(_) => s"CGen.readAny($s)"
        case Builtin.UriOrCurie => s"UriOrCurie.expanded($s, prefixes)"
        case Builtin.Uri => s"new Uri($s)"
        case Builtin.Curie => s"new Curie($s)"
        case Builtin.Date => s"new LinkmlDate($s)"
        case Builtin.Time => s"new LinkmlTime($s)"
        case Builtin.DateTime => s"new LinkmlDateTime($s)"
        case Builtin.Text => throw IllegalStateException("Text can need several columns")
      }
    case ValueType.Ref(c) => s"new Reference[$c]($s)"
    case ValueType.Enum(n) => s"${enumValue(n)}($s, r, $column)"
    case u: ValueType.Union => s"${unionValue(u)}($s, r, $column, prefixes)"
    case _ => throw IllegalStateException(s"$v is not a scalar")
  }

  private def enumText(n: String): String = method(s"t_E${ScalaModel.ident(n)}") {
    val cases =
      model.enumByName(n).cases.map((obj, text) => s"    case $n.$obj => ${lit(text)}\n").mkString
    s"  private def t_E${ScalaModel.ident(n)}(x: $n): String = x match {\n$cases  }\n\n"
  }

  private def enumValue(n: String): String = method(s"p_E${ScalaModel.ident(n)}") {
    val cases =
      model.enumByName(n).cases.map((obj, text) => s"    case ${lit(text)} => $n.$obj\n").mkString
    s"  private def p_E${ScalaModel.ident(n)}(s: String, r: CIn, c: Int): $n = s match {\n$cases" +
      s"    case _ => r.bad(c, s, ${lit(s"a value of the enum $n")})\n  }\n\n"
  }

  /** Whether reading a `v` fails for text that isn't one. */
  private def isChecked(v: ValueType): Boolean = v match {
    case ValueType.Enum(_) => true
    case ValueType.Scalar(s, _) =>
      s match {
        case Builtin.Int32 | Builtin.Bool | Builtin.Decimal | Builtin.Float32 | Builtin.Float64 =>
          true
        case _ => false
      }
    case _ => false
  }

  /** A cell doesn't say which member of a union its text is, so the members that can reject text
    * are tried first.
    */
  private def unionValue(u: ValueType.Union): String = method(s"p_${u.key}") {
    val (checked, others) = u.flatMembers.partition(isChecked)
    val last = others.headOption.fold(
      s"r.bad(c, s, ${lit(s"a value of one of the types: ${u.scalaType}")})",
    )(parse(_, "s", "c"))
    val body = checked.foldRight(last)((m, orElse) =>
      s"try ${parse(m, "s", "c")}\n    catch { case _: CError => $orElse }",
    )
    s"  private def p_${u.key}(s: String, r: CIn, c: Int, prefixes: PrefixMap): ${u.scalaType} =\n" +
      s"    $body\n\n"
  }

  private def unionText(u: ValueType.Union): String = method(s"t_${u.key}") {
    val members = u.flatMembers
    val texts = members.init.map { m =>
      s"if (x.isInstanceOf[${m.scalaType}]) ${textOf(m, s"x.asInstanceOf[${m.scalaType}]")}\n" +
        "      else "
    }.mkString
    val last = textOf(members.last, s"x.asInstanceOf[${members.last.scalaType}]")
    val (checked, others) = members.partition(isChecked)
    // The text of each member, read as the types that `unionValue` tries, must give `x` again
    val same = (checked ++ others.headOption).map { m =>
      s"      case ${lit(m.scalaType)} => x.isInstanceOf[${m.scalaType}]\n"
    }.mkString
    s"  private def t_${u.key}(x: ${u.scalaType}, r: COut, prefixes: PrefixMap): String = {\n" +
      s"    val s =\n      $texts$last\n" +
      s"    if (${unionKind(u)}(s) match {\n$same      case _ => false\n    }) s else r.ambiguous(s)\n" +
      "  }\n\n"
  }

  /** The name of the member that text is read as. */
  private def unionKind(u: ValueType.Union): String = method(s"k_${u.key}") {
    val (checked, others) = u.flatMembers.partition(isChecked)
    val tests = checked.map { m =>
      val name = lit(m.scalaType)
      s"if (${accepts(m)}) $name\n    else "
    }.mkString
    s"  private def k_${u.key}(s: String): String =\n    $tests" +
      s"${lit(others.headOption.fold("")(_.scalaType))}\n\n"
  }

  /** Returns the condition that the text `s` can be read as `v`, a type that is checked. */
  private def accepts(v: ValueType): String = v match {
    case ValueType.Enum(n) =>
      model.enumByName(n).cases.map(c => s"s == ${lit(c._2)}").mkString(" || ")
    case ValueType.Scalar(b, _) => s"CGen.is${b.scalaName}(s)"
    case _ => throw IllegalStateException(s"$v is not checked")
  }

  // --- Classes ---

  private def writeMethod(v: ValueType): String = method(s"w_${v.key}") {
    val c = layouts.classOf(v)
    val body = v match {
      case ValueType.Interface(_) =>
        layouts.members(c).zipWithIndex.map { (m, i) =>
          val t = m.scalaType
          s"    if (x.isInstanceOf[$t]) " +
            s"${writeMethod(m)}(x.asInstanceOf[$t], p.nested($i), r, prefixes)\n    else\n"
        }.mkString + s"    throw new MatchError(x)\n"
      case _ => layouts.slots(c).map(writeSlot).mkString
    }
    s"  private def w_${v.key}(x: ${v.scalaType}, p: CPlace, r: COut, prefixes: PrefixMap): Unit = " +
      s"{\n$body  }\n\n"
  }

  /** Returns the code that writes an object `x` to row `r`, and the key `k` of its dict entry. */
  private def writeDictEntry(v: ValueType, place: String, row: String): String = {
    val id = layouts.idField(v).getOrElse(
      throw CsvLayout.Unsupported(s"objects of '${v.scalaType}' in a dict have no identifier"),
    )
    val t = id.valueType.dealiased
    s"val c = $row; ${writeMethod(v)}(v, $place, c, prefixes); " +
      s"c.dictKey($place.columns(${idIndex(v)}), k, s => " +
      // `r` is used only for errors about unions, which an identifier can't be
      s"${textOf(t, s"(${parseKey(t)})")})"
  }

  /** Returns the expression that reads a dict key `s` as an identifier. */
  private def parseKey(t: ValueType): String = t match {
    case ValueType.Scalar(Builtin.Int32, _) => "s.toInt"
    case ValueType.Scalar(
          Builtin.Str | Builtin.NcName | Builtin.UriOrCurie | Builtin.Uri | Builtin.Curie |
          Builtin.Date | Builtin.Time | Builtin.DateTime,
          _,
        ) =>
      parse(t, "s", "0")
    case _ => throw CsvLayout.Unsupported(s"an identifier has the type ${t.scalaType}")
  }

  /** Returns the index of the identifier's column in the columns of the place of `v`. */
  private def idIndex(v: ValueType): Int = v match {
    case ValueType.Interface(_) => 1
    case _ => layouts.slots(layouts.classOf(v)).find(_.field.role == Role.Id).get.column
  }

  private def writeSlot(s: Slot): String = {
    val f = s.field
    val x = s"x.${f.scalaName}"
    val v = f.valueType.dealiased
    val column = s"p.columns(${s.column})"
    val key = lit(f.key)
    // An empty cell is read as the default, so a value that is empty must be the default
    val orElse = f.default match {
      case Some(d) if d != "None" && d != "Seq()" && d != "Map()" =>
        Some(s"else if ($x != $d) r.notDefault($key)")
      case _ => None
    }
    def one(write: String => String): String = f.wrapper.shape match {
      case Shape.Opt => s"if (${x}.isDefined) { ${write(s"$x.get")} } ${orElse.getOrElse("")}"
      case _ =>
        f.skippedDefault match {
          case Some(d) => s"if ($x != $d) { ${write(x)} }"
          case None => write(x)
        }
    }
    val statement = s.kind match {
      case Kind.Cell => one(e => s"r.set($column, ${textOf(v, e)})")
      case Kind.Text => one(e => s"r.text($column, $e)")
      case Kind.Items =>
        s"if ($x.nonEmpty) r.list($column, $x.map(e => ${textOf(v, "e")})) ${orElse.getOrElse("")}"
      case Kind.Nested =>
        val place = s"p.nested(${s.place})"
        f.wrapper.shape match {
          case Shape.Opt =>
            s"if ($x.isDefined) r.optional($key)(${writeMethod(v)}($x.get, $place, r, prefixes))"
          case _ => s"${writeMethod(v)}($x, $place, r, prefixes)"
        }
      case Kind.Values =>
        val place = s"p.rows(${s.place})"
        val write =
          if (v == ValueType.Scalar(Builtin.Text)) s"text($place.columns(0), e)"
          else s"set($place.columns(0), ${textOf(v, "e")})"
        s"$x.foreach { e => r.child($place).$write }"
      case Kind.Rows =>
        val place = s"p.rows(${s.place})"
        f.wrapper.shape match {
          case Shape.Dict =>
            s"$x.foreachEntry { (k, v) => ${writeDictEntry(v, place, s"r.child($place)")} }"
          case _ => s"$x.foreach { e => ${writeMethod(v)}(e, $place, r.child($place), prefixes) }"
        }
      case Kind.Linked =>
        val place = s"p.linked(${s.place})"
        def add(e: String) =
          s"{ val c = r.linked($place); ${writeMethod(v)}($e, $place, c, prefixes); " +
            "c.number.toString }"
        f.wrapper.shape match {
          case Shape.One => s"r.set($column, ${add(x)})"
          case Shape.Opt => s"if ($x.isDefined) r.set($column, ${add(s"$x.get")})"
          case Shape.Many => s"r.list($column, $x.map { e => ${add("e")} })"
          case Shape.Dict =>
            s"r.list($column, $x.toSeq.map { (k, v) => " +
              s"${writeDictEntry(v, place, s"r.linked($place)")}; c.number.toString })"
        }
    }
    s"    ${statement.trim}\n"
  }

  private def readMethod(v: ValueType): String = method(s"r_${v.key}") {
    val c = layouts.classOf(v)
    val body = v match {
      case ValueType.Interface(_) => readDesignator(c)
      case _ =>
        layouts.slots(c).map(s => s"      ${readSlot(s)},\n")
          .mkString(s"    new ${v.scalaType}(\n", "", "    )\n")
    }
    s"  private def r_${v.key}(p: CPlace, r: CIn, prefixes: PrefixMap): ${v.scalaType} = {\n" +
      s"$body  }\n\n"
  }

  /** Returns the body of a method that picks the class by the value of the type designator. Looks
    * up the value expanded with the prefixes first, then the value as written.
    */
  private def readDesignator(c: ClassDef): String = {
    val members = c.designator.get.members
    def indexOf(s: String): String =
      members.zipWithIndex.map { case ((_, values), i) =>
        s"      case ${values.map(lit).mkString(" | ")} => $i\n"
      }.mkString(s"$s match {\n", "", "      case _ => -1\n    }")
    val cases = members.zipWithIndex.map { case ((impl, _), i) =>
      s"      case $i => ${readMethod(ValueType.Impl(impl))}(p.nested($i), r, prefixes)\n"
    }.mkString
    s"""    val c = p.columns(0)
       |    val s = r.cell(c)
       |    if (s eq null) r.missing(c)
       |    val expanded = prefixes.expandOrNull(s)
       |    var index = if (expanded ne null) ${indexOf("expanded")} else -1
       |    if (index < 0) index = ${indexOf("s")}
       |    index match {
       |$cases      case _ => r.bad(c, s, ${lit(s"the type of a ${c.linkmlName}")})
       |    }
       |""".stripMargin
  }

  private def readSlot(s: Slot): String = {
    val f = s.field
    val v = f.valueType.dealiased
    val column = s"p.columns(${s.column})"
    val empty = f.wrapper.shape match {
      case Shape.Dict => "Map.empty"
      case _ => "Seq.empty"
    }
    // What an empty column is read as
    val absent = if (f.mustBePresent) "r.missing(c)" else f.default.get
    // Reads the text of a cell as one value or an `Option`
    def one(text: String, value: String): String = {
      val present = if (f.wrapper.shape == Shape.Opt) s"new Some($value)" else value
      s"{ val c = $column; val s = $text; if (s eq null) $absent else $present }"
    }
    def many(place: String, value: String): String = {
      val missing =
        if (f.mustBePresent) s"r.missingRows($place)" else f.default.getOrElse(empty)
      s"{ val rs = r.children($place); if (rs.isEmpty) $missing else $value }"
    }
    s.kind match {
      case Kind.Cell => one(s"r.cell(c)", parse(v, "s", "c"))
      case Kind.Text => one(s"r.text(c)", "s")
      case Kind.Items =>
        s"{ val c = $column; val s = r.cell(c); if (s eq null) $absent " +
          s"else CText.splitList(s).map(e => ${parse(v, "e", "c")}) }"
      case Kind.Nested =>
        val place = s"p.nested(${s.place})"
        val read = s"${readMethod(v)}($place, r, prefixes)"
        if (f.wrapper.shape != Shape.Opt) read
        else if (f.required) s"new Some($read)"
        else s"if (r.has($place)) new Some($read) else None"
      case Kind.Values =>
        val place = s"p.rows(${s.place})"
        val read =
          if (v == ValueType.Scalar(Builtin.Text))
            "{ val s = r.text(c); if (s eq null) r.missing(c) else s }"
          else s"{ val s = r.cell(c); if (s eq null) r.missing(c) else ${parse(v, "s", "c")} }"
        many(place, s"{ val c = $place.columns(0); rs.map(r => $read) }")
      case Kind.Rows =>
        val place = s"p.rows(${s.place})"
        many(place, readRows(v, f.wrapper.shape, place, "rs"))
      case Kind.Linked =>
        val place = s"p.linked(${s.place})"
        val read = s"r.linked(c, _, $place)(${readMethod(v)}($place, _, prefixes))"
        def readOne(e: String) = read.replace("(c, _,", s"(c, $e,")
        f.wrapper.shape match {
          case Shape.One | Shape.Opt => one("r.cell(c)", readOne("s"))
          case Shape.Many =>
            s"{ val c = $column; val s = r.cell(c); if (s eq null) $absent " +
              s"else CText.splitList(s).map(e => ${readOne("e")}) }"
          case Shape.Dict =>
            s"{ val c = $column; val s = r.cell(c); if (s eq null) $absent " +
              s"else r.linkedDict(c, CText.splitList(s), $place, $place.columns(${idIndex(v)}))" +
              s"(${readMethod(v)}($place, _, prefixes)) }"
        }
    }
  }

  /** Returns the expression that reads the objects in `rows` as a `Seq` or a `Map`. */
  private def readRows(v: ValueType, shape: Shape, place: String, rows: String): String =
    shape match {
      case Shape.Dict =>
        s"CGen.dict($rows, $place.columns(${idIndex(v)}))(${readMethod(v)}($place, _, prefixes))"
      case _ => s"$rows.map(${readMethod(v)}($place, _, prefixes))"
    }

  // --- The tables ---

  private def strings(xs: Iterable[String]): String = xs.map(lit).mkString("Seq(", ", ", ")")

  private def table(t: Table): String = {
    val key = t.number.map(n => s"CKey.RowNumber(${lit(n)})")
      .orElse(t.id.filter(_ => !t.single).map(i => s"CKey.Identifier($i)"))
      .getOrElse("CKey.NoKey")
    val optional = Seq(
      Option.when(t.links.nonEmpty)(s"links = ${strings(t.links)}"),
      t.parent.map(p => s"parent = Some(${lit(p.name)})"),
      Option.when(t.textColumns.nonEmpty)(s"textColumns = Set(${t.textColumns.mkString(", ")})"),
      Option.when(t.open.nonEmpty)(s"open = ${strings(t.open)}"),
    ).flatten.map(a => s"      $a,\n").mkString
    s"    CTable(\n      ${lit(t.name)},\n      ${strings(t.columns)},\n      $key,\n$optional    ),\n"
  }

  private def place(p: Place, tables: Map[Table, Int]): String = {
    def array(places: Iterable[Place]) =
      if (places.isEmpty) "noPlaces" else places.map(q => s"p${q.id}").mkString("Array(", ", ", ")")
    val columns = p.columns.mkString("Array[Int](", ", ", ")")
    s"  private lazy val p${p.id}: CPlace =\n    new CPlace(${tables(p.table)}, $columns, " +
      s"${array(p.nested)}, ${array(p.rows)}, ${array(p.linked)})\n"
  }

  def write(): String = {
    val body =
      try writeCodec()
      catch {
        case e: CsvLayout.Unsupported =>
          s"  // No codec: ${e.getMessage.linesIterator.mkString(" ")}\n"
      }
    // Imports only what the code uses, so that `-Wunused:imports` doesn't warn
    val names = Seq(
      "CsvCodec" -> "CCodec",
      "CsvException" -> "CError",
      "CsvKey" -> "CKey",
      "CsvTable" -> "CTable",
      "CsvText" -> "CText",
      "GeneratedCsv" -> "CGen",
      "InRow" -> "CIn",
      "OutRow" -> "COut",
    ).collect { case (name, alias) if body.contains(alias) => s"$name as $alias" }
    val imports =
      if (names.isEmpty) ""
      else
        names.mkString("import eu.neverblink.linkml.csv.{", ", ", "}\n") +
          "import eu.neverblink.linkml.csv.GeneratedCsv.Place as CPlace\n" +
          "import eu.neverblink.linkml.runtime.*\n\n"
    s"package ${model.pkg}\n\n$imports" +
      s"/** A CSV codec for the documents of the `${model.schemaName}` schema. */\n" +
      s"object $objectName {\n$body}\n"
  }

  private def writeCodec(): String = {
    val (tpe, element, shape) = (model.document, model.treeRoot) match {
      case (Some(d), _) => (d.name, d.element.dealiased, d.wrapper.shape)
      case (None, Some(v)) => (v.scalaType, v.dealiased, Shape.One)
      case _ => throw CsvLayout.Unsupported("the schema has no tree root")
    }
    val layout = layouts.build(element, shape == Shape.One)
    val p = s"p${layout.root.id}"
    val w = writeMethod(element)
    val r = readMethod(element)
    val (writeAll, readAll) = shape match {
      case Shape.One =>
        (s"$w(x, $p, out.row($p, null), prefixes)", s"$r($p, in.single($p), prefixes)")
      case Shape.Opt | Shape.Many =>
        val rows = s"in.all($p).map($r($p, _, prefixes))"
        (
          s"x.foreach(e => $w(e, $p, out.row($p, null), prefixes))",
          if (shape == Shape.Many) rows else s"in.atMostOne($p).map($r($p, _, prefixes))",
        )
      case Shape.Dict =>
        (
          s"x.entries.foreachEntry { (k, v) => ${writeDictEntry(element, p, s"out.row($p, null)")} }",
          s"new $tpe(${readRows(element, shape, p, s"in.all($p)")})",
        )
    }
    while (pending.nonEmpty) methods.append(pending.dequeue()())
    val index = layout.tables.zipWithIndex.toMap
    val sb = new java.lang.StringBuilder
    sb.append("  /** The tables of a document. */\n  val tables: Seq[CTable] = Seq(\n")
    layout.tables.foreach(t => sb.append(table(t)))
    sb.append("  )\n\n")
      .append(s"  /** The codec of a whole document. */\n  lazy val rootCodec: CCodec[$tpe] =\n")
      .append(s"    new CGen.Of[$tpe](\n      tables,\n")
      .append(s"      (x, out, prefixes) => $writeAll,\n")
      .append(s"      (in, prefixes) => $readAll,\n    )\n\n")
      .append("  private val noPlaces = Array.empty[CPlace]\n")
    layout.places.foreach(q => sb.append(place(q, index)))
    sb.append('\n').append(methods).toString
  }
}
