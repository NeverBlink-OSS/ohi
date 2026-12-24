package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import org.virtuslab.yaml.Tag

import scala.collection.mutable

/** Generates, as plain Scala, the codecs that `LinkmlYamlCodec.derived` makes at compile time: one
  * object with a codec for the tree root, the document type, each case class, each class with a
  * type designator and each enum.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  *
  * The generated code makes the same checks as the macro, so a value decodes and encodes the same
  * way with either. Error messages can name types by their short Scala names, such as `String`,
  * where the macro prints full names, such as `java.lang.String`. Like the macro, it writes one
  * decoding and one writing method for each type it needs, and the methods of other types call
  * them.
  *
  * A type gets no codec if it needs one that the macro can't derive either: a codec for `float` or
  * `decimal` values, or for an abstract class without a type designator. A comment in the object
  * states the reason.
  *
  * @param rootOnly
  *   Whether to generate only the codec of a whole document and the methods it calls
  */
final case class YamlCodecDerivation(rootOnly: Boolean = false) extends Derivation {

  override def files(model: ScalaModel): Seq[(String, String)] = {
    val name = YamlCodecDerivation.objectName(model)
    Seq(s"$name.scala" -> YamlCodecWriter(model, name, rootOnly).write())
  }
}

object YamlCodecDerivation {

  /** Returns the name of the object with the codecs, such as `MetaCodecs`. */
  def objectName(model: ScalaModel): String = Derivation.objectName(model, "Codecs")
}

/** Writes the source of the object with the codecs of the classes and enums in `model`. */
private final class YamlCodecWriter(model: ScalaModel, objectName: String, rootOnly: Boolean) {

  private def lit(s: String): String = ScalaGenerator.scalaStringLiteral(s)

  // --- What the macro can't derive ---

  /** Returns why no codec can be made for `v` itself, or None. Doesn't look at the types that `v`
    * holds.
    */
  private def directProblem(v: ValueType): Option[String] = v match {
    case ValueType.Scalar(s, _) =>
      s match {
        case Builtin.Float32 | Builtin.Decimal | Builtin.Unknown(_) =>
          Some(s"there is no codec for '${s.scalaName}' values")
        case _ => None
      }
    case ValueType.Union(_, _) =>
      v.flatMembers.iterator.map(directProblem).collectFirst { case Some(p) =>
        p
      }
    case ValueType.Ref(_) => None
    case ValueType.Enum(n) =>
      if (model.enumByName.contains(n)) None else Some(s"there is no enum '$n'")
    case ValueType.Impl(n) =>
      if (model.classByImpl.contains(n)) None else Some(s"there is no case class '$n'")
    case ValueType.Interface(n) =>
      model.classByName.get(n).flatMap(_.designator) match {
        case Some(_) => None
        case None => Some(s"'$n' is abstract and has no type designator")
      }
  }

  private def children(v: ValueType): Seq[ValueType] = v match {
    case ValueType.Impl(n) => model.classByImpl.get(n).toSeq.flatMap(_.fields.map(_.valueType))
    case ValueType.Interface(n) =>
      model.classByName.get(n).flatMap(_.designator).toSeq
        .flatMap(_.members.map(m => ValueType.Impl(m._1)))
    case ValueType.Union(_, _) => v.flatMembers
    case _ => Nil
  }

  /** Returns why no codec can be made for `v` or for a type that it holds, or None. */
  private def problem(v: ValueType): Option[String] = problems.getOrElseUpdate(
    v, {
      val seen = mutable.HashSet(v)
      val todo = mutable.Queue(v)
      var found: Option[String] = None
      while (found.isEmpty && todo.nonEmpty) {
        val t = todo.dequeue()
        found = directProblem(t).map(p => if (t == v) p else s"it holds ${t.scalaType}, and $p")
        children(t).foreach(c => if (seen.add(c)) todo.enqueue(c))
      }
      found
    },
  )

  private val problems = mutable.HashMap.empty[ValueType, Option[String]]

  // --- The methods ---

  private val methods = new java.lang.StringBuilder(1 << 16)
  private val decodeNames = mutable.LinkedHashMap.empty[Ty, String]
  private val writeNames = mutable.LinkedHashMap.empty[Ty, String]
  private val pendingDecode = mutable.Queue.empty[Ty]
  private val pendingWrite = mutable.Queue.empty[Ty]

  private def decodeMethod(t: Ty): String = decodeNames.getOrElseUpdate(
    t, {
      pendingDecode.enqueue(t)
      s"d_${t.key}"
    },
  )

  private def writeMethod(t: Ty): String = writeNames.getOrElseUpdate(
    t, {
      pendingWrite.enqueue(t)
      s"w_${t.key}"
    },
  )

  /** Returns the expression that decodes `node` as a `t`. Decodes simple values in place, and calls
    * the method of their type for the others.
    */
  private def decodeExpr(t: Ty, node: String, id: String): String = t match {
    case Ty.One(ValueType.Scalar(s, _)) =>
      s match {
        case Builtin.Str | Builtin.NcName => s"YGen.string($node)"
        case Builtin.Int32 => s"YGen.int($node)"
        case Builtin.Float64 => s"YGen.double($node)"
        case Builtin.Bool => s"YGen.boolean($node)"
        case Builtin.Any => s"YCodec.anythingCodec.decode($node, $id, prefixes)"
        case Builtin.Text => s"YCodec.localizedTextCodec.decode($node, $id, prefixes)"
        case Builtin.UriOrCurie => s"YCodec.uriOrCurieCodec.decode($node, $id, prefixes)"
        case Builtin.Uri => s"new Uri(YGen.string($node))"
        case Builtin.Curie => s"new Curie(YGen.string($node))"
        case Builtin.Date => s"new LinkmlDate(YGen.string($node))"
        case Builtin.Time => s"new LinkmlTime(YGen.string($node))"
        case Builtin.DateTime => s"new LinkmlDateTime(YGen.string($node))"
        case Builtin.Float32 | Builtin.Decimal | Builtin.Unknown(_) =>
          throw IllegalStateException(s"No codec for ${s.scalaName}")
      }
    case Ty.One(ValueType.Ref(c)) => s"new Reference[$c](YGen.string($node))"
    case _ => s"${decodeMethod(t)}($node, $id, prefixes)"
  }

  /** Returns the statement that writes `x`, of type `t`, to `out`. */
  private def writeStmt(t: Ty, x: String, out: String, skipId: String): String = t match {
    case Ty.One(ValueType.Scalar(s, _)) =>
      s match {
        case Builtin.Str | Builtin.NcName => s"$out.string($x)"
        case Builtin.Int32 | Builtin.Bool => s"YCodec.writePlain($out, $x.toString)"
        case Builtin.Float64 => s"YGen.writeDouble($out, $x)"
        case Builtin.Any => s"YCodec.anythingCodec.write($x, $out, $skipId, prefixes)"
        case Builtin.Text => s"YCodec.localizedTextCodec.write($x, $out, $skipId, prefixes)"
        case Builtin.UriOrCurie => s"YCodec.uriOrCurieCodec.write($x, $out, $skipId, prefixes)"
        case Builtin.Uri | Builtin.Curie => s"$out.string($x.original)"
        case Builtin.Date | Builtin.Time | Builtin.DateTime => s"$out.string($x.value)"
        case Builtin.Float32 | Builtin.Decimal | Builtin.Unknown(_) =>
          throw IllegalStateException(s"No codec for ${s.scalaName}")
      }
    case Ty.One(ValueType.Ref(_)) => s"$out.string($x.value)"
    case _ => s"${writeMethod(t)}($x, $out, $skipId, prefixes)"
  }

  private def emitPending(): Unit =
    while (pendingDecode.nonEmpty || pendingWrite.nonEmpty) {
      while (pendingDecode.nonEmpty) emitDecode(pendingDecode.dequeue())
      while (pendingWrite.nonEmpty) emitWrite(pendingWrite.dequeue())
    }

  private def decodeHeader(t: Ty): String =
    s"  private def ${decodeNames(t)}(node: YNode, id: Option[Any], prefixes: PrefixMap): " +
      s"${t.scalaType} =\n"

  private def emitDecode(t: Ty): Unit = {
    val body = t match {
      case Ty.Opt(v) =>
        s"""    if (YTag.nullTag eq node.tag) None
           |    else new Some(${decodeExpr(Ty.One(v), "node", "id")})
           |""".stripMargin
      case Ty.Many(v) =>
        s"""    node match {
           |      case n: YNode.SequenceNode => n.nodes.map(en => ${decodeExpr(
            Ty.One(v),
            "en",
            "id",
          )})
           |      case n: YNode.ScalarNode =>
           |        if (YTag.nullTag eq n.tag) Seq.empty
           |        else Seq(${decodeExpr(Ty.One(v), "node", "id")})
           |      case n => YCodec.decodeError("sequence or null value", n)
           |    }
           |""".stripMargin
      case Ty.Dict(v) =>
        s"""    node match {
           |      case n: YNode.MappingNode =>
           |        val b = YVectorMap.newBuilder[String, ${v.scalaType}]
           |        n.mappings.foreachEntry { (k, v) =>
           |          val vId = YGen.string(k)
           |          b.addOne((vId, ${decodeExpr(Ty.One(v), "v", "new Some(vId)")}))
           |        }
           |        b.result()
           |      case n: YNode.ScalarNode if YTag.nullTag eq n.tag => Map.empty
           |      case n => YCodec.decodeError("map or null value", n)
           |    }
           |""".stripMargin
      case Ty.One(ValueType.Enum(n)) =>
        val e = model.enumByName(n)
        val cases = e.cases.map((obj, text) => s"      case ${lit(text)} => $n.$obj\n").mkString
        s"""    val t = YGen.stringOrNull(node)
           |    if (t eq null) YGen.enumError(node)
           |    else t match {
           |$cases      case _ => YGen.enumError(node)
           |    }
           |""".stripMargin
      case Ty.One(ValueType.Interface(n)) => decodeDesignator(model.classByName(n))
      case Ty.One(u: ValueType.Union) => decodeUnion(u)
      case Ty.One(ValueType.Impl(n)) => decodeClass(model.classByImpl(n), n)
      case _ => throw IllegalStateException(s"No decoding method for $t")
    }
    methods.append(decodeHeader(t)).append("  {\n").append(body).append("  }\n\n")
  }

  private def emitWrite(t: Ty): Unit = {
    val body = t match {
      case Ty.Opt(v) =>
        s"""    if (x ne None) ${writeStmt(Ty.One(v), "x.get", "out", "skipId")}
           |    else YGen.writeNull(out)
           |""".stripMargin
      case Ty.Many(v) =>
        s"""    out.sequenceStart()
           |    val it = x.iterator
           |    while (it.hasNext) {
           |      val e = it.next()
           |      ${writeStmt(Ty.One(v), "e", "out", "skipId")}
           |    }
           |    out.sequenceEnd()
           |""".stripMargin
      case Ty.Dict(v) =>
        s"""    out.mappingStart()
           |    x.foreachEntry { (k, v) =>
           |      out.string(k)
           |      ${writeStmt(Ty.One(v), "v", "out", "skipId")}
           |    }
           |    out.mappingEnd()
           |""".stripMargin
      case Ty.One(ValueType.Enum(n)) =>
        val e = model.enumByName(n)
        val cases = e.cases.map((obj, text) => s"      case $n.$obj => ${lit(text)}\n").mkString
        s"""    out.string(x match {
           |$cases    })
           |""".stripMargin
      case Ty.One(ValueType.Interface(n)) =>
        val members =
          model.classByName(n).designator.get.members.map(m => ValueType.Impl(m._1))
        writeFirstMatching(members, s"${model.pkg}.$n")
      case Ty.One(u: ValueType.Union) =>
        writeFirstMatching(u.flatMembers, u.scalaType)
      case Ty.One(ValueType.Impl(n)) => writeClass(model.classByImpl(n))
      case _ => throw IllegalStateException(s"No writing method for $t")
    }
    methods
      .append(s"  private def ${writeNames(t)}(x: ${t.scalaType}, out: YSink, skipId: Boolean, ")
      .append("prefixes: PrefixMap): Unit = {\n").append(body).append("  }\n\n")
  }

  private def writeFirstMatching(members: Seq[ValueType], tpeName: String): String = {
    val sb = new java.lang.StringBuilder
    members.foreach { m =>
      val mt = m.scalaType
      sb.append(s"    if (x.isInstanceOf[$mt]) ")
        .append(writeStmt(Ty.One(m), s"x.asInstanceOf[$mt]", "out", "skipId"))
        .append("\n    else\n")
    }
    sb.append(s"    YGen.notAMember(x, ${lit(tpeName)})\n").toString
  }

  /** Returns the body of a method that tries the members of `u` in order. A `String` member accepts
    * only string scalars, so `42` decodes as the `Int` member of `String | Int`, and `true` matches
    * no member.
    */
  private def decodeUnion(u: ValueType.Union): String = {
    val members = u.flatMembers
    val expected = lit(s"value of one of the types: ${members.map(_.scalaType).mkString(", ")}")
    members.foldRight(s"YCodec.decodeError($expected, node)") { (m, orElse) =>
      m match {
        case ValueType.Scalar(Builtin.Str, _) =>
          s"{\n      val s = YGen.stringOrNull(node)\n      if (s ne null) s else $orElse\n    }"
        case _ =>
          s"try ${decodeExpr(Ty.One(m), "node", "id")}\n    " +
            s"catch { case _: YDecodeError => $orElse }"
      }
    }.prependedAll("    ").appended('\n')
  }

  /** Returns the body of a method that picks the implementation by the value of the type
    * designator. Looks up the value expanded with the prefixes first, then the value as written.
    */
  private def decodeDesignator(c: ClassDef): String = {
    val d = c.designator.get
    def indexOf(s: String): String =
      d.members.zipWithIndex.map { case ((_, values), i) =>
        s"      case ${values.map(lit).mkString(" | ")} => $i\n"
      }.mkString(s"$s match {\n", "", "      case _ => -1\n    }")
    val cases = d.members.zipWithIndex.map { case ((impl, _), i) =>
      s"      case $i => ${decodeExpr(Ty.One(ValueType.Impl(impl)), "node", "id")}\n"
    }.mkString
    s"""    val v = YCodec.typeDesignatorValue(node, ${lit(d.key)})
       |    val expanded = prefixes.expandOrNull(v.value)
       |    var index = if (expanded ne null) ${indexOf("expanded")} else -1
       |    if (index < 0) index = ${indexOf("v.value")}
       |    index match {
       |$cases      case _ => YCodec.unknownTypeDesignatorError(v, ${lit(d.key)})
       |    }
       |""".stripMargin
  }

  /** Returns the key of the `@value` field of the class that compact dict field `f` holds, or null
    * if there is none. That class also reads bare values, which a compact dict doesn't allow, so
    * the generated code checks the dict's values first.
    */
  private def compactDictValueKey(f: Field): String = (f.wrapper, f.valueType) match {
    case (Wrapper.Dict(DictForm.Compact), ValueType.Impl(n)) =>
      model.classByImpl.get(n).flatMap(_.valueField).map(_.key).orNull
    case _ => null
  }

  private def decodeField(f: Field, node: String): String = {
    val decoded = decodeExpr(Ty.of(f), node, "None")
    if (compactDictValueKey(f) eq null) decoded
    else s"{ YCodec.checkCompactDict($node); $decoded }"
  }

  private def isUriLike(f: Field): Boolean = f.valueType match {
    case ValueType.Scalar(Builtin.UriOrCurie | Builtin.Uri | Builtin.Curie, _) => true
    case _ => false
  }

  /** Returns the expression that makes the id of field `f` from `s`, the key in the enclosing dict.
    * Expands the key only for a `UriOrCurie` field.
    */
  private def uriLikeId(f: Field, s: String): String = f.valueType match {
    case ValueType.Scalar(Builtin.Uri, _) => s"YGen.uriId($s)"
    case ValueType.Scalar(Builtin.Curie, _) => s"YGen.curieId($s)"
    case _ => s"YGen.uriOrCurieId($s, prefixes)"
  }

  private def decodeClass(c: ClassDef, impl: String): String = {
    val tpeName = lit(s"${model.pkg}.$impl")
    val reject = !c.extraSlotsAllowed
    val fields = c.fields
    val fieldsMethod = s"f_${ScalaModel.ident(impl)}"
    emitFieldsMethod(c, impl, fieldsMethod, tpeName, reject)
    val idIndex = fields.indexWhere(_.role == Role.Id)
    val valueIndex = fields.indexWhere(_.role == Role.Value)
    if (
      idIndex >= 0 && valueIndex >= 0 &&
      fields.forall(f => f.role != Role.Regular || f.default.isDefined)
    ) {
      // In a simple dict, a key may map to the `@value` field alone; the other fields keep their
      // defaults
      val args = fields.map { f =>
        f.role match {
          case Role.Id =>
            if (isUriLike(f)) uriLikeId(f, "s")
            else
              s"s match {\n            case value: ${f.scalaType} => value\n" +
                s"            case _ => YGen.badId($tpeName, ${lit(f.key)}, node)\n          }"
          case Role.Value => decodeExpr(Ty.of(f), "node", "None")
          case Role.Regular => f.default.get
        }
      }
      s"""    id match {
         |      case Some(s) =>
         |        node match {
         |          case n: YNode.MappingNode =>
         |            $fieldsMethod(node, id, prefixes, YGen.fields(n, $tpeName, $reject))
         |          case _ =>
         |            new $impl(
         |              ${args.mkString(",\n              ")},
         |            )
         |        }
         |      case _ => $fieldsMethod(node, id, prefixes, YGen.fieldsOrNull(node, $tpeName, $reject))
         |    }
         |""".stripMargin
    } else
      s"    $fieldsMethod(node, id, prefixes, YGen.fieldsOrNull(node, $tpeName, $reject))\n"
  }

  /** Writes the method that builds a case class from `kvs`, the fields of a mapping, which is null
    * for a null node.
    */
  private def emitFieldsMethod(
      c: ClassDef,
      impl: String,
      name: String,
      tpeName: String,
      reject: Boolean,
  ): Unit = {
    val sb = new java.lang.StringBuilder
    sb.append(s"  private def $name(\n      node: YNode,\n      id: Option[Any],\n")
      .append("      prefixes: PrefixMap,\n      kvs: java.util.HashMap[String, YNode],\n")
      .append(s"  ): $impl = {\n")
    c.fields.zipWithIndex.foreach { (f, i) =>
      val local = s"_$i"
      val key = lit(f.key)
      val default = f.default.getOrElse(s"null.asInstanceOf[${f.scalaType}]")
      val init =
        if (f.role != Role.Id) default
        else if (isUriLike(f))
          s"""id match {
             |      case Some(s) =>
             |        s match {
             |          case _: String | _: UriOrCurie => ${uriLikeId(f, "s")}
             |          case _ => YGen.badId(${lit(f.scalaType)}, $key, node)
             |        }
             |      case _ => $default
             |    }""".stripMargin
        else
          s"""id match {
             |      case Some(s: ${f.scalaType}) => s
             |      case None => $default
             |      case _ => YGen.badId(${lit(f.scalaType)}, $key, node)
             |    }""".stripMargin
      sb.append(s"    var $local: ${f.scalaType} = $init\n")
      val lookup = if (reject) s"kvs.remove($key)" else s"kvs.get($key)"
      sb.append(s"    val v$i = if (kvs ne null) $lookup else null\n")
      val missing =
        if (f.mustBePresent) {
          if (f.role == Role.Id) s"if (id.isEmpty) YGen.missing($key, $tpeName, node)"
          else s"YGen.missing($key, $tpeName, node)"
        } else ""
      val present =
        if (f.role == Role.Id)
          s"""{
             |      // An object in a dict may also hold its key as a field; the two must be equal
             |      val b = ${decodeField(f, s"v$i")}
             |      if (id.isDefined && b != $local) YGen.idMismatch($key, $tpeName, id.get, v$i)
             |      $local = b
             |    }""".stripMargin
        else if (f.required)
          s"""{
             |      $local = ${decodeField(f, s"v$i")}
             |      if (YCodec.isEmptyValue($local)) YGen.missing($key, $tpeName, node)
             |    }""".stripMargin
        else s"$local = ${decodeField(f, s"v$i")}"
      if (missing.isEmpty) sb.append(s"    if (v$i ne null) $present\n")
      else sb.append(s"    if (v$i eq null) { $missing }\n    else $present\n")
    }
    if (reject) {
      sb.append("    if ((kvs ne null) && !kvs.isEmpty) ")
        .append(s"YCodec.unknownFieldError(node, kvs, $tpeName)\n")
    }
    sb.append(s"    new $impl(")
    sb.append(c.fields.indices.map(i => s"_$i").mkString(", "))
    sb.append(")\n  }\n\n")
    methods.append(sb)
  }

  /** Returns the condition that `x`, the value of `f`, differs from its default `d`. Checks `None`,
    * `Seq()`, `Map()` and `false` without calling `!=`.
    */
  private def differs(f: Field, x: String, d: String): String = (d, f.wrapper) match {
    case ("None", Wrapper.Optional) => s"$x ne None"
    case ("Seq()", Wrapper.Many) | ("Map()", Wrapper.Dict(_)) => s"$x.nonEmpty"
    case ("false", Wrapper.FalseByDefault) => x
    case _ => s"YCodec.differs($x, $d)"
  }

  private def writeKey(key: String): String =
    if (Tag.resolveTag(key) eq Tag.str) s"out.string(${lit(key)})"
    else s"YCodec.writePlain(out, ${lit(key)})"

  private def writeField(f: Field, x: String, out: String): String = {
    // The objects in a dict get their key from the dict, so they don't repeat it
    val skipId = f.wrapper match {
      case Wrapper.Dict(_) => "true"
      case _ => "false"
    }
    val valueKey = compactDictValueKey(f)
    if (valueKey eq null) writeStmt(Ty.of(f), x, out, skipId)
    else
      s"{\n        val bare = YCodec.BareValues($out, ${lit(valueKey)})\n        " +
        s"${writeStmt(Ty.of(f), x, "bare", skipId)}\n      }"
  }

  private def writeClass(c: ClassDef): String = {
    val fields = c.fields
    val writes = fields.map { f =>
      val x = s"x.${f.scalaName}"
      val write = s"${writeKey(f.key)}; ${writeField(f, x, "out")}"
      // A '@serializeDefault' field is written even when it holds its default
      f.skippedDefault match {
        case Some(d) => s"    if (${differs(f, x, d)}) { $write }\n"
        case _ =>
          if (f.role == Role.Id) s"    if (!skipId) { $write }\n"
          else s"    $write\n"
      }
    }.mkString
    val collapses = c.idField.isDefined &&
      fields.exists(f =>
        // A class with a multivalued `@value` field is always written in full, as LinkML-Python
        // does
        f.role == Role.Value && (f.wrapper match {
          case Wrapper.Many | Wrapper.Dict(_) => false
          case _ => true
        }),
      ) &&
      fields.forall(f => f.role != Role.Regular || (f.default.isDefined && !f.serializeDefault))
    if (!collapses) s"    out.mappingStart()\n$writes    out.mappingEnd()\n"
    else {
      val value = c.valueField.get
      // The compact form leaves out the other fields, so it is used only when each holds its
      // default
      val checks = fields.filter(_.role == Role.Regular).map { f =>
        s"    if (holdsDefaults && (${differs(f, s"x.${f.scalaName}", f.default.get)})) " +
          "holdsDefaults = false\n"
      }.mkString
      s"""    def full(): Unit = {
         |      out.mappingStart()
         |  $writes      out.mappingEnd()
         |    }
         |    var holdsDefaults = skipId
         |$checks    if (holdsDefaults) {
         |      val b = new YNodeBuilder
         |      ${writeStmt(Ty.of(value), s"x.${value.scalaName}", "b", "false")}
         |      val collapsed = b.result()
         |      // A map can't be told apart from the full form when decoding
         |      if (collapsed.isInstanceOf[YNode.MappingNode]) full() else out.node(collapsed)
         |    } else full()
         |""".stripMargin
    }
  }

  // --- The file ---

  def write(): String = {
    // The type of `rootCodec`: the document type, or else the tree root
    val rootType = model.document.filter(d => problem(d.element).isEmpty).map(_.name).orElse(
      model.treeRoot.filter(problem(_).isEmpty).map(_.scalaType),
    )
    // A class `Root` would get a codec named `rootCodec`. It keeps that name only if it is the root
    // type; otherwise its codec is `rootCodec_`.
    def nameOf(scalaType: String): String = {
      val name = Derivation.valueName(scalaType, "Codec")
      if (name == "rootCodec" && !rootType.contains(scalaType)) "rootCodec_" else name
    }
    val codecs = new java.lang.StringBuilder
    val pkg = model.pkg
    def codec(scalaType: String, name: String, decode: String, write: String): Unit =
      codecs.append(s"  implicit lazy val $name: YCodec[$scalaType] =\n")
        .append(s"    new YGen.Of[$scalaType]($decode(_, _, _), $write(_, _, _, _))\n\n")
    def skipped(scalaType: String, why: String): Unit =
      codecs.append(s"  // No codec for $scalaType: $why\n\n")
    def entry(v: ValueType): Unit = problem(v) match {
      case Some(why) => skipped(v.scalaType, why)
      case None =>
        val t = Ty.One(v.dealiased)
        codec(
          v.scalaType,
          nameOf(v.scalaType),
          decodeMethod(t),
          writeMethod(t),
        )
    }
    model.document.foreach { doc =>
      problem(doc.element) match {
        case Some(why) => skipped(doc.name, why)
        case None =>
          val name = nameOf(doc.name)
          doc.wrapper match {
            case Wrapper.Dict(form) =>
              // The document is a case class with one field, `entries`, written as that field's
              // value
              val field = Field(
                "entries",
                "entries",
                doc.element,
                doc.wrapper,
                Role.Regular,
                None,
                false,
                false,
              )
              methods.append(
                s"  private def d_document(node: YNode, id: Option[Any], prefixes: PrefixMap): " +
                  s"${doc.name} =\n    new ${doc.name}(${decodeField(field, "node")})\n\n",
              )
              methods.append(
                s"  private def w_document(x: ${doc.name}, out: YSink, skipId: Boolean, " +
                  s"prefixes: PrefixMap): Unit =\n    ${writeField(field, "x.entries", "out")}\n\n",
              )
              codec(doc.name, name, "d_document", "w_document")
            case w =>
              val t = Ty.of(doc.element, w)
              codec(doc.name, name, decodeMethod(t), writeMethod(t))
          }
      }
    }
    val entries = mutable.LinkedHashSet.empty[ValueType]
    if (!rootOnly || model.document.isEmpty) model.treeRoot.foreach(entries.add)
    if (!rootOnly) {
      model.classes.foreach { c =>
        c.implName.foreach(n => entries.add(ValueType.Impl(n)))
        if (c.designator.isDefined) entries.add(ValueType.Interface(c.name))
      }
      model.enums.foreach(e => entries.add(ValueType.Enum(e.name)))
    }
    entries.foreach(entry)
    emitPending()

    val root = rootType.map(t => t -> nameOf(t)).filter(_._2 != "rootCodec").fold("") {
      (tpe, name) =>
        s"""  /** The codec of a whole document: of the document type if there is one, otherwise of
           |    * the tree root.
           |    */
           |  def rootCodec: YCodec[$tpe] = $name
           |
           |""".stripMargin
    }
    val body = s"$root$codecs$methods"
    // Imports only what the code uses, so that `-Wunused:imports` doesn't warn
    def used(names: (String, String)*): Seq[String] =
      names.collect { case (name, alias) if body.contains(alias) => s"$name as $alias" }
    val yaml = used(
      "DecodeError" -> "YDecodeError",
      "GeneratedCodec" -> "YGen",
      "LinkmlYamlCodec" -> "YCodec",
      "NodeSink" -> "YSink",
    )
    val scalaYaml = used("Node" -> "YNode", "NodeBuilder" -> "YNodeBuilder", "Tag" -> "YTag")
    val imports = Seq(
      Option.when(
        body.contains("PrefixMap") || body.contains("Uri") ||
          body.contains("Reference") || body.contains("Linkml"),
      )(
        "import eu.neverblink.linkml.runtime.*",
      ),
      Option.when(yaml.nonEmpty)(yaml.mkString("import eu.neverblink.linkml.yaml.{", ", ", "}")),
      Option.when(scalaYaml.nonEmpty)(scalaYaml.mkString("import org.virtuslab.yaml.{", ", ", "}")),
      Option.when(body.contains("YVectorMap"))(
        "import scala.collection.immutable.VectorMap as YVectorMap",
      ),
    ).flatten.mkString("\n")
    s"""package $pkg
       |
       |$imports
       |
       |/** YAML and JSON codecs for the classes and enums of the `${model.schemaName}` schema. */
       |object $objectName {
       |$body}
       |""".stripMargin
  }
}
