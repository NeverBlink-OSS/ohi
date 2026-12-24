package eu.neverblink.linkml.generator.protobuf

import eu.neverblink.linkml.generator.scala.ScalaModel
import eu.neverblink.linkml.generator.scala.ScalaModel.*

import scala.collection.mutable

/** The protobuf messages and enums of a schema, and how each field of the Scala classes is held in
  * them. [[ProtobufGenerator]] writes them as a `.proto` file, and the codec derivation of the
  * `scaladerive` generator writes the Scala code that reads and writes them. Both read this, so the
  * two always agree on names, numbers and types.
  *
  * It is built from the [[ScalaModel]] of the classes, as the codecs go with those classes. How
  * LinkML maps to protobuf:
  *
  *   - A concrete class is a message with a field per slot. A class with a type designator, whose
  *     slots can hold several classes, also has a message with the slots of all of them: the
  *     designator tells which class a value is, as in LinkML's JSON. So the JSON of a message is
  *     the same as LinkML's JSON.
  *   - Every single-valued scalar field is `optional`, so that a value of `0`, `false` or `""` is
  *     still written and can be told apart from a missing slot.
  *   - The field number of a slot is its `rank`. A slot with no rank gets a number by its key, the
  *     same in every message, in the order the keys first appear in the schema, skipping the ranks
  *     of all slots and protobuf's reserved range. The classes of a type designator must give a
  *     slot key the same number, so that the bytes of a class are also the bytes of its polymorphic
  *     message. Many schemas use ranks only to order slots, with ranks that can't be field numbers:
  *     0, or the same rank for two slots of a class. If at least one rank in the schema can't be a
  *     field number, no rank is used, and [[ranksIgnored]] states why.
  *   - Field numbers stay the same across schema versions only if every slot has a valid rank.
  *     Adding a class or slot, or adding or changing a rank, can renumber the slots that have no
  *     rank, and one invalid rank renumbers every slot. Enum values are numbered by their order, so
  *     inserting or reordering permissible values changes their numbers. Data written with one
  *     version of the schema can then be read wrongly with another.
  *   - Each field has a `json_name` of the slot key, so that the protobuf JSON has LinkML's keys.
  *   - An enum is a protobuf enum whose value names are the permissible values, if they can be
  *     names: identifiers unique in the package. Otherwise it is a `string`, which the codec
  *     checks.
  *   - `decimal` is a `string` with the decimal number, so that no digit is lost.
  *   - `linkml:Any`, localized strings and `union_of` types are a `google.protobuf.Value`, which
  *     has the same JSON as in LinkML.
  *   - A list or dict document is a message with one field: `entries`, or `value` for a document
  *     that may be null.
  *   - A slot that the classes of a type designator hold with different types, such as an integer
  *     in one and a string in another, is a `google.protobuf.Value` in the message of the
  *     designator, with a field number of its own: [[mixed]]. The message of each class keeps its
  *     own type for it.
  *
  * What can't be held is listed in [[notExpressible]], with the reason, and left out along with
  * every message that holds it.
  */
final case class ProtoModel(
    pkg: String,
    scala: ScalaModel,
    messages: Seq[ProtoModel.Message],
    enums: Seq[ProtoModel.ProtoEnum],
    root: Option[String],
    notExpressible: Seq[(String, String)],
    mixed: Map[(String, String), Int] = Map.empty,
    ranksIgnored: Option[String] = None,
) {
  lazy val messageByName: Map[String, ProtoModel.Message] = messages.map(m => m.name -> m).toMap
  lazy val enumByScala: Map[String, ProtoModel.ProtoEnum] = enums.map(e => e.scalaName -> e).toMap

  def usesValue: Boolean = messages.exists(_.fields.exists(_.usesValue))

  /** Returns the field number of the slot `key` in the type designator's message, where the class
    * message `message` holds it as a `google.protobuf.Value`. See [[mixed]].
    */
  def mixedNumber(message: String, key: String): Option[Int] = mixed.get((message, key))
}

object ProtoModel {

  /** A scalar type of protobuf, with the wire type of its values. */
  enum Scalar(val protoType: String, val wireType: Int) {
    case Str extends Scalar("string", 2)
    case Int32 extends Scalar("int32", 0)
    case Float extends Scalar("float", 5)
    case Double extends Scalar("double", 1)
    case Bool extends Scalar("bool", 0)

    /** Whether repeated values are packed. */
    def packable: Boolean = this != Str
  }

  /** How a string or scalar becomes the Scala value. */
  enum Conv {
    case Same
    case Uri
    case Curie
    case UriOrCurie
    case Date
    case Time
    case DateTime
    case Ref(className: String)
    case Decimal
  }

  /** How a value of a field is held. */
  enum Enc {

    /** A protobuf scalar. */
    case Prim(scalar: Scalar, conv: Conv)

    /** A protobuf enum: the number is the index of the permissible value. */
    case EnumNumber(protoEnum: String, scalaEnum: String)

    /** A string that must be one of the permissible values. */
    case EnumText(scalaEnum: String)

    /** A message of a class, or of a class with a type designator. */
    case Msg(message: String, valueType: ValueType)

    /** A `google.protobuf.Value`. */
    case Json(valueType: ValueType)

    /** A `google.protobuf.Value` that holds a slot that the classes of a type designator hold with
      * different types.
      */
    case Mixed

    def protoType: String = this match {
      case Prim(s, _) => s.protoType
      case EnumNumber(e, _) => e
      case EnumText(_) => "string"
      case Msg(m, _) => m
      case Json(_) | Mixed => "google.protobuf.Value"
    }

    def wireType: Int = this match {
      case Prim(s, _) => s.wireType
      case EnumNumber(_, _) => 0
      case _ => 2
    }

    /** Whether a repeated field of this is packed. */
    def packed: Boolean = this match {
      case Prim(s, _) => s.packable
      case EnumNumber(_, _) => true
      case _ => false
    }
  }

  /** How the values of a field are laid out. */
  enum Label {

    /** One value, with presence: `optional` for a scalar, plain for a message. */
    case Single

    case Repeated

    /** `map<string, ...>`. With `simple`, each value is the `@value` field alone. */
    case MapOf(simple: Option[SimpleDict])
  }

  /** A dict of a class that has only an id and a value: a `map<string, value>`.
    *
    * @param impl
    *   the case class of the values
    */
  final case class SimpleDict(impl: String, classDef: ClassDef)

  /** A field of a message.
    *
    * @param name
    *   the field name in protobuf
    * @param number
    *   the field number
    * @param scala
    *   the field of the case class, or None for the field of a document message
    * @param enc
    *   how each value is held; for a [[Label.MapOf]], the value of the map
    */
  final case class Field(
      key: String,
      name: String,
      number: Int,
      enc: Enc,
      label: Label,
      scala: Option[ScalaModel.Field],
  ) {
    def usesValue: Boolean = enc.isInstanceOf[Enc.Json] || enc == Enc.Mixed

    def protoType: String = label match {
      case Label.Single => enc.protoType
      case Label.Repeated => enc.protoType
      case Label.MapOf(_) => s"map<string, ${enc.protoType}>"
    }
  }

  enum Kind {

    /** The message of a case class. */
    case Cls(classDef: ClassDef, impl: String)

    /** The message of a class with a type designator, with the fields of all its members.
      *
      * @param members
      *   the message of each case class it can be, and the designator values that select it
      */
    case Union(classDef: ClassDef, designator: Field, members: Seq[(String, String, Seq[String])])

    /** The message of a document that isn't a single object. */
    case Doc(document: Document)
  }

  final case class Message(name: String, kind: Kind, fields: Seq[Field]) {
    def fieldsByNumber: Seq[Field] = fields.sortBy(_.number)
  }

  /** An enum.
    *
    * @param protoName
    *   the name of the protobuf enum, or None when the enum is held as a string
    * @param values
    *   the Scala object name and the text of each permissible value, in order
    */
  final case class ProtoEnum(
      scalaName: String,
      protoName: Option[String],
      values: Seq[(String, String)],
  )

  /** Protobuf, Java and JavaScript words that a value name can't be, so that the generated code of
    * each language compiles. A Java enum also gets `UNRECOGNIZED`.
    */
  private val reservedNames: Set[String] = Set(
    // protobuf
    "syntax",
    "import",
    "weak",
    "public",
    "package",
    "option",
    "optional",
    "required",
    "repeated",
    "group",
    "oneof",
    "map",
    "extensions",
    "to",
    "max",
    "reserved",
    "enum",
    "message",
    "extend",
    "service",
    "rpc",
    "stream",
    "returns",
    "true",
    "false",
    "inf",
    "nan",
    // Java
    "abstract",
    "assert",
    "boolean",
    "break",
    "byte",
    "case",
    "catch",
    "char",
    "class",
    "const",
    "continue",
    "default",
    "do",
    "double",
    "else",
    "extends",
    "final",
    "finally",
    "float",
    "for",
    "goto",
    "if",
    "implements",
    "instanceof",
    "int",
    "interface",
    "long",
    "native",
    "new",
    "null",
    "private",
    "protected",
    "return",
    "short",
    "static",
    "strictfp",
    "super",
    "switch",
    "synchronized",
    "this",
    "throw",
    "throws",
    "transient",
    "try",
    "void",
    "volatile",
    "while",
    "var",
    "record",
    "yield",
    "sealed",
    "permits",
    "UNRECOGNIZED",
    // JavaScript
    "delete",
    "export",
    "function",
    "in",
    "let",
    "typeof",
    "with",
    "await",
    "arguments",
    "eval",
  )

  private def isIdentifier(s: String): Boolean =
    s.nonEmpty && (s.head.isLetter || s.head == '_') && s.head < 0x80 &&
      s.forall(c => c < 0x80 && (c.isLetterOrDigit || c == '_'))

  /** The highest field number. */
  val maxNumber: Int = (1 << 29) - 1

  /** Field numbers that protobuf keeps for itself. */
  val reservedNumbers: Range = 19000 to 19999

  /** The JSON name that protobuf gives a field by default: without underscores, and with the letter
    * after each in upper case.
    */
  def defaultJsonName(name: String): String = {
    val sb = new StringBuilder
    var upper = false
    name.foreach { c =>
      if (c == '_') upper = true
      else {
        sb.append(if (upper) c.toUpper else c)
        upper = false
      }
    }
    sb.toString
  }

  /** `s` as a protobuf identifier: other characters are `_`, and a leading digit gets `_`. */
  def identifier(s: String): String = {
    val id = s.map(c => if (c < 0x80 && (c.isLetterOrDigit || c == '_')) c else '_')
    if (id.isEmpty) "_" else if (id.head.isDigit) "_".concat(id) else id
  }

  /** Returns how a value of the runtime type `b` is held, or why it can't be held as a scalar. */
  def scalarEnc(b: Builtin): Either[String, Enc] = b match {
    case Builtin.Str | Builtin.NcName => Right(Enc.Prim(Scalar.Str, Conv.Same))
    case Builtin.Int32 => Right(Enc.Prim(Scalar.Int32, Conv.Same))
    case Builtin.Float32 => Right(Enc.Prim(Scalar.Float, Conv.Same))
    case Builtin.Float64 => Right(Enc.Prim(Scalar.Double, Conv.Same))
    case Builtin.Bool => Right(Enc.Prim(Scalar.Bool, Conv.Same))
    case Builtin.Decimal => Right(Enc.Prim(Scalar.Str, Conv.Decimal))
    case Builtin.Uri => Right(Enc.Prim(Scalar.Str, Conv.Uri))
    case Builtin.Curie => Right(Enc.Prim(Scalar.Str, Conv.Curie))
    case Builtin.UriOrCurie => Right(Enc.Prim(Scalar.Str, Conv.UriOrCurie))
    case Builtin.Date => Right(Enc.Prim(Scalar.Str, Conv.Date))
    case Builtin.Time => Right(Enc.Prim(Scalar.Str, Conv.Time))
    case Builtin.DateTime => Right(Enc.Prim(Scalar.Str, Conv.DateTime))
    case Builtin.Any | Builtin.Text => Left("json")
    case Builtin.Unknown(base) => Left(s"the type '$base' has no known base")
  }

  /** Builds the protobuf model of `scala` in the package `pkg`. */
  def build(scala: ScalaModel, pkg: String): ProtoModel = Builder(scala, pkg).build()

  private final class Builder(model: ScalaModel, pkg: String) {

    private val notExpressible = mutable.LinkedHashMap.empty[String, String]

    // --- Names ---

    private val takenNames = mutable.HashSet.empty[String]

    private def freeName(base: String): String = {
      var n = identifier(base)
      while (takenNames.contains(n)) n = n.concat("_")
      takenNames += n
      n
    }

    private val implMessageName = mutable.HashMap.empty[String, String]
    private val unionMessageName = mutable.HashMap.empty[String, String]

    // --- Field numbers ---

    private val numbers = mutable.LinkedHashMap.empty[String, Int]

    /** See [[ProtoModel.mixed]]. */
    private val mixed = mutable.HashMap.empty[(String, String), Int]

    /** Why the ranks are not field numbers, if they aren't: the first rank that can't be one. */
    private lazy val ranksIgnored: Option[String] =
      model.classes.iterator.flatMap { c =>
        c.implName.flatMap(i => rankProblem(model.classByImpl(i).fields))
          .map(p => s"class ${c.linkmlName}: $p")
          .orElse(
            c.designator.flatMap(_ => unionRankProblem(c.name))
              .map(p => s"class ${c.linkmlName}, with its type designator: $p"),
          )
      }.nextOption()

    /** The rank of a slot, if ranks are field numbers. */
    private def rankOf(f: ScalaModel.Field): Option[Int] = f.rank.filter(_ => ranksIgnored.isEmpty)

    /** The ranks of all slots, which the numbers of slots with no rank skip. */
    private lazy val ranks: Set[Int] = model.classes.flatMap(_.fields.flatMap(rankOf)).toSet

    private var lastNumber = 0

    /** The number of a slot with no rank, by its key. */
    private def numberOf(key: String): Int = numbers.getOrElseUpdate(
      key, {
        lastNumber += 1
        while (ranks.contains(lastNumber) || ProtoModel.reservedNumbers.contains(lastNumber))
          lastNumber += 1
        lastNumber
      },
    )

    /** Returns why the ranks of fields in one message can't be field numbers, if they can't. */
    private def rankProblem(fields: Seq[ScalaModel.Field]): Option[String] =
      fields.collectFirst {
        case f if f.rank.exists(r => r < 1 || r > ProtoModel.maxNumber) =>
          s"its slot '${f.key}' has rank ${f.rank.get}, and a field number must be from 1 to " +
            ProtoModel.maxNumber
        case f if f.rank.exists(ProtoModel.reservedNumbers.contains) =>
          s"its slot '${f.key}' has rank ${f.rank.get}, and field numbers " +
            s"${ProtoModel.reservedNumbers.start} to ${ProtoModel.reservedNumbers.end} are " +
            "reserved for protobuf"
      }.orElse(
        fields.filter(_.rank.isDefined).groupBy(_.rank.get).toSeq.sortBy(_._1).collectFirst {
          case (r, fs) if fs.sizeIs > 1 =>
            s"its slots ${fs.map(f => s"'${f.key}'").distinct.mkString(" and ")} have the same " +
              s"rank $r, which is their field number"
        },
      )

    /** Returns why the ranks of the classes of the type designator `n` can't be field numbers. The
      * classes must give each slot key the same rank, as the designator's message has one field per
      * key.
      */
    private def unionRankProblem(n: String): Option[String] = {
      val d = model.classByName(n).designator.get
      val keys = mixedKeys(n)
      val fields = d.members.flatMap(m => model.classByImpl(m._1).fields)
        .filterNot(f => keys.contains(f.key))
      fields.groupBy(_.key).toSeq.sortBy(_._1).collectFirst {
        case (k, fs) if fs.map(_.rank).distinct.sizeIs > 1 =>
          s"its classes give the slot '$k' different ranks, which are field numbers: " +
            fs.map(_.rank.fold("none")(_.toString)).distinct.mkString(", ")
      }.orElse(rankProblem(fields.distinctBy(_.key)))
    }

    // --- Enums ---

    /** The enums that can be protobuf enums: their values are identifiers, unique in the package
      * and not the name of a type.
      */
    private lazy val protoEnums: Seq[ProtoEnum] = {
      val candidates = model.enums.filter(e =>
        e.cases.map(_._2).forall(t => isIdentifier(t) && !reservedNames.contains(t)),
      )
      val count = mutable.HashMap.empty[String, Int]
      candidates.foreach(_.cases.foreach((_, t) => count(t) = count.getOrElse(t, 0) + 1))
      val typeNames = model.typeNames.map(identifier)
      val ok = candidates
        .filter(_.cases.forall((_, t) => count(t) == 1 && !typeNames.contains(t)))
        .map(_.name)
        .toSet
      model.enums.map { e =>
        ProtoEnum(e.name, Option.when(ok(e.name))(freeName(e.name)), e.cases)
      }
    }

    private lazy val enumByScala = protoEnums.map(e => e.scalaName -> e).toMap

    // --- Encodings ---

    /** Returns the members of a union in the order the codec tries them, or why the codec can't
      * read it.
      */
    def unionMembers(u: ValueType.Union): Either[String, Seq[ValueType]] = {
      val members = u.flatMembers
      members.collectFirst {
        case ValueType.Scalar(
              b @ (Builtin.Float32 | Builtin.Decimal | Builtin.Any | Builtin.Text |
              Builtin.Unknown(_)),
              _,
            ) =>
          s"a union_of type with a member of type ${b.scalaName}"
        case m if !m.isInstanceOf[ValueType.Scalar] =>
          s"a union_of type with a member that isn't a scalar: ${m.scalaType}"
      } match {
        case Some(problem) => Left(problem)
        case None => Right(members)
      }
    }

    /** How a value of `v` is held, or why it can't be. Classes are looked up in [[expressible]]. */
    private def enc(v: ValueType): Either[String, Enc] = v match {
      case ValueType.Scalar(b, _) =>
        scalarEnc(b) match {
          case Left("json") => Right(Enc.Json(v))
          case other => other
        }
      case u: ValueType.Union => unionMembers(u).map(_ => Enc.Json(v))
      case ValueType.Ref(c) => Right(Enc.Prim(Scalar.Str, Conv.Ref(c)))
      case ValueType.Enum(n) =>
        enumByScala.get(n) match {
          case Some(ProtoEnum(_, Some(p), _)) => Right(Enc.EnumNumber(p, n))
          case Some(_) => Right(Enc.EnumText(n))
          case None => Left(s"the enum '$n' has no permissible values")
        }
      case ValueType.Impl(n) =>
        problemOf(v) match {
          case Some(p) => Left(p)
          case None => Right(Enc.Msg(implMessageName(n), v))
        }
      case ValueType.Interface(n) =>
        problemOf(v) match {
          case Some(p) => Left(p)
          case None => Right(Enc.Msg(unionMessageName(n), v))
        }
    }

    // --- Which classes can be messages ---

    /** Why a class or class with a type designator can't be a message, by its value type. Set by
      * [[findProblems]].
      */
    private val problems = mutable.HashMap.empty[ValueType, String]

    private def problemOf(v: ValueType): Option[String] = v match {
      case ValueType.Impl(n) if !model.classByImpl.contains(n) => Some(s"there is no class '$n'")
      case ValueType.Interface(n) if !model.classByName.get(n).exists(_.designator.isDefined) =>
        Some(s"'$n' is abstract and has no type designator to tell its classes apart")
      case _ => problems.get(v)
    }

    private def classTypes: Seq[ValueType] =
      model.classes.flatMap(c =>
        c.implName.map(ValueType.Impl(_)).toSeq ++
          c.designator.map(_ => ValueType.Interface(c.name)),
      )

    private def fieldsOf(v: ValueType): Seq[ScalaModel.Field] = v match {
      case ValueType.Impl(n) => model.classByImpl(n).fields
      case ValueType.Interface(n) =>
        model.classByName(n).designator.get.members.flatMap(m => model.classByImpl(m._1).fields)
      case _ => Nil
    }

    /** Marks the classes that hold something that can't be held, at any depth, until nothing
      * changes.
      */
    private def findProblems(): Unit = {
      var changed = true
      while (changed) {
        changed = false
        classTypes.filterNot(problems.contains).foreach { v =>
          val direct: Option[String] = v match {
            case ValueType.Interface(n) =>
              val d = model.classByName(n).designator.get
              d.members.collectFirst {
                case (m, _) if problemOf(ValueType.Impl(m)).isDefined =>
                  s"its class '$m' can't be a message: ${problemOf(ValueType.Impl(m)).get}"
              }.orElse(unionConflict(n)).orElse(designatorProblem(n))
            case _ => None
          }
          val p = direct.orElse(fieldsOf(v).iterator.flatMap { f =>
            enc(f.valueType).left.toOption.map(p => s"its slot '${f.key}' can't be held: $p")
          }.nextOption())
          p.foreach { problem =>
            problems(v) = problem
            changed = true
          }
        }
      }
    }

    /** Returns a problem if the type designator of `n` is not a single string in all its classes.
      * The designator's message needs it to pick the class.
      */
    private def designatorProblem(n: String): Option[String] = {
      val d = model.classByName(n).designator.get
      val ok = d.members.forall { (m, _) =>
        model.classByImpl(m).fields.find(_.key == d.key).exists(f =>
          f.wrapper != Wrapper.Many && !f.wrapper.isInstanceOf[Wrapper.Dict] &&
            (enc(f.valueType) match {
              case Right(Enc.Prim(Scalar.Str, _)) => true
              case _ => false
            }),
        )
      }
      Option.when(!ok)(s"its type designator '${d.key}' is not a single string in all its classes")
    }

    /** The slot keys that the classes of a type designator hold with different types. */
    private def mixedKeys(n: String): Set[String] = {
      val d = model.classByName(n).designator.get
      d.members.flatMap(m => model.classByImpl(m._1).fields).groupBy(_.key).collect {
        case (k, fs) if fs.map(f => s"${f.wrapper}:${shapeOf(f.valueType)}").distinct.sizeIs > 1 =>
          k
      }.toSet
    }

    /** Returns a problem if the classes of `n` hold a slot with different types and, in one of
      * them, it is a class or a dict. The codec holds such a slot as a `google.protobuf.Value` and
      * only supports scalars and lists of them there.
      */
    private def unionConflict(n: String): Option[String] = {
      val d = model.classByName(n).designator.get
      val keys = mixedKeys(n)
      d.members.iterator.flatMap { (m, _) =>
        model.classByImpl(m).fields.iterator.filter(f => keys.contains(f.key)).flatMap { f =>
          val scalar = !f.wrapper.isInstanceOf[Wrapper.Dict] &&
            (enc(f.valueType) match {
              case Right(Enc.Msg(_, _)) => false
              case _ => true
            })
          Option.when(!scalar)(
            s"its classes have the slot '${f.key}' with different types, and in '$m' it holds " +
              "objects, which a google.protobuf.Value for all of them can't",
          )
        }
      }.nextOption()
    }

    /** Returns the shape of a value type as protobuf holds it: all references are strings. */
    private def shapeOf(v: ValueType): String = v match {
      case ValueType.Ref(_) => "ref"
      case other => other.scalaType
    }

    // --- Messages ---

    private def label(f: ScalaModel.Field): Label = f.wrapper match {
      case Wrapper.Plain | Wrapper.Optional | Wrapper.FalseByDefault => Label.Single
      case Wrapper.Many => Label.Repeated
      case Wrapper.Dict(DictForm.Simple) =>
        f.valueType match {
          case ValueType.Impl(n) =>
            val c = model.classByImpl(n)
            val onlyIdAndValue = c.fields.forall(_.role != Role.Regular) &&
              c.fields.exists(v =>
                v.role == Role.Value && (v.wrapper == Wrapper.Plain) &&
                  (enc(v.valueType) match {
                    case Right(
                          Enc.Prim(_, _) | Enc.EnumNumber(_, _) | Enc.EnumText(_) | Enc.Json(_),
                        ) =>
                      true
                    case _ => false
                  }),
              )
            Label.MapOf(Option.when(onlyIdAndValue)(SimpleDict(n, c)))
          case _ => Label.MapOf(None)
        }
      case Wrapper.Dict(DictForm.Compact) => Label.MapOf(None)
    }

    /** Returns a field name for `key` that is not yet used in the message. protoc rejects two
      * fields with the same name or the same default JSON name, such as `DERFunction` and
      * `DER_Function`.
      */
    private def fieldName(key: String, names: mutable.HashSet[String]): String = {
      val base = identifier(key)
      def taken(n: String) =
        names.contains(n.toLowerCase) || names.contains("json:".concat(defaultJsonName(n)))
      var name = base
      var i = 2
      while (taken(name)) {
        name = s"${base}_$i"
        i += 1
      }
      names += name.toLowerCase
      names += "json:".concat(defaultJsonName(name))
      name
    }

    /** The message field of a Scala field, whose type is known to be expressible.
      *
      * Two slots of a class can have the same key, which LinkML JSON can't tell apart. The later
      * one gets a number and a JSON name of its own: its field name.
      */
    private def field(f: ScalaModel.Field, names: mutable.HashSet[String]): Field = {
      val l = label(f)
      val e = l match {
        case Label.MapOf(Some(SimpleDict(_, c))) =>
          enc(c.valueField.get.valueType).toOption.get
        case _ => enc(f.valueType).toOption.get
      }
      val name = fieldName(f.key, names)
      if (names.add("key:".concat(f.key)))
        Field(f.key, name, rankOf(f).getOrElse(numberOf(f.key)), e, l, Some(f))
      else
        Field(
          name,
          name,
          rankOf(f).getOrElse(numberOf(s"${f.key}\u0000${f.scalaName}")),
          e,
          l,
          Some(f),
        )
    }

    def build(): ProtoModel = {
      // Message names first, so that fields can refer to them
      model.classes.foreach { c =>
        c.implName.foreach(impl => implMessageName(impl) = freeName(impl))
      }
      model.classes.foreach { c =>
        if (c.designator.isDefined) unionMessageName(c.name) = freeName(c.name)
      }
      model.enums.foreach(e => takenNames += identifier(e.name))
      protoEnums: Unit
      model.document.foreach(d => takenNames += identifier(d.name))
      findProblems()

      // Numbers in the order keys first appear, in all classes, expressible or not, so that
      // removing a problem doesn't renumber the other fields
      model.classes.foreach(_.fields.foreach(f => if (rankOf(f).isEmpty) numberOf(f.key)))

      val messages = mutable.ArrayBuffer.empty[Message]
      model.classes.foreach { c =>
        c.implName.foreach { impl =>
          problemOf(ValueType.Impl(impl)) match {
            case Some(p) => notExpressible(s"class ${c.linkmlName}") = p
            case None =>
              val names = mutable.HashSet.empty[String]
              messages += Message(
                implMessageName(impl),
                Kind.Cls(c, impl),
                c.fields.map(field(_, names)),
              )
          }
        }
        c.designator.foreach { d =>
          problemOf(ValueType.Interface(c.name)) match {
            case Some(p) =>
              notExpressible(s"class ${c.linkmlName}, with its type designator") = p
            case None =>
              val names = mutable.HashSet.empty[String]
              val keys = mixedKeys(c.name)
              val fields = d.members.flatMap(m => model.classByImpl(m._1).fields)
                .distinctBy(_.key).map { f =>
                  if (!keys.contains(f.key)) field(f, names)
                  else {
                    val number = numberOf(f.key.concat("\u0000mixed"))
                    d.members.foreach(m => mixed((implMessageName(m._1), f.key)) = number)
                    names += "key:".concat(f.key)
                    Field(f.key, fieldName(f.key, names), number, Enc.Mixed, Label.Single, None)
                  }
                }
              val designator = fields.find(_.key == d.key).getOrElse(
                throw IllegalStateException(s"No designator '${d.key}' in ${c.name}"),
              )
              messages += Message(
                unionMessageName(c.name),
                Kind.Union(
                  c,
                  designator,
                  d.members.map((m, values) => (implMessageName(m), m, values)),
                ),
                fields,
              )
          }
        }
      }
      val document = model.document.flatMap { d =>
        enc(d.element) match {
          case Left(p) =>
            notExpressible(s"document ${d.name}") = p
            None
          case Right(e) =>
            val (key, l) = d.wrapper match {
              case Wrapper.Optional => ("value", Label.Single)
              case Wrapper.Many => ("entries", Label.Repeated)
              case _ => ("entries", Label.MapOf(None))
            }
            Some(Message(freeName(d.name), Kind.Doc(d), Seq(Field(key, key, 1, e, l, None))))
        }
      }
      messages ++= document
      val root = document.map(_.name).orElse(
        model.treeRoot.flatMap(v => enc(v).toOption).collect { case Enc.Msg(m, _) => m },
      )
      ProtoModel(
        pkg,
        model,
        messages.toSeq,
        protoEnums,
        root,
        notExpressible.toSeq,
        mixed.toMap,
        ranksIgnored,
      )
    }
  }
}
