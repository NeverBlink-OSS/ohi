package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.protobuf.{ProtoModel, ProtobufGenerator}
import eu.neverblink.linkml.generator.protobuf.ProtoModel.*
import eu.neverblink.linkml.generator.scala.ScalaGenerator.scalaStringLiteral as scalaLiteral
import eu.neverblink.linkml.generator.scala.ScalaModel
import eu.neverblink.linkml.generator.scala.ScalaModel.{
  Builtin,
  ClassDef,
  Document,
  Role,
  ValueType,
  Wrapper,
}

/** Writes protobuf binary codecs for the classes of the Scala generator: one object with a
  * `ProtoCodec` for each message of [[ProtoModel]], and `rootCodec` for a whole document. The
  * codecs read and write the messages of the `.proto` file that the protobuf generator writes for
  * the same schema.
  *
  * The code uses only the `proto` module, which is pure Scala, so it works on the JVM, Scala.js and
  * Scala Native. Decoding checks what protobuf doesn't: that required slots are present, that enum
  * values are permissible values, and that the type designator refers to one of its classes. It
  * accepts fields in any order, repeated scalars packed or not, a singular message that appears
  * more than once (merged), and unknown fields (skipped).
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet. The codecs take the
  * place of the classes that protoc would generate.
  *
  * @param protoPackage
  *   the protobuf package; by default, the one the protobuf generator derives from the schema name
  */
final case class ProtoCodecDerivation(protoPackage: Option[String] = None) extends Derivation {

  override def files(model: ScalaModel): Seq[(String, String)] = {
    val pm = ProtoModel.build(
      model,
      protoPackage.getOrElse(ProtobufGenerator.packageOf(model.schemaName)),
    )
    val name = ProtoCodecDerivation.objectName(model)
    Seq(s"$name.scala" -> ProtoCodecWriter(pm, name).write())
  }
}

object ProtoCodecDerivation {

  /** Returns the name of the object with the codecs, such as `MetaProtoCodecs`. */
  def objectName(model: ScalaModel): String = Derivation.objectName(model, "ProtoCodecs")
}

private final class ProtoCodecWriter(pm: ProtoModel, objectName: String) {
  private val model = pm.scala

  private def ident(s: String): String = ScalaModel.ident(s)

  /** Returns the Scala type of the values of a message. */
  private def scalaTypeOf(m: Message): String = m.kind match {
    case Kind.Cls(_, impl) => impl
    case Kind.Union(c, _, _) => c.name
    case Kind.Doc(d) => d.name
  }

  private def readName(message: String): String = s"r_${ident(message)}"
  private def writeName(message: String): String = s"w_${ident(message)}"

  private def codecName(message: String): String = Derivation.valueName(message, "ProtoCodec")

  // --- Simple values ---

  private def wireName(wt: Int): String = wt match {
    case 0 => "varint"
    case 1 => "64-bit"
    case 2 => "length-delimited"
    case 5 => "32-bit"
    case _ => "?"
  }

  private def checkWire(wt: Int): String =
    s"if ((tag & 7) != $wt) r.wrongWireType(tag, ${scalaLiteral(wireName(wt))})"

  /** Returns how a union member of type `b`, other than a string, number or boolean, is held as
    * text.
    */
  private def textConv(b: Builtin): Conv = ProtoModel.scalarEnc(b) match {
    case Right(Enc.Prim(Scalar.Str, conv)) if conv != Conv.Same => conv
    case _ => throw IllegalStateException(s"No union member $b")
  }

  private def fromString(conv: Conv, s: String): String = conv match {
    case Conv.Same => s
    case Conv.Uri => s"new Uri($s)"
    case Conv.Curie => s"new Curie($s)"
    case Conv.UriOrCurie => s"PGen.uriOrCurie($s)"
    case Conv.Date => s"new LinkmlDate($s)"
    case Conv.Time => s"new LinkmlTime($s)"
    case Conv.DateTime => s"new LinkmlDateTime($s)"
    case Conv.Ref(c) => s"new Reference[$c]($s)"
    case Conv.Decimal => s"PGen.decimal($s)"
  }

  private def toString(conv: Conv, x: String): String = conv match {
    case Conv.Same => x
    case Conv.Uri | Conv.Curie | Conv.UriOrCurie => s"$x.original"
    case Conv.Date | Conv.Time | Conv.DateTime | Conv.Ref(_) => s"$x.value"
    case Conv.Decimal => s"PGen.decimalText($x)"
  }

  /** Returns the expression that reads one value of a scalar, enum or JSON encoding at `r`. */
  private def readScalar(e: Enc): String = e match {
    case Enc.Prim(Scalar.Str, conv) => fromString(conv, "r.readString()")
    case Enc.Prim(Scalar.Int32, _) => "r.readInt32()"
    case Enc.Prim(Scalar.Float, _) => "r.readFloat()"
    case Enc.Prim(Scalar.Double, _) => "r.readDouble()"
    case Enc.Prim(Scalar.Bool, _) => "r.readBool()"
    case Enc.EnumNumber(_, n) => s"${enumFromNumber(n)}(r.readInt32())"
    case Enc.EnumText(n) => s"${enumFromText(n)}(r.readString())"
    case Enc.Json(v) => s"${fromNode(v)}(PGen.readValueField(r))"
    case Enc.Msg(_, _) | Enc.Mixed => throw IllegalStateException(s"$e is not a scalar")
  }

  /** Returns the expression for the YAML node of `x`, for a slot held in a `google.protobuf.Value`.
    * See [[ProtoModel.mixed]].
    */
  private def toNodeExpr(e: Enc, x: String): String = e match {
    case Enc.Prim(Scalar.Str, conv) => s"PGen.stringNode(${toString(conv, x)})"
    case Enc.Prim(Scalar.Int32, _) => s"PGen.intNode($x)"
    case Enc.Prim(Scalar.Float, _) => s"PGen.doubleNode($x.toDouble)"
    case Enc.Prim(Scalar.Double, _) => s"PGen.doubleNode($x)"
    case Enc.Prim(Scalar.Bool, _) => s"PGen.booleanNode($x)"
    case Enc.EnumNumber(_, n) => usedEnumText += n; s"PGen.stringNode(${enumToText(n)}($x))"
    case Enc.EnumText(n) => usedEnumText += n; s"PGen.stringNode(${enumToText(n)}($x))"
    case Enc.Json(v) => s"${toNode(v)}($x)"
    case _ => throw IllegalStateException(s"$e is not held in a google.protobuf.Value")
  }

  /** Returns the expression that reads the value of a slot from `node`, a YAML node held in a
    * `google.protobuf.Value`.
    */
  private def fromNodeExpr(e: Enc, node: String): String = e match {
    case Enc.Prim(Scalar.Str, conv) => fromString(conv, s"PGen.nodeString($node)")
    case Enc.Prim(Scalar.Int32, _) => s"PGen.nodeInt($node)"
    case Enc.Prim(Scalar.Float, _) => s"PGen.nodeDouble($node).toFloat"
    case Enc.Prim(Scalar.Double, _) => s"PGen.nodeDouble($node)"
    case Enc.Prim(Scalar.Bool, _) => s"PGen.nodeBoolean($node)"
    case Enc.EnumNumber(_, n) => usedEnumText += n; s"${enumFromText(n)}(PGen.nodeString($node))"
    case Enc.EnumText(n) => usedEnumText += n; s"${enumFromText(n)}(PGen.nodeString($node))"
    case Enc.Json(v) => s"${fromNode(v)}($node)"
    case _ => throw IllegalStateException(s"$e is not held in a google.protobuf.Value")
  }

  /** Returns the statements that write `x` without a tag, for a packed list. */
  private def writeRaw(e: Enc, x: String): String = e match {
    case Enc.Prim(Scalar.Int32, _) => s"w.writeInt32($x)"
    case Enc.Prim(Scalar.Float, _) => s"w.writeFloat($x)"
    case Enc.Prim(Scalar.Double, _) => s"w.writeDouble($x)"
    case Enc.Prim(Scalar.Bool, _) => s"w.writeBool($x)"
    case Enc.EnumNumber(_, n) => s"w.writeInt32(${enumToNumber(n)}($x))"
    case _ => throw IllegalStateException(s"$e is not packed")
  }

  /** Returns the statements that write `x` as field `n`. */
  private def writeOne(n: Int, e: Enc, x: String): String = e match {
    case Enc.Prim(Scalar.Str, conv) =>
      s"w.writeTag($n, 2); w.writeString(${toString(conv, x)})"
    case Enc.Prim(s, _) => s"w.writeTag($n, ${s.wireType}); ${writeRaw(e, x)}"
    case Enc.EnumNumber(_, _) => s"w.writeTag($n, 0); ${writeRaw(e, x)}"
    case Enc.EnumText(en) => s"w.writeTag($n, 2); w.writeString(${enumToText(en)}($x))"
    case Enc.Json(v) => s"PGen.writeValueField(w, $n, ${toNode(v)}($x))"
    case Enc.Msg(m, _) => s"PGen.writeNested(w, $n)(w => ${writeName(m)}($x, w, false, false))"
    case Enc.Mixed => throw IllegalStateException("A mixed slot is written by its class")
  }

  // --- Enums ---

  private def enumFromNumber(n: String) = s"en_${ident(n)}"
  private def enumToNumber(n: String) = s"ne_${ident(n)}"
  private def enumFromText(n: String) = s"et_${ident(n)}"
  private def enumToText(n: String) = s"te_${ident(n)}"

  private val usedEnumNumber = scala.collection.mutable.LinkedHashSet.empty[String]
  private val usedEnumText = scala.collection.mutable.LinkedHashSet.empty[String]

  private def enumMethods(sb: java.lang.StringBuilder): Unit = {
    usedEnumNumber.foreach { n =>
      val e = pm.enumByScala(n)
      sb.append(s"  private def ${enumFromNumber(n)}(i: Int): $n = i match {\n")
      e.values.zipWithIndex.foreach { case ((obj, _), i) => sb.append(s"    case $i => $n.$obj\n") }
      sb.append(s"    case _ => PGen.badEnumNumber(i, ${scalaLiteral(n)})\n  }\n\n")
      sb.append(s"  private def ${enumToNumber(n)}(x: $n): Int = x match {\n")
      e.values.zipWithIndex.foreach { case ((obj, _), i) => sb.append(s"    case $n.$obj => $i\n") }
      sb.append("  }\n\n")
    }
    usedEnumText.foreach { n =>
      val e = pm.enumByScala(n)
      sb.append(s"  private def ${enumFromText(n)}(s: String): $n = s match {\n")
      e.values.foreach((obj, text) => sb.append(s"    case ${scalaLiteral(text)} => $n.$obj\n"))
      sb.append(s"    case _ => PGen.badEnum(s, ${scalaLiteral(n)})\n  }\n\n")
      sb.append(s"  private def ${enumToText(n)}(x: $n): String = x match {\n")
      e.values.foreach((obj, text) => sb.append(s"    case $n.$obj => ${scalaLiteral(text)}\n"))
      sb.append("  }\n\n")
    }
  }

  // --- google.protobuf.Value ---

  private val usedUnions = scala.collection.mutable.LinkedHashMap.empty[String, ValueType.Union]

  private def unionKey(u: ValueType.Union): String = {
    val k = u.dealiased.key
    usedUnions.getOrElseUpdate(k, u)
    k
  }

  private def fromNode(v: ValueType): String = v match {
    case ValueType.Scalar(Builtin.Any, _) => "PGen.any"
    case ValueType.Scalar(Builtin.Text, _) => "PGen.localizedText"
    case u: ValueType.Union => s"u_${unionKey(u)}"
    case _ => throw IllegalStateException(s"$v is not held in a google.protobuf.Value")
  }

  private def toNode(v: ValueType): String = v match {
    case ValueType.Scalar(Builtin.Any, _) => "PGen.anyNode"
    case ValueType.Scalar(Builtin.Text, _) => "PGen.localizedTextNode"
    case u: ValueType.Union => s"nu_${unionKey(u)}"
    case _ => throw IllegalStateException(s"$v is not held in a google.protobuf.Value")
  }

  /** Writes a decoder for each union that tries its members in order, as the YAML codec does. The
    * string member accepts only a string node.
    */
  private def unionMethods(sb: java.lang.StringBuilder): Unit = usedUnions.foreach { (k, u) =>
    val members = u.flatMembers
    val expected =
      scalaLiteral(s"value of one of the types: ${members.map(_.scalaType).mkString(", ")}")
    def tryDecode(expr: String, orElse: String) =
      s"try $expr\n    catch { case e: Throwable if PGen.isDecodeError(e) => $orElse }"
    val decode = members.foldRight(s"PGen.unionError($expected, node)") { (m, orElse) =>
      m match {
        case ValueType.Scalar(Builtin.Str, _) =>
          s"{\n      val s = PGen.unionString(node)\n      if (s ne null) s else $orElse\n    }"
        case ValueType.Scalar(Builtin.Int32, _) => tryDecode("PGen.unionInt(node)", orElse)
        case ValueType.Scalar(Builtin.Float64, _) => tryDecode("PGen.unionDouble(node)", orElse)
        case ValueType.Scalar(Builtin.Bool, _) => tryDecode("PGen.unionBoolean(node)", orElse)
        case ValueType.Scalar(b, _) =>
          tryDecode(fromString(textConv(b), "PGen.scalarString(node)"), orElse)
        case other => throw IllegalStateException(s"No union member $other")
      }
    }
    sb.append(s"  private def u_$k(node: PNode): ${u.scalaType} =\n    $decode\n\n")
    sb.append(s"  private def nu_$k(x: ${u.scalaType}): PNode = x match {\n")
    members.foreach {
      case ValueType.Scalar(b, _) =>
        val node = b match {
          case Builtin.Str => "PGen.stringNode(v)"
          case Builtin.Int32 => "PGen.intNode(v)"
          case Builtin.Float64 => "PGen.doubleNode(v)"
          case Builtin.Bool => "PGen.booleanNode(v)"
          case other => s"PGen.stringNode(${toString(textConv(other), "v")})"
        }
        sb.append(s"    case v: ${b.scalaName} => $node\n")
      case _ =>
    }
    sb.append(s"    case v => PGen.notAMember(v, ${scalaLiteral(u.scalaType)})\n  }\n\n")
  }

  // --- Messages ---

  private def readMethod(m: Message): String = m.kind match {
    case Kind.Cls(c, impl) => readClass(m, c, impl)
    case Kind.Union(c, d, members) => readUnion(c, d, members)
    case Kind.Doc(d) => readDocument(m, d)
  }

  private def writeMethod(m: Message): String = m.kind match {
    case Kind.Cls(_, _) => writeClass(m)
    case Kind.Union(c, _, members) =>
      val sb = new StringBuilder
      members.foreach { (msg, impl, _) =>
        sb.append(
          s"    if (x.isInstanceOf[$impl]) ${writeName(msg)}(x.asInstanceOf[$impl], w, skipId, true)\n",
        )
        sb.append("    else\n")
      }
      sb.append(s"    PGen.notAMember(x, ${scalaLiteral(c.name)})\n").toString
    case Kind.Doc(d) => writeDocument(m, d)
  }

  /** Returns the expression that turns the map key `id` into the value of the id field `f`, or None
    * if `f` is not a single string.
    */
  private def idValue(f: Field, id: String = "id"): Option[String] = f.enc match {
    case Enc.Prim(Scalar.Str, conv) if f.label == Label.Single => Some(fromString(conv, id))
    case _ => None
  }

  /** Returns the code that reads the fields of a message into local variables, in three parts: the
    * declarations, the `case` branches for the field numbers, and, for each field, the expression
    * for its value after the loop.
    */
  private def readFields(
      fields: Seq[Field],
      messageName: String,
  ): (String, String, Seq[String]) = {
    val decls = new StringBuilder
    val cases = new StringBuilder
    val values = fields.zipWithIndex.map { (f, i) =>
      val key = scalaLiteral(f.key)
      val sf = f.scala
      val elemType = sf.map(_.valueType.scalaType).getOrElse(f.enc match {
        case Enc.Msg(_, v) => v.scalaType
        case _ => throw IllegalStateException("A document holds messages")
      })
      pm.mixedNumber(messageName, f.key).foreach { a =>
        cases.append(s"        case $a =>\n          ${checkWire(2)}\n")
        f.label match {
          case Label.Repeated =>
            cases.append(
              s"          b$i ++= PGen.in($key)(PGen.nodeList(PGen.readValueField(r)).map(n => " +
                s"${fromNodeExpr(f.enc, "n")}))\n",
            )
          case _ =>
            cases.append(
              s"          v$i = PGen.in($key)(${fromNodeExpr(f.enc, "PGen.readValueField(r)")})\n" +
                s"          h$i = true\n",
            )
        }
      }
      cases.append(s"        case ${f.number} =>\n")
      (f.label, f.enc) match {
        case (Label.Single, Enc.Msg(msg, _)) =>
          decls.append(s"    val l$i = new PGen.Later\n")
          cases.append(s"          ${checkWire(2)}\n          l$i.add(r)\n")
          s"PGen.in($key)(l$i.read(r)(${readName(msg)}(_, null)))"
        case (Label.Single, e) =>
          decls.append(s"    var v$i: $elemType = null.asInstanceOf[$elemType]\n")
          decls.append(s"    var h$i = false\n")
          cases.append(s"          ${checkWire(e.wireType)}\n")
          cases.append(s"          v$i = PGen.in($key)(${readScalar(e)})\n          h$i = true\n")
          s"v$i"
        case (Label.Repeated, e) =>
          decls.append(s"    val b$i = Vector.newBuilder[$elemType]\n")
          e match {
            case Enc.Msg(msg, _) =>
              cases.append(s"          ${checkWire(2)}\n")
              cases.append(
                s"          b$i += PGen.in($key)(PGen.nested(r)(${readName(msg)}(_, null)))\n",
              )
            case _ if e.packed =>
              cases.append(
                s"""          if ((tag & 7) == 2) PGen.in($key) {
                   |            val old = r.pushLimit()
                   |            while (!r.atEnd) b$i += ${readScalar(e)}
                   |            r.popLimit(old)
                   |          }
                   |          else {
                   |            ${checkWire(e.wireType)}
                   |            b$i += PGen.in($key)(${readScalar(e)})
                   |          }
                   |""".stripMargin,
              )
            case _ =>
              cases.append(s"          ${checkWire(e.wireType)}\n")
              cases.append(s"          b$i += PGen.in($key)(${readScalar(e)})\n")
          }
          s"b$i.result()"
        case (Label.MapOf(simple), e) =>
          decls.append(s"    val b$i = PVectorMap.newBuilder[String, $elemType]\n")
          val (entryDecl, entryCase, entryValue) = (simple, e) match {
            case (None, Enc.Msg(msg, _)) =>
              (
                "val l = new PGen.Later",
                s"${checkWire2("t", 2)}\n                l.add(r)",
                s"l.read(r)(${readName(msg)}(_, k))",
              )
            case (Some(SimpleDict(impl, c)), _) =>
              val valueField = c.valueField.get
              val valueType = valueField.valueType.scalaType
              val args = c.fields.map { cf =>
                cf.role match {
                  case Role.Id =>
                    idValue(Field(cf.key, "", 0, encOf(cf), Label.Single, Some(cf)), "k")
                      .getOrElse("k")
                  case _ => "ev"
                }
              }
              (
                s"var ev: $valueType = null.asInstanceOf[$valueType]\n              var eh = false",
                s"${checkWire2("t", e.wireType)}\n                ev = ${readScalar(e)}\n" +
                  "                eh = true",
                s"{ if (!eh) ev = ${defaultValue(e)}; new $impl(${args.mkString(", ")}) }",
              )
            case (None, _) =>
              (
                s"var ev: $elemType = null.asInstanceOf[$elemType]\n              var eh = false",
                s"${checkWire2("t", e.wireType)}\n                ev = ${readScalar(e)}\n" +
                  "                eh = true",
                s"if (eh) ev else ${defaultValue(e)}",
              )
          }
          cases.append(
            s"""          ${checkWire(2)}
               |          PGen.in($key) {
               |            val old = r.pushLimit()
               |            var k = ""
               |            $entryDecl
               |            while (!r.atEnd) {
               |              val t = r.readTag()
               |              (t >>> 3) match {
               |                case 1 =>
               |                  ${checkWire2("t", 2)}
               |                  k = r.readString()
               |                case 2 =>
               |                  $entryCase
               |                case _ => r.skip(t)
               |              }
               |            }
               |            r.popLimit(old)
               |            b$i += ((k, PGen.in(k)($entryValue)))
               |          }
               |""".stripMargin,
          )
          s"b$i.result()"
      }
    }
    (decls.toString, cases.toString, values)
  }

  private def checkWire2(tag: String, wt: Int): String =
    s"if (($tag & 7) != $wt) r.wrongWireType($tag, ${scalaLiteral(wireName(wt))})"

  /** Returns the expression for the value that protobuf gives a missing field of encoding `e`. */
  private def defaultValue(e: Enc): String = e match {
    case Enc.Prim(Scalar.Str, conv) => fromString(conv, "\"\"")
    case Enc.Prim(Scalar.Int32, _) => "0"
    case Enc.Prim(Scalar.Float, _) => "0.0f"
    case Enc.Prim(Scalar.Double, _) => "0.0"
    case Enc.Prim(Scalar.Bool, _) => "false"
    case Enc.EnumNumber(_, n) => s"${enumFromNumber(n)}(0)"
    case Enc.EnumText(n) => s"${enumFromText(n)}(\"\")"
    case Enc.Json(v) => s"${fromNode(v)}(PGen.nullNode)"
    case Enc.Msg(_, _) | Enc.Mixed => throw IllegalStateException(s"$e has no default value")
  }

  /** Returns how the field `cf` of a case class is held in the message of its class. */
  private def encOf(cf: ScalaModel.Field): Enc =
    pm.messages.iterator.flatMap(_.fields).find(_.scala.contains(cf)).map(_.enc)
      .getOrElse(throw IllegalStateException(s"No message has the field '${cf.key}'"))

  private def loop(cases: String): String =
    s"""    while (!r.atEnd) {
       |      val tag = r.readTag()
       |      (tag >>> 3) match {
       |$cases        case _ => r.skip(tag)
       |      }
       |    }
       |""".stripMargin

  private def readClass(m: Message, c: ClassDef, impl: String): String = {
    val (decls, cases, values) = readFields(m.fields, m.name)
    val args = m.fields.zip(values).zipWithIndex.map { case ((f, value), i) =>
      val sf = f.scala.get
      val key = scalaLiteral(sf.key)
      val owner = scalaLiteral(c.linkmlName)
      val fromId = if (sf.role == Role.Id) idValue(f) else None
      // As in the YAML codec: a slot without a default, or that a `slot_usage` makes required,
      // must have a value
      val mustHave = sf.mustBePresent
      val absent = sf.default match {
        case Some(d) if !sf.required => d
        case _ => s"PGen.missing($key, $owner)"
      }
      (f.label, f.enc) match {
        case (Label.Single, Enc.Msg(_, _)) =>
          val read = sf.wrapper match {
            case Wrapper.Optional => s"new Some($value)"
            case _ => value
          }
          s"if (l$i.isEmpty) $absent else $read"
        case (Label.Single, _) =>
          val present = sf.wrapper match {
            case Wrapper.Optional => s"new Some($value)"
            case _ => value
          }
          val orElse0 = absent
          val orElse = fromId match {
            case Some(idv) =>
              val v = if (sf.wrapper == Wrapper.Optional) s"new Some($idv)" else idv
              s"if (id ne null) $v else $orElse0"
            case None => orElse0
          }
          s"if (h$i) $present else $orElse"
        case _ =>
          // protobuf has no difference between an empty list and none
          if (mustHave) s"{ val v = $value; if (v.isEmpty) PGen.missing($key, $owner); v }"
          else value
      }
    }
    s"""$decls${loop(cases)}    new $impl(
       |      ${args.mkString(",\n      ")},
       |    )
       |""".stripMargin
  }

  private def readUnion(
      c: ClassDef,
      d: Field,
      members: Seq[(String, String, Seq[String])],
  ): String = {
    val cases = members.map { (msg, _, values) =>
      s"      case ${values.map(scalaLiteral).mkString(" | ")} => ${readName(msg)}(r, id)\n"
    }.mkString
    s"""    val start = r.pos
       |    var d: String = null
       |    while (!r.atEnd) {
       |      val tag = r.readTag()
       |      if (tag == ${(d.number << 3) | 2}) d = r.readString() else r.skip(tag)
       |    }
       |    r.pos = start
       |    if (d eq null) PGen.noDesignator(${scalaLiteral(d.key)}, ${scalaLiteral(c.linkmlName)})
       |    d match {
       |$cases      case _ => PGen.unknownDesignator(d, ${scalaLiteral(d.key)}, ${scalaLiteral(
        c.linkmlName,
      )})
       |    }
       |""".stripMargin
  }

  private def readDocument(m: Message, d: Document): String = {
    val (decls, cases, values) = readFields(m.fields, m.name)
    val value = d.wrapper match {
      case Wrapper.Optional => s"if (l0.isEmpty) None else new Some(${values.head})"
      case Wrapper.Many => values.head
      case _ => s"new ${d.name}(${values.head})"
    }
    s"$decls${loop(cases)}    $value\n"
  }

  /** Returns the statements that write field `f` of `x`. */
  private def writeField(f: Field, x: String): String = {
    val n = f.number
    f.label match {
      case Label.Single =>
        val sf = f.scala
        sf.map(_.wrapper) match {
          case Some(Wrapper.Optional) =>
            s"    if ($x ne None) { ${writeOne(n, f.enc, s"$x.get")} }\n"
          case Some(Wrapper.FalseByDefault) => s"    if ($x) { ${writeOne(n, f.enc, x)} }\n"
          case None =>
            // The `value` of a document that may be null
            s"    if ($x ne None) { ${writeOne(n, f.enc, s"$x.get")} }\n"
          case _ =>
            sf.flatMap(_.skippedDefault) match {
              case Some(default) => s"    if ($x != $default) { ${writeOne(n, f.enc, x)} }\n"
              case None => s"    ${writeOne(n, f.enc, x)}\n"
            }
        }
      case Label.Repeated if f.enc.packed =>
        s"""    if ($x.nonEmpty) {
           |      w.writeTag($n, 2)
           |      val st = w.beginLen()
           |      val it = $x.iterator
           |      while (it.hasNext) ${writeRaw(f.enc, "it.next()")}
           |      w.endLen(st)
           |    }
           |""".stripMargin
      case Label.Repeated =>
        s"""    {
           |      val it = $x.iterator
           |      while (it.hasNext) {
           |        val e = it.next()
           |        ${writeOne(n, f.enc, "e")}
           |      }
           |    }
           |""".stripMargin
      case Label.MapOf(simple) =>
        val value = (simple, f.enc) match {
          case (Some(SimpleDict(_, c)), e) =>
            val vf = c.valueField.get
            writeOne(2, e, s"v.${vf.scalaName}")
          case (None, Enc.Msg(msg, _)) =>
            s"PGen.writeNested(w, 2)(w => ${writeName(msg)}(v, w, true, false))"
          case (None, e) => writeOne(2, e, "v")
        }
        s"""    $x.foreachEntry { (k, v) =>
           |      PGen.writeNested(w, $n) { w =>
           |        w.writeTag(1, 2)
           |        w.writeString(k)
           |        $value
           |      }
           |    }
           |""".stripMargin
    }
  }

  private def writeClass(m: Message): String =
    m.fieldsByNumber.map { f =>
      val sf = f.scala.get
      val x = s"x.${sf.scalaName}"
      val plain = writeField(f, x)
      val stmt = pm.mixedNumber(m.name, f.key) match {
        case None => plain
        case Some(a) =>
          val asValue = (f.label, sf.wrapper) match {
            case (Label.Repeated, _) =>
              s"if ($x.nonEmpty) PGen.writeValueField(w, $a, PGen.listNode($x.map(e => " +
                s"${toNodeExpr(f.enc, "e")})))"
            case (_, Wrapper.Optional) =>
              s"if ($x ne None) PGen.writeValueField(w, $a, ${toNodeExpr(f.enc, s"$x.get")})"
            case (_, Wrapper.FalseByDefault) =>
              s"if ($x) PGen.writeValueField(w, $a, ${toNodeExpr(f.enc, x)})"
            case _ => s"PGen.writeValueField(w, $a, ${toNodeExpr(f.enc, x)})"
          }
          s"    if (mixed) $asValue\n    else {\n$plain    }\n"
      }
      if (sf.role == Role.Id) s"    if (!skipId) {\n$stmt    }\n" else stmt
    }.mkString

  private def writeDocument(m: Message, d: Document): String = {
    val f = m.fields.head
    d.wrapper match {
      case Wrapper.Optional | Wrapper.Many => writeField(f, "x")
      case _ => writeField(f, "x.entries")
    }
  }

  // --- The file ---

  def write(): String = {
    val methods = new java.lang.StringBuilder
    pm.messages.foreach { m =>
      val t = scalaTypeOf(m)
      methods.append(s"  private def ${readName(m.name)}(r: PReader, id: String): $t = {\n")
        .append(readMethod(m)).append("  }\n\n")
      methods.append(
        s"  private def ${writeName(m.name)}(x: $t, w: PWriter, skipId: Boolean, mixed: Boolean)" +
          ": Unit = {\n",
      ).append(writeMethod(m)).append("  }\n\n")
    }
    // Enum and union methods are known once the messages are written
    pm.messages.flatMap(_.fields).map(_.enc).foreach {
      case Enc.EnumNumber(_, n) => usedEnumNumber += n
      case Enc.EnumText(n) => usedEnumText += n
      case _ =>
    }
    enumMethods(methods)
    unionMethods(methods)

    val sb = new java.lang.StringBuilder
    sb.append(s"package ${model.pkg}\n\n")
    sb.append(
      """import eu.neverblink.linkml.runtime.*
        |import eu.neverblink.linkml.proto.{
        |  GeneratedProto as PGen,
        |  ProtoCodec as PCodec,
        |  ProtoReader as PReader,
        |  ProtoWriter as PWriter,
        |}
        |import org.virtuslab.yaml.Node as PNode
        |import scala.collection.immutable.VectorMap as PVectorMap
        |
        |""".stripMargin,
    )
    sb.append(
      s"/** The protobuf binary codecs of the classes of the `${model.schemaName}` schema. */\n",
    )
    sb.append(s"object $objectName {\n\n")
    if (pm.notExpressible.nonEmpty) {
      sb.append("  // Left out, as protobuf can't hold them:\n")
      pm.notExpressible.foreach((what, why) =>
        sb.append(s"  // - $what: ${why.replaceAll("[\r\n]+", " ")}\n"),
      )
      sb.append('\n')
    }
    pm.root match {
      case Some(r) =>
        val m = pm.messageByName(r)
        sb.append("  /** The codec of a whole document. */\n")
        sb.append(s"  def rootCodec: PCodec[${scalaTypeOf(m)}] = ${codecName(r)}\n\n")
      case None =>
        sb.append(
          "  // No codec for a whole document: the schema has no tree root that protobuf can hold\n\n",
        )
    }
    pm.messages.foreach { m =>
      val t = scalaTypeOf(m)
      sb.append(s"  implicit lazy val ${codecName(m.name)}: PCodec[$t] =\n")
      sb.append(
        s"    new PGen.Of[$t](${readName(m.name)}(_, null), ${writeName(m.name)}(_, _, false, false))\n\n",
      )
    }
    sb.append(methods)
    sb.append("}\n")
    sb.toString
  }
}
