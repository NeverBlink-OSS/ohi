package eu.neverblink.linkml.generator.pybridge

import eu.neverblink.linkml.generator.options.{ScalaErrorHandling, ScalaGeneratorOptions}
import eu.neverblink.linkml.generator.pydantic.PydanticRenamer
import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.schemaview.*

/** Options of [[PyBridgeGenerator]].
  *
  * @param package
  *   the Scala package of the classes that [[ScalaGenerator]] generated, where the bridge goes too
  * @param implementation
  *   the Scala object that implements the functions trait of the schema, such as
  *   `example.LibraryImpl`. Without one, the schema's functions are not bridged.
  * @param library
  *   the file name of the shared library, next to the Python module, by default
  *   `lib<schema>_bridge.so`. Several schemas can share one library.
  * @param prefix
  *   the prefix of the C symbols and the name of the Python module (`<prefix>_bridge`), by default
  *   the schema name. Schemas that share a library need different prefixes.
  */
final case class PyBridgeOptions(
    `package`: String,
    implementation: Option[String] = None,
    library: Option[String] = None,
    prefix: Option[String] = None,
)

/** Generates bindings that let Python use the Scala classes of a schema, compiled with Scala Native
  * into a shared library, in the style of PyO3.
  *
  *   - `<Schema>Bridge.scala`, the C ABI of the classes: a constructor and a getter for each field
  *     of each concrete class, and a function for each function of the schema, which calls the
  *     [[PyBridgeOptions.implementation]].
  *   - `<schema>_bridge.py`, a frozen, pydantic-like Python class for each class, an `Enum` for
  *     each enum, and a Python function for each function, all on top of `linkml_bridge`.
  *
  * Values stay in Scala. Python holds handles, reads the fields of an object one at a time, and
  * sees lists and maps as lazy views. A value that came from Scala goes back to it as its handle.
  *
  * Fields of strings, integers, floats, doubles, booleans, enums and inlined classes cross as
  * themselves. URIs, CURIEs, references, dates, decimals, language strings, unions of types and
  * `linkml:Any` cross as text, with a conversion on each side (see [[Elem.Text]]). Any other field
  * can only be read, as the Scala `toString` of its value. A class with such a field that is
  * required cannot be built from Python.
  */
final class PyBridgeGenerator(using sv: SchemaView) {
  import PyBridgeGenerator.*

  private val scalaGen = ScalaGenerator()

  /** The Scala side, and the Python module that calls it through ctypes. */
  def generate(options: PyBridgeOptions): Seq[(String, String)] = {
    val model = Model(options, scalaOptions(options))
    Seq(
      s"${model.bridgeObject}.scala" -> ScalaSide(model).file,
      s"${model.prefix}_bridge.py" -> PythonSide(model).file,
    )
  }

  /** The Python side as a CPython extension instead of ctypes: `_<schema>_cext.c`, which includes
    * `pybridge_cext.h` and links against the shared library, and the `<schema>_bridge.py` that goes
    * with it. The Scala side is the one [[generate]] makes.
    */
  def generateCext(options: PyBridgeOptions): Seq[(String, String)] = {
    val model = Model(options, scalaOptions(options))
    Seq(
      s"_${model.prefix}_cext.c" -> CSide(model).file,
      s"${model.prefix}_bridge.py" -> PythonCextSide(model).file,
    )
  }

  private def scalaOptions(options: PyBridgeOptions) = ScalaGeneratorOptions(
    `package` = options.`package`,
    errorHandling = ScalaErrorHandling.Annotation,
  )

  // The model of what is bridged, shared by both sides

  private final class Model(val options: PyBridgeOptions, val scalaOptions: ScalaGeneratorOptions) {
    val prefix: String = options.prefix.getOrElse(cName(sv.root.name))
    val bridgeObject: String = Case.baseToPascal(Case.base(sv.root.name)) + "Bridge"

    val classes: Vector[ClassView] =
      sv.classes.values.filterNot(_.isAny).toVector.sortBy(cv => sv.elementOrder(cv.cls))
    val concrete: Vector[ClassView] = classes.filter(_.isConcrete)
    val enums: Vector[EnumView] = sv.enums.values
      .filter(ScalaGenerator.definesEnum)
      .toVector
      .sortBy(ev => sv.elementOrder(ev._enum))
    val functions: Vector[FunctionView] =
      if options.implementation.isEmpty then Vector.empty
      else sv.functions.values.toVector.sortBy(fv => sv.elementOrder(fv.function))

    /** The classes that functions declare as errors, each once. */
    val errors: Vector[ClassView] = functions.flatMap(_.errors).distinctBy(_.name)

    /** A hash of the Scala code of the exports: their names, signatures, and what they mean, such
      * as the order of enum values and of classes. The library returns it from
      * `<prefix>_abi_fingerprint`, and the Python side checks it on loading, so a module is never
      * used with a library made from another version of the schema.
      */
    lazy val fingerprint: Long = PyBridgeGenerator.fnv1a64(ScalaSide(this).exports)

    /** Whether the constructor of [[cv]] takes its arguments packed in an array of 8-byte words,
      * instead of as C parameters: for a class with so many fields, such as `slot_definition` of
      * the metamodel, that they would pass the limit of 254 parameter slots of a Scala method.
      */
    def packed(cv: ClassView): Boolean = fields(cv).map(PyBridgeGenerator.arity).sum > PackedArity

    def values(ev: EnumView): Seq[PermissibleValue] = ev._enum.permissibleValues.values.toSeq

    /** The classes as [[ScalaGenerator]] prints them, by LinkML name. */
    private val classDefs: Map[String, ScalaModel.ClassDef] =
      scalaGen.model(scalaOptions).classes.map(c => c.linkmlName -> c).toMap

    /** The fields of the case class of the concrete class [[cv]], in constructor order. */
    def fields(cv: ClassView): Seq[Field] = modelFields(cv, cv.sortedNarrowedAttributeViews)

    /** The parameters of the method generated for [[fv]]. They are the slots of a class, which the
      * Scala model has as it has any class. The model narrows a slot whose range or cardinality is
      * invalid back to the parent's, but the method doesn't, so then the two would differ.
      */
    def parameters(fv: FunctionView): Seq[Field] =
      fv.parameters.foldFast(Seq.empty[Field]) { cv =>
        if (!cv.sortedNarrowedAttributeViews.corresponds(cv.sortedAttributeViews)(_ eq _)) {
          throw IllegalStateException(
            s"Function '${fv.name}' has a parameter whose range or cardinality is invalid",
          )
        }
        modelFields(cv, cv.sortedAttributeViews)
      }

    /** The fields of [[cv]] in the Scala model, with the attribute each comes from. */
    private def modelFields(cv: ClassView, attributes: Seq[AttributeView]): Seq[Field] = {
      val defs = classDefs(cv.name).fields
      if (defs.map(_.key) != attributes.map(_.slotView.aliasedName)) {
        throw IllegalStateException(s"The fields of the Scala model of '${cv.name}' are out of order")
      }
      attributes.zip(defs).map(field)
    }

    def caseClass(cv: ClassView): String = classDefs(cv.name).implName.get

    /** Whether Python can build the class: no field that it cannot send must be left without a
      * default.
      */
    def constructible(cv: ClassView): Boolean =
      fields(cv).forall(f => f.elem != Elem.Other || f.hasState)

    /** Whether a value whose range is [[cv]] can be of another class, so Python has to ask which.
      */
    def polymorphic(cv: ClassView): Boolean = !cv.isConcrete || cv.hasDescendants

    def scalaEnum(ev: EnumView): String = scalaGen.enumName(ev)

    /** The type designator of [[cv]], as `model_validate` uses it to pick the class: the Python
      * field, each designator value with the class it names, and whether the field is required.
      * None if the class has no designator, or one whose values do not name classes.
      */
    def designator(cv: ClassView): Option[(String, Seq[(String, ClassView)], Boolean)] =
      cv.typeDesignatorView.flatMap { d =>
        val members = cv.typeDesignatorMembers.filter(c => classes.exists(_.name == c.name))
        Option.when(members.nonEmpty && members.forall(_.typeDesignatorValues.nonEmpty))(
          (
            PydanticRenamer.attribute(d.slotView.aliasedName, _ => false),
            members.flatMap(c => c.typeDesignatorValues.map(_ -> c)),
            d.slotView.slot.required,
          ),
        )
      }

    def scalaMember(ev: EnumView, pv: PermissibleValue): String =
      s"${scalaGen.enumName(ev)}.${scalaGen.permissibleValueName(ev, pv)}"

    def scalaFunction(fv: FunctionView): String = scalaGen.functionName(fv)

    def exceptionClass(cv: ClassView): String = scalaGen.exceptionName(cv)

    /** What a function returns. */
    def returns(fv: FunctionView): Elem = fv.returns.foldFast(Elem.Unit) {
      case cv: ClassView => if cv.isAny then anyElem else Elem.Obj(cv)
      case tv: TypeView => typeElem(tv, scalaGen.typeToRuntime(tv))
      case ev: EnumView => if ScalaGenerator.definesEnum(ev) then Elem.Enum(ev) else Elem.Str
      case _ => Elem.Other
    }

    private def field(pair: (AttributeView, ScalaModel.Field)): Field = {
      val (av, sf) = pair
      val wrap = sf.wrapper match {
        // A Boolean that is false by default is a plain Boolean in Scala, with a default
        case ScalaModel.Wrapper.Plain | ScalaModel.Wrapper.FalseByDefault => Wrap.Plain
        case ScalaModel.Wrapper.Optional => Wrap.Opt
        case ScalaModel.Wrapper.Many => Wrap.List
        case ScalaModel.Wrapper.Dict(_) => Wrap.Dict
      }
      val elemType = sf.valueType.scalaType
      val elem = av match {
        case c: ClassInlineAttributeView if !c.classView.isAny => Elem.Obj(c.classView)
        case _: ClassInlineAttributeView | _: AnyView => anyElem
        case r: ClassReferenceAttributeView =>
          val idIsInt = r.identifierView.typeView.runtimeType == IntegerType
          Elem.Text(
            v => s"$rt.$elemType($v)",
            v => s"$v.value",
            if idIsInt then PyText.IntId else PyText.Plain,
          )
        case t: TypeAttributeView => typeElem(t.typeView, elemType)
        case e: EnumAttributeView =>
          if ScalaGenerator.definesEnum(e.enumView) then Elem.Enum(e.enumView) else Elem.Str
      }
      val linkml = av.slotView.name
      Field(
        linkml = linkml,
        c = cName(linkml),
        py = PydanticRenamer.attribute(av.slotView.aliasedName, _ => false),
        scala = sf.scalaName,
        elemType = elemType,
        elem = elem,
        wrap = wrap,
        default = sf.default,
        description = av.slotView.slot.description.map(_.plain),
      )
    }
  }

  /** The package of the runtime classes, in full, as a schema may have a class of the same name. */
  private val rt = "_root_.eu.neverblink.linkml.runtime"

  /** `linkml:Any`, whose Scala value holds YAML text, which JSON is a subset of. */
  private val anyElem: Elem = Elem.Text(v => s"$rt.LinkmlAny($v)", v => s"$v.value", PyText.Json)

  /** What a value of a type is. A type derived with `typeof` is a Scala alias of its base, so it is
    * bridged as the base.
    *
    * @param scalaType
    *   the Scala type of a value, which a union needs to cast to
    */
  private def typeElem(tv: TypeView, scalaType: String): Elem =
    if tv.isUnion then
      unionFlags(tv).fold(Elem.Other)(flags =>
        Elem.Text(
          v => s"pb.union($v, \"$flags\").asInstanceOf[$scalaType]",
          v => s"pb.json($v)",
          PyText.Json,
        ),
      )
    else
      tv.runtimeType match {
        case StringType | NcNameType => Elem.Str
        case IntegerType => Elem.I32
        case FloatType => Elem.F32
        case DoubleType => Elem.F64
        case BooleanType => Elem.Bool
        case DecimalType =>
          Elem.Text(v => s"_root_.scala.math.BigDecimal($v)", v => s"$v.toString", PyText.Decimal)
        case UriType => Elem.Text(v => s"$rt.Uri($v)", v => s"$v.original", PyText.Plain)
        case CurieType => Elem.Text(v => s"$rt.Curie($v)", v => s"$v.original", PyText.Plain)
        case UriOrCurieType =>
          Elem.Text(v => s"pb.uriOrCurie($v)", v => s"$v.original", PyText.Plain)
        case DateType => Elem.Text(v => s"$rt.LinkmlDate($v)", v => s"$v.value", PyText.Iso)
        case DateTimeType => Elem.Text(v => s"$rt.LinkmlDateTime($v)", v => s"$v.value", PyText.Iso)
        case TimeType => Elem.Text(v => s"$rt.LinkmlTime($v)", v => s"$v.value", PyText.Iso)
        case LocalizedTextType =>
          Elem.Text(v => s"pb.localizedText($v)", v => s"pb.localizedJson($v)", PyText.Json)
        case AnyType => anyElem
        case UnknownType => Elem.Other
      }

  /** The kinds of JSON values that a union of types takes, as `Bridge.union` reads them: `s` for
    * strings, `i` integers, `f` floats, `d` doubles, `n` decimals and `b` booleans. None if a
    * member is of another type, such as a date.
    */
  private def unionFlags(tv: TypeView): Option[String] = {
    val flags = tv.unionAlternatives.map(m =>
      if m.isUnion then None
      else
        m.runtimeType match {
          case StringType | NcNameType => Some("s")
          case IntegerType => Some("i")
          case FloatType => Some("f")
          case DoubleType => Some("d")
          case DecimalType => Some("n")
          case BooleanType => Some("b")
          case _ => None
        },
    )
    Option.when(flags.forall(_.isDefined))(flags.flatten.distinct.mkString)
  }

  // The Scala side

  private final class ScalaSide(m: Model) {
    private val p = m.prefix

    /** The exports of the schema. */
    def exports: String = {
      val parts = Vector.newBuilder[String]
      m.enums.foreach(ev => parts += enumCode(ev))
      parts += classOf
      m.concrete.foreach(cv => parts += classCode(cv))
      m.functions.foreach(fv => parts += functionCode(fv))
      parts.result().mkString("\n\n")
    }

    def file: String = {
      val impl = m.options.implementation.fold("")(i =>
        s"\n  private def impl: ${scalaGen.functionsTraitName(sv)} = $i\n",
      )
      s"""// Generated by ohi LinkML (Python bridge) from ${sv.root.id.original}
         |// DO NOT EDIT.
         |
         |package ${m.options.`package`}
         |
         |import _root_.eu.neverblink.linkml.pybridge.Bridge as pb
         |
         |import _root_.scala.scalanative.unsafe as sn
         |
         |/** The C ABI of the `${sv.root.name}` schema, for its Python bridge. */
         |object ${m.bridgeObject} {
         |$impl
         |  /** A hash of the exports below, which the Python side checks on loading the library. */
         |  @sn.exported("${p}_abi_fingerprint")
         |  def abiFingerprint(): sn.CLongLong = ${m.fingerprint}L
         |
         |$exports
         |}
         |""".stripMargin
    }

    private def enumCode(ev: EnumView): String = {
      val name = m.scalaEnum(ev)
      val members = m.values(ev).map(pv => m.scalaMember(ev, pv))
      val cases = members.zipWithIndex.map((v, i) => s"    case $v => $i").mkString("\n")
      val c = cName(ev.name)
      s"""  private val ${c}Values: Array[$name] = Array(${members.mkString(", ")})
         |
         |  private def ${c}Ordinal(value: $name): Int = value match {
         |$cases
         |  }
         |
         |  @sn.exported("${p}_seq_get_$c")
         |  def seqGet$c(h: sn.CLongLong, i: sn.CLongLong): sn.CInt =
         |    pb.guard(0)(${c}Ordinal(pb.seq(h)(i.toInt).asInstanceOf[$name]))
         |
         |  @sn.exported("${p}_seq_from_$c")
         |  def seqFrom$c(ordinals: sn.Ptr[sn.CLongLong], n: sn.CLongLong): sn.CLongLong =
         |    pb.guard(0L)(pb.handle(Vector.tabulate(n.toInt)(i => ${c}Values(ordinals(i).toInt))))""".stripMargin
    }

    private def classOf: String = {
      val cases = m.concrete.zipWithIndex
        .map((cv, i) => s"      case _: ${m.caseClass(cv)} => $i")
        .mkString("\n")
      s"""  /** Which concrete class the value of a handle is, as its position in the Python module. */
         |  @sn.exported("${p}_class_of")
         |  def classOf(h: sn.CLongLong): sn.CInt = pb.guard(-1) {
         |    pb.value(h) match {
         |$cases
         |      case _ => -1
         |    }
         |  }""".stripMargin
    }

    private def classCode(cv: ClassView): String = {
      val impl = m.caseClass(cv)
      val c = s"${p}_${cName(cv.name)}"
      val fields = m.fields(cv)
      val getters = fields.map { f =>
        val read = s"pb.get[$impl](h).${f.scala}"
        val (extra, result, body) = getter(f, read)
        val zero = result match {
          case "sn.CLongLong" => "0L"
          case "sn.CDouble" => "0.0"
          case "sn.CInt" => "0"
          case "Unit" => "()"
          case _ => s"null: $result"
        }
        // A getter has no error parameters: on an exception, the guard sets the error flag
        s"""  @sn.exported("${c}_get_${f.c}")
           |  def ${c}_get_${f.c}(h: sn.CLongLong$extra): $result = pb.guard($zero) {
           |    $body
           |  }""".stripMargin
      }
      val constructor =
        if !m.constructible(cv) then Nil
        else {
          val params = fields.flatMap(paramDecls)
          val args = fields
            .filter(f => f.elem != Elem.Other)
            .map(f => s"        ${f.scala} = ${argValue(f)},")
          val call =
            if args.isEmpty then s"$impl()" else s"$impl(\n${args.mkString("\n")}\n      )"
          // A packed constructor reads each parameter from its word of `args`
          val (signature, unpack) =
            if !m.packed(cv) then (params, Nil)
            else
              (
                Seq("args: sn.Ptr[sn.CLongLong]"),
                params.zipWithIndex.map { (param, i) =>
                  val (name, tpe) = param.split(": ", 2) match { case Array(n, t) => (n, t) }
                  val read = tpe match {
                    case "sn.Ptr[Byte]" => "argPtr"
                    case "sn.CSize" => "argSize"
                    case "sn.CDouble" => "argDouble"
                    case "sn.CInt" => "argInt"
                    case "sn.CLongLong" => "argLong"
                  }
                  s"      val $name = pb.$read(args, $i)"
                },
              )
          Seq(s"""  @sn.exported("${c}_new")
                 |  def ${c}_new(
                 |${(signature ++ errorParams).map("      " + _ + ",").mkString("\n")}
                 |  ): sn.CLongLong =
                 |    try {
                 |${unpack.mkString("\n")}
                 |      val value = $call
                 |      pb.ok(code, error)
                 |      pb.handle(value)
                 |    } catch {
                 |      case t: Throwable =>
                 |        pb.fail(code, error, -1, t)
                 |        0L
                 |    }""".stripMargin)
        }
      (getters ++ constructor).mkString("\n\n")
    }

    private val errorParams = Seq("code: sn.Ptr[sn.CInt]", "error: sn.Ptr[sn.CLongLong]")

    /** The extra parameters, the C result type and the body of the getter of [[f]]. */
    private def getter(f: Field, read: String): (String, String, String) = {
      val len = ", len: sn.Ptr[sn.CSize]"
      val present = ", present: sn.Ptr[sn.CInt]"
      f.wrap match {
        case Wrap.List =>
          f.elem match {
            case Elem.Text(_, encode, _) =>
              ("", "sn.CLongLong", s"pb.seqHandle($read.map(v => ${encode("v")}))")
            case _ => ("", "sn.CLongLong", s"pb.seqHandle($read)")
          }
        case Wrap.Dict =>
          f.elem match {
            case Elem.Text(_, encode, _) =>
              ("", "sn.CLongLong", s"pb.mapHandle($read.map((k, v) => k -> ${encode("v")}))")
            case _ => ("", "sn.CLongLong", s"pb.mapHandle($read)")
          }
        case Wrap.Plain =>
          f.elem match {
            case Elem.Str => (len, "sn.Ptr[Byte]", s"pb.returnString($read, len)")
            case Elem.Text(_, encode, _) =>
              (len, "sn.Ptr[Byte]", s"pb.returnString(${encode(read)}, len)")
            case Elem.Other => (len, "sn.Ptr[Byte]", s"pb.returnString($read.toString, len)")
            case Elem.I32 => ("", "sn.CLongLong", s"$read.toLong")
            case Elem.F32 => ("", "sn.CDouble", s"pb.floatToDouble($read)")
            case Elem.F64 => ("", "sn.CDouble", s"$read.toDouble")
            case Elem.Bool => ("", "sn.CInt", s"if $read then 1 else 0")
            case Elem.Enum(ev) => ("", "sn.CInt", s"${cName(ev.name)}Ordinal($read)")
            case Elem.Obj(_) => ("", "sn.CLongLong", s"pb.handle($read)")
            case Elem.Unit => ("", "Unit", "()")
          }
        case Wrap.Opt =>
          f.elem match {
            case Elem.Str => (len, "sn.Ptr[Byte]", s"pb.returnString($read.orNull, len)")
            case Elem.Text(_, encode, _) =>
              (len, "sn.Ptr[Byte]", s"pb.returnString($read.map(v => ${encode("v")}).orNull, len)")
            case Elem.Other =>
              (len, "sn.Ptr[Byte]", s"pb.returnString($read.map(_.toString).orNull, len)")
            case Elem.I32 =>
              (
                present,
                "sn.CLongLong",
                s"$read match {\n      case Some(v) => !present = 1; v.toLong\n      case None => !present = 0; 0L\n    }",
              )
            case Elem.F32 | Elem.F64 =>
              val toDouble = if f.elem == Elem.F32 then "pb.floatToDouble(v)" else "v.toDouble"
              (
                present,
                "sn.CDouble",
                s"$read match {\n      case Some(v) => !present = 1; $toDouble\n      case None => !present = 0; 0.0\n    }",
              )
            case Elem.Bool => ("", "sn.CInt", s"$read.fold(-1)(v => if v then 1 else 0)")
            case Elem.Enum(ev) => ("", "sn.CInt", s"$read.fold(-1)(${cName(ev.name)}Ordinal)")
            case Elem.Obj(_) => ("", "sn.CLongLong", s"$read.fold(0L)(pb.handle)")
            case Elem.Unit => ("", "Unit", "()")
          }
      }
    }

    /** The C parameters that carry the value of [[f]]. */
    private def paramDecls(f: Field): Seq[String] = {
      val n = f.arg
      val value = f.wrap match {
        case Wrap.List | Wrap.Dict => Seq(s"$n: sn.CLongLong")
        case _ =>
          f.elem match {
            case Elem.Str | Elem.Text(_, _, _) =>
              Seq(s"${n}Ptr: sn.Ptr[Byte]", s"${n}Len: sn.CSize")
            case Elem.I32 | Elem.Obj(_) => Seq(s"$n: sn.CLongLong")
            case Elem.F32 | Elem.F64 => Seq(s"$n: sn.CDouble")
            case Elem.Bool | Elem.Enum(_) => Seq(s"$n: sn.CInt")
            case Elem.Other | Elem.Unit => Nil
          }
      }
      if f.elem == Elem.Other then Nil
      else value ++ Option.when(f.hasState)(s"${n}State: sn.CInt")
    }

    /** The Scala value of one element from its C parameters. */
    private def single(f: Field): String = f.elem match {
      case Elem.Str => s"pb.utf8(${f.arg}Ptr, ${f.arg}Len)"
      case Elem.Text(decode, _, _) => decode(s"pb.utf8(${f.arg}Ptr, ${f.arg}Len)")
      case Elem.I32 => s"pb.toInt(${f.arg})"
      case Elem.F32 => s"${f.arg}.toFloat"
      case Elem.F64 => s"${f.arg}"
      case Elem.Bool => s"${f.arg} != 0"
      case Elem.Enum(ev) => s"${cName(ev.name)}Values(${f.arg})"
      case Elem.Obj(_) => s"pb.get[${f.elemType}](${f.arg})"
      case Elem.Other | Elem.Unit => "???"
    }

    /** How a value of a list or a map, of static type `Any`, becomes the element type. */
    private def element(f: Field, v: String): String = f.elem match {
      case Elem.Str => s"$v.asInstanceOf[String]"
      case Elem.Text(decode, _, _) => decode(s"$v.asInstanceOf[String]")
      case Elem.I32 => s"pb.asInt($v)"
      case Elem.F32 => s"pb.asDouble($v).toFloat"
      case Elem.F64 => s"pb.asDouble($v)"
      case Elem.Bool => s"pb.asBoolean($v)"
      case Elem.Enum(_) | Elem.Obj(_) => s"$v.asInstanceOf[${f.elemType}]"
      case Elem.Other | Elem.Unit => "???"
    }

    private def collection(f: Field): String = f.wrap match {
      case Wrap.List =>
        f.elem match {
          case Elem.Str => s"pb.strings(${f.arg})"
          case Elem.Text(decode, _, _) => s"pb.strings(${f.arg}).map(s => ${decode("s")})"
          case Elem.I32 => s"pb.ints(${f.arg})"
          case Elem.F32 => s"pb.floats(${f.arg})"
          case Elem.F64 => s"pb.doubles(${f.arg})"
          case Elem.Bool => s"pb.booleans(${f.arg})"
          case _ => s"pb.objects[${f.elemType}](${f.arg})"
        }
      case _ => s"pb.map(${f.arg}).map((k, v) => k -> ${element(f, "v")})"
    }

    private def argValue(f: Field): String = {
      val default = f.default.getOrElse("None")
      f.wrap match {
        case Wrap.List | Wrap.Dict =>
          if f.hasState then s"if ${f.arg}State == 0 then $default else ${collection(f)}"
          else collection(f)
        case Wrap.Opt =>
          s"${f.arg}State match {\n          case 0 => $default\n          case 1 => None\n          case _ => Some(${single(f)})\n        }"
        case Wrap.Plain =>
          if f.hasState then s"if ${f.arg}State == 0 then $default else ${single(f)}"
          else single(f)
      }
    }

    private def functionCode(fv: FunctionView): String = {
      val params = m.parameters(fv)
      val returns = m.returns(fv)
      val c = s"${p}_fn_${cName(fv.name)}"
      val (lenParam, result, convert, zero) = returns match {
        case Elem.Obj(_) => (Nil, "sn.CLongLong", "pb.handle(result)", "0L")
        case Elem.Str =>
          (Seq("len: sn.Ptr[sn.CSize]"), "sn.Ptr[Byte]", "pb.returnString(result, len)", "null")
        case Elem.Text(_, encode, _) =>
          (
            Seq("len: sn.Ptr[sn.CSize]"),
            "sn.Ptr[Byte]",
            s"pb.returnString(${encode("result")}, len)",
            "null",
          )
        case Elem.Other =>
          (
            Seq("len: sn.Ptr[sn.CSize]"),
            "sn.Ptr[Byte]",
            "pb.returnString(result.toString, len)",
            "null",
          )
        case Elem.I32 => (Nil, "sn.CLongLong", "result.toLong", "0L")
        case Elem.F32 => (Nil, "sn.CDouble", "pb.floatToDouble(result)", "0.0")
        case Elem.F64 => (Nil, "sn.CDouble", "result.toDouble", "0.0")
        case Elem.Bool => (Nil, "sn.CInt", "if result then 1 else 0", "0")
        case Elem.Enum(ev) => (Nil, "sn.CInt", s"${cName(ev.name)}Ordinal(result)", "0")
        case Elem.Unit => (Nil, "Unit", "()", "()")
      }
      val decls = params.flatMap(paramDecls) ++ lenParam ++ errorParams
      val args = params
        .filter(f => f.elem != Elem.Other)
        .map(f => s"        ${f.scala} = ${argValue(f)},")
        .mkString("\n")
      val declared = fv.errors.zipWithIndex.map { (cv, i) =>
        s"""      case e: ${m.exceptionClass(cv)} =>
           |        pb.fail(code, error, ${i + 1}, e.error)
           |        $zero""".stripMargin
      }
      s"""  @sn.exported("$c")
         |  def $c(
         |${decls.map("      " + _ + ",").mkString("\n")}
         |  ): $result =
         |    try {
         |      val result = impl.${m.scalaFunction(fv)}(
         |$args
         |      )
         |      pb.ok(code, error)
         |      $convert
         |    } catch {
         |${(declared :+ s"      case t: Throwable =>\n        pb.fail(code, error, -1, t)\n        $zero").mkString(
          "\n",
        )}
         |    }""".stripMargin
    }
  }

  // The Python side

  private final class PythonSide(m: Model) {
    private val p = m.prefix
    private val signatures = Vector.newBuilder[String]
    private val functionKinds = Vector.newBuilder[String]

    private def declare(name: String, args: Seq[String], result: String): Unit =
      signatures += s"    \"$name\": ([${args.mkString(", ")}], $result),"

    def pyClass(cv: ClassView): String = PydanticRenamer.className(cv)
    def pyEnum(ev: EnumView): String = PydanticRenamer.enumName(ev)

    def file: String = {
      val enums = m.enums.map(enumCode)
      val classes = parentsFirst(m.classes).map(classCode)
      val kinds = m.classes.flatMap(cv =>
        if cv.isConcrete then m.fields(cv).map(f => kindLine(s"${pyClass(cv)}_${f.py}", f)) else Nil,
      )
      val functions = m.functions.map(functionCode)
      val modelFields =
        m.concrete.map(cv => s"${pyClass(cv)}.model_fields = _fields_${pyClass(cv)}()")
      val errors = errorClasses
      // Every getter, constructor and function, for ctypes
      val concreteList = m.concrete.map(pyClass).mkString(", ")
      val wrappers = m.classes.filter(m.polymorphic).map { cv =>
        s"""def _wrap_${pyClass(cv)}(h: int) -> ${pyClass(cv)}:
           |    position = _dll.${p}_class_of(h)
           |    if position < 0:
           |        _lib.release(h)
           |        raise RuntimeError("a Scala value of a class the bridge does not know")
           |    return _CONCRETE[position]._wrap(h)""".stripMargin
      }
      declare(s"${p}_class_of", Seq("c_int64"), "c_int")
      m.enums.foreach { ev =>
        val c = cName(ev.name)
        declare(s"${p}_seq_get_$c", Seq("c_int64", "c_int64"), "c_int")
        declare(s"${p}_seq_from_$c", Seq("c_void_p", "c_int64"), "c_int64")
      }
      val enumKinds = m.enums.map { ev =>
        val c = cName(ev.name)
        s"_K_${pyEnum(ev)} = EnumKind(${pyEnum(ev)}, _dll.${p}_seq_get_$c, _dll.${p}_seq_from_$c)"
      }
      val body = Seq(
        enums.mkString("\n\n\n"),
        classes.mkString("\n\n\n"),
        errors.mkString("\n\n\n"),
        functions.mkString("\n\n\n"),
      ).filter(_.nonEmpty).mkString("\n\n\n")
      val envVar = s"${p.toUpperCase}_BRIDGE_LIB"
      s"""# Generated by ohi LinkML (Python bridge) from ${sv.root.id.original}
         |# DO NOT EDIT.
         |\"\"\"Python classes for the `${sv.root.name}` schema, backed by its Scala classes.\"\"\"
         |
         |from __future__ import annotations
         |
         |import ctypes as _ct
         |import datetime
         |import decimal
         |import enum
         |import os
         |from collections.abc import Mapping, Sequence
         |from ctypes import POINTER, byref, c_char_p, c_double, c_int, c_int64, c_size_t, c_void_p
         |from typing import Any
         |
         |import linkml_bridge as _b
         |from linkml_bridge import (
         |    BOOL, FLOAT, INT, OTHER, STR, BridgeModel, EnumKind, FieldInfo, LazyMap, LazySeq, ObjKind,
         |    load_library, number_enum,
         |)
         |
         |_lib = load_library(
         |    "$envVar",
         |    os.path.join(os.path.dirname(__file__), "${m.options.library.getOrElse(
          s"lib${p}_bridge.so",
        )}"),
         |)
         |_b.check_fingerprint(_lib, "${p}_abi_fingerprint", ${m.fingerprint}, ${pyString(
          sv.root.name,
        )})
         |_dll = _lib.dll
         |
         |
         |class _Model(BridgeModel):
         |    __slots__ = ()
         |    _lib = _lib
         |
         |
         |$body
         |
         |
         |_CONCRETE: list[type[BridgeModel]] = [$concreteList]
         |
         |${wrappers.mkString("\n\n\n")}
         |
         |${enumKinds.mkString("\n")}
         |${kinds.mkString("\n")}
         |${functionKinds.result().mkString("\n")}
         |
         |${(modelFields ++ designatorLines).mkString("\n")}
         |
         |_lib.declare({
         |${signatures.result().mkString("\n")}
         |})
         |""".stripMargin
    }

    /** For each class with a type designator, the line that tells `model_validate` about it. */
    def designatorLines: Vector[String] = m.classes.flatMap { cv =>
      m.designator(cv).map { (field, members, required) =>
        val table = members.map((v, c) => s"${pyString(v)}: ${pyClass(c)}").mkString(", ")
        s"${pyClass(cv)}._designator = (${pyString(field)}, {$table}, ${
            if required then "True" else "False"
          })"
      }
    }

    /** An exception class for each error that a function declares. */
    def errorClasses: Vector[String] = m.errors.map { cv =>
      val name = PydanticRenamer.errorName(cv)
      s"""class $name(Exception):
         |    \"\"\"The error `${cv.name}`, raised by a function that lists it in its `errors`.\"\"\"
         |
         |    def __init__(self, error: ${pyClass(cv)}) -> None:
         |        super().__init__(error)
         |        self.error = error""".stripMargin
    }

    /** The classes in their order, but each after its `is_a` parent and mixins, as Python needs the
      * base classes first.
      */
    def parentsFirst(classes: Vector[ClassView]): Vector[ClassView] = {
      val done = scala.collection.mutable.LinkedHashSet.empty[String]
      def visit(cv: ClassView): Unit =
        if !done.contains(cv.name) then {
          (cv.cls.isA ++ cv.cls.mixins).flatMap(r => sv.classes.get(r.value)).foreach(visit)
          done += cv.name
        }
      classes.foreach(visit)
      val byName = classes.map(cv => cv.name -> cv).toMap
      done.toVector.flatMap(byName.get)
    }

    def enumCode(ev: EnumView): String = {
      val members = m.values(ev).map { pv =>
        s"    ${PydanticRenamer.member(pv.text)} = ${pyString(pv.text)}"
      }
      s"""@number_enum
         |class ${pyEnum(ev)}(str, enum.Enum):
         |${docstring(ev._enum.description.map(_.plain), "    ")}${members.mkString(
          "\n",
        )}""".stripMargin
    }

    /** The Python expression that wraps a handle of class [[cv]]. */
    private def wrap(cv: ClassView): String =
      if m.polymorphic(cv) then s"_wrap_${pyClass(cv)}" else s"${pyClass(cv)}._wrap"

    def elemHint(e: Elem): String = e match {
      case Elem.Str | Elem.Other => "str"
      case Elem.Text(_, _, t) => t.readHint
      case Elem.I32 => "int"
      case Elem.F32 | Elem.F64 => "float"
      case Elem.Bool => "bool"
      case Elem.Enum(ev) => pyEnum(ev)
      case Elem.Obj(cv) => pyClass(cv)
      case Elem.Unit => "None"
    }

    def readHint(f: Field): String = f.wrap match {
      case Wrap.Plain => elemHint(f.elem)
      case Wrap.Opt => s"${elemHint(f.elem)} | None"
      case Wrap.List => s"Sequence[${elemHint(f.elem)}]"
      case Wrap.Dict => s"Mapping[str, ${elemHint(f.elem)}]"
    }

    def argHint(f: Field): String = {
      val e = f.elem match {
        case Elem.Obj(cv) => s"${pyClass(cv)} | Mapping[str, Any]"
        case Elem.Enum(ev) => s"${pyEnum(ev)} | str"
        case Elem.Text(_, _, t) => t.argHint
        case other => elemHint(other)
      }
      f.wrap match {
        case Wrap.Plain => e
        case Wrap.Opt => s"$e | None"
        case Wrap.List => s"Sequence[$e]"
        case Wrap.Dict => s"Mapping[str, $e]"
      }
    }

    private def kindExpr(e: Elem): String = e match {
      case Elem.Str => "STR"
      case Elem.Text(_, _, t) => s"_b.${t.kind}"
      case Elem.I32 => "INT"
      case Elem.F32 | Elem.F64 => "FLOAT"
      case Elem.Bool => "BOOL"
      case Elem.Enum(ev) => s"_K_${pyEnum(ev)}"
      case Elem.Obj(cv) => s"ObjKind(${pyClass(cv)}, ${wrap(cv)})"
      case Elem.Other | Elem.Unit => "OTHER"
    }

    private def kindLine(name: String, f: Field): String = s"_K_$name = ${kindExpr(f.elem)}"

    /** The ctypes types of the C parameters of [[f]], matching [[ScalaSide.paramDecls]]. */
    private def cTypes(f: Field): Seq[String] =
      if f.elem == Elem.Other then Nil
      else {
        val value = f.wrap match {
          case Wrap.List | Wrap.Dict => Seq("c_int64")
          case _ =>
            f.elem match {
              case Elem.Str | Elem.Text(_, _, _) => Seq("c_char_p", "c_size_t")
              case Elem.I32 | Elem.Obj(_) => Seq("c_int64")
              case Elem.F32 | Elem.F64 => Seq("c_double")
              case Elem.Bool | Elem.Enum(_) => Seq("c_int")
              case _ => Nil
            }
        }
        value ++ Option.when(f.hasState)("c_int")
      }

    /** Python lines that turn the argument [[f]] into C arguments, and those arguments. */
    private def convert(f: Field, kindName: String): (Seq[String], Seq[String]) = {
      val v = f.py
      val a = s"_a_${f.py}"
      if f.elem == Elem.Other then
        (
          Seq(s"_b.unsendable($v, ${pyString(f.linkml)})"),
          Nil,
        )
      else
        f.wrap match {
          case Wrap.List | Wrap.Dict =>
            val cls = if f.wrap == Wrap.List then "LazySeq" else "LazyMap"
            if f.hasState then
              (
                Seq(
                  s"$a = None if $v is _b.UNSET or $v is None else _b.$cls.build(_lib, $v, _K_$kindName)",
                ),
                Seq(s"$a._h if $a is not None else 0", s"0 if $a is None else 2"),
              )
            else (Seq(s"$a = _b.$cls.build(_lib, $v, _K_$kindName)"), Seq(s"$a._h"))
          case w =>
            val s = s"_s_${f.py}"
            val stateLine =
              if !f.hasState then Nil
              else if w == Wrap.Opt then Seq(s"$s = _b.state($v)")
              else Seq(s"$s = 0 if $v is _b.UNSET or $v is None else 2")
            val guard = if f.hasState then s" if $s == 2 else " else ""
            def guarded(expr: String, zero: String) =
              if f.hasState then s"$expr$guard$zero" else expr
            val (lines, args) = f.elem match {
              case Elem.Str | Elem.Text(_, _, _) =>
                val arg = f.elem match {
                  case Elem.Text(_, _, t) if t != PyText.Plain => s"_b.${t.kind}.arg($v)"
                  case _ => s"_b.str_arg($v)"
                }
                (
                  Seq(s"$a = ${guarded(arg, "None")}"),
                  Seq(a, if f.hasState then s"len($a) if $a is not None else 0" else s"len($a)"),
                )
              case Elem.I32 => (Seq(s"$a = ${guarded(s"_b.int_arg($v)", "0")}"), Seq(a))
              case Elem.F32 | Elem.F64 =>
                (Seq(s"$a = ${guarded(s"_b.float_arg($v)", "0.0")}"), Seq(a))
              case Elem.Bool =>
                (Seq(s"$a = ${guarded(s"(1 if _b.bool_arg($v) else 0)", "0")}"), Seq(a))
              case Elem.Enum(ev) =>
                (Seq(s"$a = ${guarded(s"_b.enum_arg($v, ${pyEnum(ev)})", "0")}"), Seq(a))
              case Elem.Obj(cv) =>
                (
                  Seq(s"$a = ${guarded(s"_b.obj_arg($v, ${pyClass(cv)})", "None")}"),
                  Seq(if f.hasState then s"$a._h if $a is not None else 0" else s"$a._h"),
                )
              case _ => (Nil, Nil)
            }
            (stateLine ++ lines, args ++ Option.when(f.hasState)(s))
        }
    }

    def signature(fields: Seq[Field]): String =
      fields
        .sortBy(_.hasState)
        .map(f =>
          if f.hasState then s"${f.py}: ${argHint(f)} = _b.UNSET" else s"${f.py}: ${argHint(f)}",
        )
        .mkString(", ")

    private def classCode(cv: ClassView): String = {
      val name = pyClass(cv)
      val parents = (cv.cls.isA ++ cv.cls.mixins).flatMap(r => sv.classes.get(r.value)).map(pyClass)
      val bases = if parents.isEmpty then "_Model" else parents.mkString(", ")
      val doc = docstring(cv.cls.description.map(_.plain), "    ")
      if !cv.isConcrete then s"""class $name($bases):
           |$doc    __slots__ = ()
           |
           |    def __init__(self, **fields: Any) -> None:
           |        raise TypeError("$name is abstract")""".stripMargin
      else {
        val c = s"${p}_${cName(cv.name)}"
        val fields = m.fields(cv)
        val fieldInfos = fields
          .map(f =>
            s"        ${pyString(f.py)}: FieldInfo(${pyString(f.py)}, ${pyString(readHint(f))}, ${
                if f.hasState then "False" else "True"
              }, ${f.description.fold("None")(pyString)}, _K_${name}_${f.py}),",
          )
          .mkString("\n")
        val properties = fields.map(f => property(c, name, f))
        val init =
          if !m.constructible(cv) then
            s"""    def __init__(self, **fields: Any) -> None:
               |        raise TypeError("the bridge cannot build $name from Python yet")""".stripMargin
          else {
            val converted = fields.map(f => convert(f, s"${name}_${f.py}"))
            val types = fields.flatMap(cTypes)
            val values = converted.flatMap(_._2)
            val packed = m.packed(cv)
            val args = (
              if packed then Seq(s"_ct.byref(_P_$name(${values.mkString(", ")}))")
              else values
            ) :+ "_ct.byref(code)" :+ "_ct.byref(error)"
            declare(
              s"${c}_new",
              (if packed then Seq("c_void_p") else types) :+ "POINTER(c_int)" :+
                "POINTER(c_int64)",
              "c_int64",
            )
            val sig = signature(fields)
            s"""    def __init__(self${if sig.isEmpty then "" else s", *, $sig"}) -> None:
               |${converted.flatMap(_._1).map("        " + _).mkString("\n")}
               |        code = _ct.c_int()
               |        error = _ct.c_int64()
               |        h = _dll.${c}_new(${args.mkString(", ")})
               |        _lib.check(code, error)
               |        self._set_handle(h)""".stripMargin
          }
        val struct =
          if !m.constructible(cv) || !m.packed(cv) then ""
          else
            s"_P_$name = _b.packed_args(${pyString(s"_P_$name")}, ${pyTuple(fields.flatMap(cTypes))})\n\n\n"
        s"""${struct}class $name($bases):
           |$doc    __slots__ = ()
           |
           |$init
           |
           |${properties.mkString("\n\n")}
           |
           |
           |def _fields_$name() -> dict[str, FieldInfo]:
           |    return {
           |$fieldInfos
           |    }""".stripMargin
      }
    }

    private def property(c: String, cls: String, f: Field): String = {
      val fn = s"_dll.${c}_get_${f.c}"
      val h = "self._h"
      def kind = s"_K_${cls}_${f.py}"
      val (args, result, body) = f.wrap match {
        case Wrap.List => (Nil, "c_int64", s"return LazySeq(_lib, $fn($h), $kind)")
        case Wrap.Dict => (Nil, "c_int64", s"return LazyMap(_lib, $fn($h), $kind)")
        case w =>
          val opt = w == Wrap.Opt
          f.elem match {
            case Elem.Str | Elem.Other =>
              (Seq("POINTER(c_size_t)"), "c_void_p", s"return _lib.string($fn, $h)")
            case Elem.Text(_, _, t) =>
              val read = s"_lib.string($fn, $h)"
              (
                Seq("POINTER(c_size_t)"),
                "c_void_p",
                if t == PyText.Plain then s"return $read" else s"return _b.${t.kind}.out($read)",
              )
            case Elem.I32 | Elem.F32 | Elem.F64 =>
              val ct = if f.elem == Elem.I32 then "c_int64" else "c_double"
              if opt then
                (
                  Seq("POINTER(c_int)"),
                  ct,
                  s"present = c_int()\n        value = $fn($h, byref(present))\n        return value if present.value else None",
                )
              else (Nil, ct, s"return $fn($h)")
            case Elem.Bool =>
              if opt then
                (Nil, "c_int", s"value = $fn($h)\n        return None if value < 0 else value != 0")
              else (Nil, "c_int", s"return $fn($h) != 0")
            case Elem.Enum(ev) =>
              val members = s"_K_${pyEnum(ev)}.members"
              if opt then
                (
                  Nil,
                  "c_int",
                  s"value = $fn($h)\n        return None if value < 0 else $members[value]",
                )
              else (Nil, "c_int", s"return $members[$fn($h)]")
            case Elem.Obj(cv) =>
              if opt then
                (
                  Nil,
                  "c_int64",
                  s"value = $fn($h)\n        return ${wrap(cv)}(value) if value else None",
                )
              else (Nil, "c_int64", s"return ${wrap(cv)}($fn($h))")
            case Elem.Unit => (Nil, "None", "return None")
          }
      }
      declare(s"${c}_get_${f.c}", "c_int64" +: args, result)
      s"""    @property
         |    def ${f.py}(self) -> ${readHint(f)}:
         |${docstring(f.description, "        ")}        $body""".stripMargin
    }

    private def functionCode(fv: FunctionView): String = {
      val name = PydanticRenamer.functionName(fv)
      val c = s"${p}_fn_${cName(fv.name)}"
      val params = m.parameters(fv)
      functionKinds ++= params.map(f => kindLine(s"${name}_${f.py}", f))
      val converted = params.map(f => convert(f, s"${name}_${f.py}"))
      val returns = m.returns(fv)
      val stringResult = isString(returns)
      val args = converted.flatMap(_._2) ++ Option.when(stringResult)("_ct.byref(n)") :+
        "_ct.byref(code)" :+ "_ct.byref(error)"
      val errors = fv.errors.map(cv => s"(${pyClass(cv)}, ${PydanticRenamer.errorName(cv)})")
      val errorsArg = if errors.isEmpty then "" else s", (${errors.mkString(", ")},)"
      val (result, hint, finish) = returns match {
        case Elem.Obj(cv) => ("c_int64", pyClass(cv), s"return ${wrap(cv)}(result)")
        case Elem.Str | Elem.Other =>
          ("c_void_p", "str", "return _ct.string_at(result, n.value).decode(\"utf-8\")")
        case Elem.Text(_, _, t) =>
          val read = "_ct.string_at(result, n.value).decode(\"utf-8\")"
          (
            "c_void_p",
            t.readHint,
            if t == PyText.Plain then s"return $read" else s"return _b.${t.kind}.out($read)",
          )
        case Elem.I32 => ("c_int64", "int", "return result")
        case Elem.F32 | Elem.F64 => ("c_double", "float", "return result")
        case Elem.Bool => ("c_int", "bool", "return result != 0")
        case Elem.Enum(ev) => ("c_int", pyEnum(ev), s"return _K_${pyEnum(ev)}.members[result]")
        case Elem.Unit => ("None", "None", "return None")
      }
      declare(
        c,
        params.flatMap(cTypes) ++ Option.when(stringResult)(
          "POINTER(c_size_t)",
        ) :+ "POINTER(c_int)" :+
          "POINTER(c_int64)",
        result,
      )
      val call =
        if stringResult then s"""    n = c_size_t()
             |    with _lib.lock:
             |        result = _dll.$c(${args.mkString(", ")})
             |        _lib.check(code, error$errorsArg)
             |        $finish""".stripMargin
        else s"""    result = _dll.$c(${args.mkString(", ")})
             |    _lib.check(code, error$errorsArg)
             |    $finish""".stripMargin
      val sig = signature(params)
      s"""def $name(${if sig.isEmpty then "" else s"*, $sig"}) -> $hint:
         |${docstring(fv.function.description.map(_.plain), "    ")}${converted.flatMap(_._1).map(
          "    " + _,
        ).mkString("\n")}
         |    code = _ct.c_int()
         |    error = _ct.c_int64()
         |$call""".stripMargin
    }
  }
  // The C extension backend

  /** The C extension module `_<schema>_cext.c`, which calls the Scala exports directly. */
  private final class CSide(m: Model) {
    private val p = m.prefix
    private val module = s"_${p}_cext"
    private val externs = Vector.newBuilder[String]
    private val kinds = scala.collection.mutable.LinkedHashMap.empty[String, String]
    private val interned = Vector.newBuilder[String]

    private def pyClass(cv: ClassView): String = PydanticRenamer.className(cv)
    private def pyEnum(ev: EnumView): String = PydanticRenamer.enumName(ev)

    private def extern(result: String, name: String, params: Seq[String]): Unit =
      externs += s"extern $result $name(${
          if params.isEmpty then "void" else params.mkString(", ")
        });"

    def file: String = {
      val classSlots = m.classes.map(cv => s"&cls_${pyClass(cv)}")
      val enumSlots = m.enums.map(ev => s"&enum_${pyEnum(ev)}")
      val errorSlots = m.errors.map(cv => s"&exc_${PydanticRenamer.errorName(cv)}")
      extern("int32_t", s"${p}_class_of", Seq("int64_t"))
      val enums = m.enums.map { ev =>
        val c = cName(ev.name)
        extern("int32_t", s"${p}_seq_get_$c", Seq("int64_t", "int64_t"))
        extern("int64_t", s"${p}_seq_from_$c", Seq("const int64_t *", "int64_t"))
        s"static PbEnum enum_${pyEnum(ev)} = {NULL, NULL, NULL, ${p}_seq_get_$c, ${p}_seq_from_$c};"
      }
      val pointers = m.classes.map(cv => s"static PyTypeObject *cls_${pyClass(cv)};") ++
        m.errors.map(cv => s"static PyObject *exc_${PydanticRenamer.errorName(cv)};")
      val wrapDecls = m.classes.map(cv => s"static PyObject *wrap_${pyClass(cv)}(int64_t h);")
      val wraps = m.classes.map(wrapCode)
      val classes = m.concrete.map(classCode)
      val functions = m.functions.map(functionCode)
      val methods = m.functions.map { fv =>
        val name = PydanticRenamer.functionName(fv)
        val sig =
          m.parameters(fv).sortBy(_.hasState).map(f => if f.hasState then s"${f.py}=..." else f.py)
        val doc = s"$name($$module, /${
            if sig.isEmpty then "" else sig.mkString(", *, ", ", ", "")
          })\n--\n\n" +
          fv.function.description.fold("")(_.plain)
        s"    {${cString(name)}, (PyCFunction)(void (*)(void))fn_$name, METH_FASTCALL | METH_KEYWORDS, ${cString(doc)}},"
      }
      val types = m.concrete.map { cv =>
        val name = pyClass(cv)
        s"""    if (PyType_Ready(&type_$name) < 0 ||
           |        PyModule_AddObjectRef(module, "$name", (PyObject *)&type_$name) < 0)
           |        goto error;""".stripMargin
      }
      val interns = interned.result().map(n =>
        s"    if (pb_intern(names_$n, strings_$n, count_$n) < 0)\n        goto error;",
      )
      s"""/* Generated by ohi LinkML (Python bridge) from ${sv.root.id.original}
         | * DO NOT EDIT.
         | *
         | * The CPython extension of the `${sv.root.name}` schema. ${p}_bridge.py subclasses its types.
         | */
         |#include "pybridge_cext.h"
         |
         |/* The exports of ${m.bridgeObject}.scala */
         |${externs.result().mkString("\n")}
         |
         |/* Set by _setup: the Python classes, enums and exceptions */
         |${(pointers ++ enums).mkString("\n")}
         |
         |${wrapDecls.mkString("\n")}
         |
         |${kinds.values.mkString("\n")}
         |
         |${wraps.mkString("\n\n")}
         |
         |${(classes ++ functions).mkString("\n\n")}
         |
         |static PyTypeObject **class_slots[] = {${(classSlots :+ "NULL").mkString(", ")}};
         |static PbEnum *enum_slots[] = {${(enumSlots :+ "NULL").mkString(", ")}};
         |static PyObject **error_slots[] = {${(errorSlots :+ "NULL").mkString(", ")}};
         |
         |/* _setup(seq_class, map_class, BridgeError, UNSET, classes, enums, errors): register the Python
         | * classes, in the order of the schema, the enums and the exception classes. */
         |static PyObject *module_setup(PyObject *module, PyObject *args) {
         |    PyObject *seq, *map, *error, *unset, *classes, *enums, *errors;
         |    if (!PyArg_ParseTuple(args, "OOOOO!O!O!:_setup", &seq, &map, &error, &unset, &PyTuple_Type,
         |                          &classes, &PyTuple_Type, &enums, &PyTuple_Type, &errors))
         |        return NULL;
         |    if (PyTuple_GET_SIZE(classes) != ${classSlots.size} || PyTuple_GET_SIZE(enums) != ${enumSlots.size} ||
         |        PyTuple_GET_SIZE(errors) != ${errorSlots.size}) {
         |        PyErr_SetString(PyExc_TypeError, "_setup: wrong number of classes, enums or errors");
         |        return NULL;
         |    }
         |    if (pb_setup_runtime(seq, map, error, unset) < 0)
         |        return NULL;
         |    for (Py_ssize_t i = 0; i < ${classSlots.size}; i++) {
         |        PyObject *cls = PyTuple_GET_ITEM(classes, i);
         |        if (!PyType_Check(cls) || !PyType_IsSubtype((PyTypeObject *)cls, &pb_model_type)) {
         |            PyErr_SetString(PyExc_TypeError, "_setup: a class is not a subclass of Model");
         |            return NULL;
         |        }
         |        Py_XSETREF(*class_slots[i], (PyTypeObject *)Py_NewRef(cls));
         |    }
         |    for (Py_ssize_t i = 0; i < ${enumSlots.size}; i++)
         |        if (pb_enum_setup(enum_slots[i], PyTuple_GET_ITEM(enums, i)) < 0)
         |            return NULL;
         |    for (Py_ssize_t i = 0; i < ${errorSlots.size}; i++)
         |        Py_XSETREF(*error_slots[i], Py_NewRef(PyTuple_GET_ITEM(errors, i)));
         |    Py_RETURN_NONE;
         |}
         |
         |static PyMethodDef module_methods[] = {
         |${methods.mkString("\n")}
         |    {"_setup", module_setup, METH_VARARGS, NULL},
         |    PB_RUNTIME_METHODS,
         |    {NULL},
         |};
         |
         |static struct PyModuleDef module_def = {
         |    PyModuleDef_HEAD_INIT,
         |    .m_name = "$module",
         |    .m_doc = ${cString(
          s"The C extension of the `${sv.root.name}` schema. Use ${p}_bridge instead.",
        )},
         |    .m_size = -1,
         |    .m_methods = module_methods,
         |};
         |
         |extern int64_t ${p}_abi_fingerprint(void);
         |
         |PyMODINIT_FUNC PyInit_$module(void) {
         |    /* The library must have the exports this extension was generated for */
         |    if (${p}_abi_fingerprint() != (int64_t)UINT64_C(0x${f"${m.fingerprint}%016x"})) {
         |        PyErr_Format(PyExc_ImportError,
         |                     "the library has exports with fingerprint %016llx for the `${sv.root.name}` "
         |                     "schema, but this extension was generated for ${f"${m.fingerprint}%016x"}. Generate and "
         |                     "build the library and the extension together.",
         |                     (unsigned long long)${p}_abi_fingerprint());
         |        return NULL;
         |    }
         |    PyObject *module = PyModule_Create(&module_def);
         |    if (module == NULL)
         |        return NULL;
         |    if (pb_add_runtime_types(module, "$module") < 0)
         |        goto error;
         |${(interns ++ types).mkString("\n")}
         |    return module;
         |error:
         |    Py_DECREF(module);
         |    return NULL;
         |}
         |""".stripMargin
    }

    /** The function that makes the Python object of a handle whose range is [[cv]]. */
    private def wrapCode(cv: ClassView): String = {
      val name = pyClass(cv)
      if !m.polymorphic(cv) then
        s"""static PyObject *wrap_$name(int64_t h) { return pb_wrap(cls_$name, h); }"""
      else {
        val cases = m.concrete.zipWithIndex.map((c, i) =>
          s"    case $i:\n        return pb_wrap(cls_${pyClass(c)}, h);",
        )
        s"""static PyObject *wrap_$name(int64_t h) {
           |    if (PB_FAILED())
           |        return pb_raise_pending();
           |    int32_t position = ${p}_class_of(h);
           |    if (PB_FAILED()) {
           |        pybridge_release(h);
           |        return pb_raise_pending();
           |    }
           |    switch (position) {
           |${cases.mkString("\n")}
           |    default:
           |        pybridge_release(h);
           |        PyErr_SetString(PyExc_RuntimeError, "a Scala value of a class the bridge does not know");
           |        return NULL;
           |    }
           |}""".stripMargin
      }
    }

    /** Define the kind of the values of a list or map field, and return its name. */
    private def kind(owner: String, f: Field): String = {
      val name = s"kind_${owner}_${f.py}"
      val text = f.elem match {
        case Elem.Text(_, _, t) => t.ordinal
        case _ => 0
      }
      val (tag, en, cls, wrap) = f.elem match {
        case Elem.Str | Elem.Text(_, _, _) => ("PB_STR", "NULL", "NULL", "NULL")
        case Elem.I32 => ("PB_INT", "NULL", "NULL", "NULL")
        case Elem.F32 | Elem.F64 => ("PB_FLOAT", "NULL", "NULL", "NULL")
        case Elem.Bool => ("PB_BOOL", "NULL", "NULL", "NULL")
        case Elem.Enum(ev) => ("PB_ENUM", s"&enum_${pyEnum(ev)}", "NULL", "NULL")
        case Elem.Obj(cv) => ("PB_OBJ", "NULL", s"&cls_${pyClass(cv)}", s"wrap_${pyClass(cv)}")
        case Elem.Other | Elem.Unit => ("PB_OTHER", "NULL", "NULL", "NULL")
      }
      kinds(name) = s"static PbKind $name = {$tag, $en, $cls, $wrap, $text};"
      name
    }

    /** The C types of the parameters that carry [[f]], as [[ScalaSide.paramDecls]] declares them.
      */
    private def cParams(f: Field): Seq[String] =
      if f.elem == Elem.Other then Nil
      else {
        val value = f.wrap match {
          case Wrap.List | Wrap.Dict => Seq("int64_t")
          case _ =>
            f.elem match {
              case Elem.Str | Elem.Text(_, _, _) => Seq("const char *", "size_t")
              case Elem.I32 | Elem.Obj(_) => Seq("int64_t")
              case Elem.F32 | Elem.F64 => Seq("double")
              case Elem.Bool | Elem.Enum(_) => Seq("int32_t")
              case _ => Nil
            }
        }
        value ++ Option.when(f.hasState)("int32_t")
      }

    private def getterCode(owner: String, c: String, f: Field): String = {
      val fn = s"${c}_get_${f.c}"
      val (result, extra, body) = f.wrap match {
        case Wrap.List => ("int64_t", Nil, s"return pb_seq_new($fn(h), &${kind(owner, f)});")
        case Wrap.Dict => ("int64_t", Nil, s"return pb_map_new($fn(h), &${kind(owner, f)});")
        case w =>
          val opt = w == Wrap.Opt
          f.elem match {
            case Elem.Str | Elem.Other =>
              (
                "const char *",
                Seq("size_t *"),
                s"size_t len = 0;\n    const char *ptr = $fn(h, &len);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    return pb_str(ptr, len);",
              )
            case Elem.Text(_, _, t) =>
              (
                "const char *",
                Seq("size_t *"),
                s"size_t len = 0;\n    const char *ptr = $fn(h, &len);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    return pb_text_out(${t.ordinal}, pb_str(ptr, len));",
              )
            case Elem.I32 | Elem.F32 | Elem.F64 =>
              val (ct, make) =
                if f.elem == Elem.I32 then ("int64_t", "PyLong_FromLongLong")
                else ("double", "PyFloat_FromDouble")
              if opt then
                (
                  ct,
                  Seq("int32_t *"),
                  s"int32_t present = 0;\n    $ct value = $fn(h, &present);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    if (!present)\n        Py_RETURN_NONE;\n    return $make(value);",
                )
              else
                (
                  ct,
                  Nil,
                  s"$ct value = $fn(h);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    return $make(value);",
                )
            case Elem.Bool =>
              if opt then
                (
                  "int32_t",
                  Nil,
                  s"int32_t value = $fn(h);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    if (value < 0)\n        Py_RETURN_NONE;\n    return PyBool_FromLong(value);",
                )
              else
                (
                  "int32_t",
                  Nil,
                  s"int32_t value = $fn(h);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    return PyBool_FromLong(value);",
                )
            case Elem.Enum(ev) =>
              (
                "int32_t",
                Nil,
                s"int32_t value = $fn(h);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    return pb_enum_member(&enum_${pyEnum(ev)}, value);",
              )
            case Elem.Obj(cv) =>
              if opt then
                (
                  "int64_t",
                  Nil,
                  s"int64_t value = $fn(h);\n    if (PB_FAILED())\n        return pb_raise_pending();\n    if (value == 0)\n        Py_RETURN_NONE;\n    return wrap_${pyClass(cv)}(value);",
                )
              else ("int64_t", Nil, s"return wrap_${pyClass(cv)}($fn(h));")
            case Elem.Unit => ("void", Nil, "Py_RETURN_NONE;")
          }
      }
      extern(result, fn, "int64_t" +: extra)
      s"""static PyObject *get_${owner}_${f.py}(PyObject *self, void *closure) {
         |    PB_SCOPE_CHECK(NULL);
         |    int64_t h = PB_H(self);
         |    $body
         |}""".stripMargin
    }

    /** C code that turns `values[i]` into the arguments of a Scala export: declarations,
      * conversions, the arguments of the call and what to free after it. A failed conversion jumps
      * to `done`.
      */
    private final case class Args(
        decls: Seq[String],
        convert: Seq[String],
        call: Seq[String],
        cleanup: Seq[String],
    )

    private def arguments(owner: String, where: String, fields: Seq[Field]): Args = {
      val parts = fields.zipWithIndex.map { (f, i) =>
        val v = s"values[$i]"
        val (a, s, k, o) = (s"a_$i", s"s_$i", s"k_$i", s"o_$i")
        if f.elem == Elem.Other then
          Args(
            Nil,
            Seq(s"if (pb_unsendable($v, ${cString(f.linkml)}) < 0)\n        goto done;"),
            Nil,
            Nil,
          )
        else {
          val (decls, conv, call, cleanup) = f.wrap match {
            case Wrap.List =>
              (
                Seq(s"int64_t $a = 0;", s"int $o = 0;"),
                s"pb_arg_seq($v, &${kind(owner, f)}, &$a, &$o)",
                Seq(a),
                Seq(s"if ($o)\n        pybridge_release($a);"),
              )
            case Wrap.Dict =>
              (
                Seq(s"int64_t $a = 0;", s"int $o = 0;"),
                s"pb_arg_map($v, &${kind(owner, f)}, &$a, &$o)",
                Seq(a),
                Seq(s"if ($o)\n        pybridge_release($a);"),
              )
            case _ =>
              val name = cString(f.py)
              f.elem match {
                case Elem.Str =>
                  (
                    Seq(s"PbStr $a = {NULL, 0};"),
                    s"pb_arg_str($v, $name, &$a)",
                    Seq(s"$a.ptr", s"(size_t)$a.len"),
                    Nil,
                  )
                case Elem.Text(_, _, t) =>
                  (
                    Seq(s"PbStr $a = {NULL, 0};", s"PyObject *$k = NULL;"),
                    s"pb_arg_text($v, ${t.ordinal}, $name, &$k, &$a)",
                    Seq(s"$a.ptr", s"(size_t)$a.len"),
                    Seq(s"Py_XDECREF($k);"),
                  )
                case Elem.I32 =>
                  (Seq(s"int64_t $a = 0;"), s"pb_arg_i64($v, $name, &$a)", Seq(a), Nil)
                case Elem.F32 | Elem.F64 =>
                  (Seq(s"double $a = 0;"), s"pb_arg_f64($v, $name, &$a)", Seq(a), Nil)
                case Elem.Bool =>
                  (Seq(s"int32_t $a = 0;"), s"pb_arg_bool($v, $name, &$a)", Seq(a), Nil)
                case Elem.Enum(ev) =>
                  (
                    Seq(s"int32_t $a = 0;"),
                    s"pb_arg_enum($v, &enum_${pyEnum(ev)}, &$a)",
                    Seq(a),
                    Nil,
                  )
                case Elem.Obj(cv) =>
                  (
                    Seq(s"int64_t $a = 0;", s"PyObject *$k = NULL;"),
                    s"pb_arg_obj($v, cls_${pyClass(cv)}, &$k, &$a)",
                    Seq(a),
                    Seq(s"Py_XDECREF($k);"),
                  )
                case Elem.Other | Elem.Unit => (Nil, "0", Nil, Nil)
              }
          }
          val convert =
            if !f.hasState then
              s"if ($v == NULL) {\n        pb_missing(${cString(where)}, ${cString(f.py)});\n        goto done;\n    }\n    if ($conv < 0)\n        goto done;"
            else {
              val state = f.wrap match {
                case Wrap.List | Wrap.Dict => s"$v == NULL || $v == Py_None ? 0 : 2"
                case Wrap.Opt => s"pb_state($v)"
                case Wrap.Plain => s"$v == NULL || $v == Py_None ? 0 : 2"
              }
              s"$s = $state;\n    if ($s == 2 && $conv < 0)\n        goto done;"
            }
          Args(
            decls ++ Option.when(f.hasState)(s"int32_t $s = 0;"),
            Seq(convert),
            call ++ Option.when(f.hasState)(s),
            cleanup,
          )
        }
      }
      Args(
        parts.flatMap(_.decls),
        parts.flatMap(_.convert),
        parts.flatMap(_.call),
        parts.flatMap(_.cleanup),
      )
    }

    /** The interned keyword names of [[fields]], as `names_<id>`. */
    private def names(id: String, fields: Seq[Field]): String = {
      interned += id
      val strings = fields.map(f => cString(f.py))
      s"""enum { count_$id = ${fields.size} };
         |static PyObject *names_$id[${fields.size.max(1)}];
         |static const char *const strings_$id[${fields.size.max(1)}] = {${
          if strings.isEmpty then "NULL" else strings.mkString(", ")
        }};""".stripMargin
    }

    private def classCode(cv: ClassView): String = {
      val name = pyClass(cv)
      val c = s"${p}_${cName(cv.name)}"
      val fields = m.fields(cv)
      val getters = fields.map(f => getterCode(name, c, f))
      val getset = fields.map(f =>
        s"    {${cString(f.py)}, get_${name}_${f.py}, NULL, ${f.description.fold("NULL")(cString)}, NULL},",
      )
      val init =
        if !m.constructible(cv) then
          s"""static int init_$name(PyObject *self, PyObject *args, PyObject *kwargs) {
           |    PyErr_SetString(PyExc_TypeError, "the bridge cannot build $name from Python yet");
           |    return -1;
           |}""".stripMargin
        else {
          val a = arguments(name, name, fields)
          val params = fields.flatMap(cParams)
          val packed = m.packed(cv)
          extern(
            "int64_t",
            s"${c}_new",
            (if packed then Seq("const PbWord *") else params) ++ Seq("int32_t *", "int64_t *"),
          )
          // A packed constructor takes its arguments in an array of 8-byte words
          val pack =
            if !packed then ""
            else
              params.zip(a.call).zipWithIndex.map { case ((tpe, expr), i) =>
                val member = tpe match {
                  case "const char *" => "p"
                  case "size_t" => "z"
                  case "double" => "d"
                  case _ => "i"
                }
                s"        args[$i].$member = $expr;\n"
              }.mkString(s"        PbWord args[${params.size.max(1)}];\n", "", "")
          val call =
            ((if packed then Seq("args") else a.call) ++ Seq("&code", "&error")).mkString(", ")
          s"""${names(name, fields)}
             |
             |static int init_$name(PyObject *self, PyObject *args, PyObject *kwargs) {
             |    PyObject *values[${fields.size.max(1)}];
             |    int result = -1;
             |${a.decls.map("    " + _).mkString("\n")}
             |    if (PB_H(self) != 0) {
             |        PyErr_SetString(PyExc_TypeError, "$name is frozen, use model_copy(update=...)");
             |        return -1;
             |    }
             |    PB_SCOPE_CHECK(-1);
             |    if (pb_parse_kwargs(args, kwargs, names_$name, count_$name, values, "$name") < 0)
             |        return -1;
             |${a.convert.map("    " + _).mkString("\n")}
             |    {
             |$pack        int32_t code = 0;
             |        int64_t error = 0;
             |        int64_t h = ${c}_new($call);
             |        if (pb_check(code, error, NULL, 0) == 0) {
             |            pb_set_handle(self, h);
             |            result = 0;
             |        }
             |    }
             |    goto done;
             |done:
             |${a.cleanup.map("    " + _).mkString("\n")}
             |    return result;
             |}""".stripMargin
        }
      s"""/* $name */
         |
         |${getters.mkString("\n\n")}
         |
         |$init
         |
         |static PyGetSetDef getset_$name[] = {
         |${getset.mkString("\n")}
         |    {NULL},
         |};
         |
         |static PyTypeObject type_$name = {
         |    PyVarObject_HEAD_INIT(NULL, 0)
         |    .tp_name = "$module.$name",
         |    .tp_basicsize = sizeof(PbModel),
         |    .tp_base = &pb_model_type,
         |    .tp_getset = getset_$name,
         |    .tp_init = init_$name,
         |    .tp_flags = Py_TPFLAGS_DEFAULT | Py_TPFLAGS_BASETYPE,
         |    .tp_doc = ${cString(cv.cls.description.fold(name)(_.plain))},
         |};""".stripMargin
    }

    private def functionCode(fv: FunctionView): String = {
      val name = PydanticRenamer.functionName(fv)
      val c = s"${p}_fn_${cName(fv.name)}"
      val params = m.parameters(fv)
      val a = arguments(name, name, params)
      val returns = m.returns(fv)
      val stringResult = isString(returns)
      val (result, convert) = returns match {
        case Elem.Obj(cv) => ("int64_t", s"wrap_${pyClass(cv)}(r)")
        case Elem.Str | Elem.Other => ("const char *", "pb_str(r, len)")
        case Elem.Text(_, _, t) => ("const char *", s"pb_text_out(${t.ordinal}, pb_str(r, len))")
        case Elem.I32 => ("int64_t", "PyLong_FromLongLong(r)")
        case Elem.F32 | Elem.F64 => ("double", "PyFloat_FromDouble(r)")
        case Elem.Bool => ("int32_t", "PyBool_FromLong(r)")
        case Elem.Enum(ev) => ("int32_t", s"pb_enum_member(&enum_${pyEnum(ev)}, r)")
        case Elem.Unit => ("void", "Py_NewRef(Py_None)")
      }
      extern(
        result,
        c,
        params.flatMap(cParams) ++ Option.when(stringResult)("size_t *") ++ Seq(
          "int32_t *",
          "int64_t *",
        ),
      )
      val call =
        (a.call ++ Option.when(stringResult)("&len") ++ Seq("&code", "&error")).mkString(", ")
      val errors =
        fv.errors.map(cv => s"{wrap_${pyClass(cv)}, &exc_${PydanticRenamer.errorName(cv)}}")
      val (errorsDef, errorsArg) =
        if errors.isEmpty then ("", "NULL, 0")
        else
          (
            s"static const PbError errors_$name[] = {${errors.mkString(", ")}};\n",
            s"errors_$name, ${errors.size}",
          )
      val invoke = if returns == Elem.Unit then s"$c($call);" else s"$result r = $c($call);"
      s"""/* $name */
         |
         |${names(name, params)}
         |$errorsDef
         |static PyObject *fn_$name(PyObject *module, PyObject *const *args, Py_ssize_t nargs,
         |                          PyObject *kwnames) {
         |    PyObject *values[${params.size.max(1)}];
         |    PyObject *result = NULL;
         |${a.decls.map("    " + _).mkString("\n")}
         |    PB_SCOPE_CHECK(NULL);
         |    if (pb_parse_fastcall(args, nargs, kwnames, names_$name, count_$name, values, "$name") < 0)
         |        return NULL;
         |${a.convert.map("    " + _).mkString("\n")}
         |    {
         |        int32_t code = 0;
         |        int64_t error = 0;
         |${if stringResult then "        size_t len = 0;\n" else ""}        $invoke
         |        if (code == 0)
         |            result = $convert;
         |        else
         |            pb_check(code, error, $errorsArg);
         |    }
         |    goto done;
         |done:
         |${a.cleanup.map("    " + _).mkString("\n")}
         |    return result;
         |}""".stripMargin
    }
  }

  /** `<schema>_bridge.py` for the C extension backend: Python subclasses of the types of the
    * extension, with the pydantic-like methods of `linkml_bridge.ModelMixin`.
    */
  private final class PythonCextSide(m: Model) {
    private val py = PythonSide(m)
    private val cx = s"_${m.prefix}_cext"

    def file: String = {
      import py.{pyClass, pyEnum}
      def tuple(xs: Seq[String]) = if xs.isEmpty then "()" else xs.mkString("(", ", ", ",)")
      val enums = m.enums.map(py.enumCode)
      val classes = py.parentsFirst(m.classes).map(classCode)
      val functions = m.functions.map(functionCode)
      val modelFields = m.concrete.map { cv =>
        val infos = m.fields(cv).map(f =>
          s"    ${pyString(f.py)}: FieldInfo(${pyString(f.py)}, ${pyString(py.readHint(f))}, ${
              if f.hasState then "False" else "True"
            }, ${f.description.fold("None")(pyString)}, None),",
        )
        s"${pyClass(cv)}.model_fields = {\n${infos.mkString("\n")}\n}"
      }
      val setup = s"_cx._setup(\n    _Seq,\n    _Map,\n    _b.BridgeError,\n    _b.UNSET,\n    ${tuple(
          m.classes.map(pyClass),
        )},\n    ${tuple(m.enums.map(pyEnum))},\n    ${tuple(m.errors.map(PydanticRenamer.errorName))},\n)"
      val body = Seq(
        enums.mkString("\n\n\n"),
        classes.mkString("\n\n\n"),
        py.errorClasses.mkString("\n\n\n"),
        functions.mkString("\n\n\n"),
      ).filter(_.nonEmpty).mkString("\n\n\n")
      s"""# Generated by ohi LinkML (Python bridge) from ${sv.root.id.original}
         |# DO NOT EDIT.
         |\"\"\"Python classes for the `${sv.root.name}` schema, backed by its Scala classes through the C
         |extension `$cx`.\"\"\"
         |
         |from __future__ import annotations
         |
         |import datetime
         |import decimal
         |import enum
         |from collections.abc import Mapping, Sequence
         |from typing import TYPE_CHECKING, Any
         |
         |import $cx as _cx
         |import linkml_bridge as _b
         |from linkml_bridge import FieldInfo, number_enum
         |
         |
         |class _Seq(_cx.Seq, _b.SeqMixin):
         |    __slots__ = ()
         |
         |
         |class _Map(_cx.Map, _b.MapMixin):
         |    __slots__ = ()
         |
         |
         |_b.register_cext(_Seq, _Map)
         |_lib = _b.CextLibrary(_cx)
         |enter_scope = _cx.enter_scope
         |leave_scope = _cx.leave_scope
         |
         |
         |$body
         |
         |
         |${(modelFields ++ py.designatorLines).mkString("\n")}
         |
         |$setup
         |""".stripMargin
    }

    private def classCode(cv: ClassView): String = {
      val name = py.pyClass(cv)
      val parents =
        (cv.cls.isA ++ cv.cls.mixins).flatMap(r => sv.classes.get(r.value)).map(py.pyClass)
      val doc = docstring(cv.cls.description.map(_.plain), "    ")
      if !cv.isConcrete then {
        val bases = if parents.isEmpty then "_cx.Model, _b.ModelMixin" else parents.mkString(", ")
        s"""class $name($bases):
           |$doc    __slots__ = ()
           |
           |    def __init__(self, **fields: Any) -> None:
           |        raise TypeError("$name is abstract")""".stripMargin
      } else {
        val bases =
          s"_cx.$name, " + (if parents.isEmpty then "_b.ModelMixin" else parents.mkString(", "))
        val fields = m.fields(cv)
        val annotations = fields.map(f => s"    ${f.py}: ${py.readHint(f)}")
        val sig = py.signature(fields)
        s"""class $name($bases):
           |$doc    __slots__ = ()
           |
           |${annotations.mkString("\n")}
           |
           |    if TYPE_CHECKING:
           |
           |        def __init__(self${
            if sig.isEmpty then "" else s", *, $sig"
          }) -> None: ...""".stripMargin
      }
    }

    private def functionCode(fv: FunctionView): String = {
      val name = PydanticRenamer.functionName(fv)
      val sig = py.signature(m.parameters(fv))
      val hint = m.returns(fv) match {
        case Elem.Unit => "None"
        case e => py.elemHint(e)
      }
      s"""if TYPE_CHECKING:
         |
         |    def $name(${if sig.isEmpty then "" else s"*, $sig"}) -> $hint:
         |${docstring(fv.function.description.map(_.plain), "        ")}        ...
         |
         |else:
         |    $name = _cx.$name""".stripMargin
    }
  }

}

object PyBridgeGenerator {

  /** Above how many C parameters a constructor takes them packed ([[Model.packed]]). A parameter
    * takes at most 2 of the 254 slots of a Scala method, and the error parameters 2 more.
    */
  val PackedArity = 100

  /** How many C parameters a field takes in a constructor. */
  def arity(f: Field): Int =
    if f.elem == Elem.Other then 0
    else {
      val value = f.wrap match {
        case Wrap.List | Wrap.Dict => 1
        case _ =>
          f.elem match {
            case Elem.Str | Elem.Text(_, _, _) => 2
            case Elem.Unit | Elem.Other => 0
            case _ => 1
          }
      }
      value + (if f.hasState then 1 else 0)
    }

  /** A Python tuple of the expressions. */
  def pyTuple(items: Seq[String]): String =
    if items.isEmpty then "()" else items.mkString("(", ", ", ",)")

  /** FNV-1a, 64 bits, of the UTF-8 of [[text]]: a fingerprint, not for security. */
  def fnv1a64(text: String): Long =
    text.getBytes(java.nio.charset.StandardCharsets.UTF_8).foldLeft(0xcbf29ce484222325L) { (h, b) =>
      (h ^ (b & 0xff)) * 0x100000001b3L
    }

  /** What a value is, without its wrapper. */
  enum Elem {
    case Str, I32, F32, F64, Bool, Other, Unit
    case Enum(ev: EnumView)
    case Obj(cv: ClassView)

    /** A value that crosses the bridge as a string, such as a URI, a date or a reference.
      *
      * @param decode
      *   the Scala expression that makes the value from the Scala string expression it is given
      * @param encode
      *   the Scala expression that makes the string from the value expression it is given
      * @param py
      *   what Python does with the string
      */
    case Text(decode: String => String, encode: String => String, py: PyText)
  }

  /** How Python sends and reads the string of an [[Elem.Text]]. The order is that of
    * `linkml_bridge.TEXT_KINDS`, which the C extension indexes by position.
    */
  enum PyText(val kind: String, val readHint: String, val argHint: String) {

    /** Sent and read as is, such as a URI. */
    case Plain extends PyText("STR", "str", "str")

    /** A date, a time or a date and time, in ISO 8601. Sent as a string or as a `datetime` value.
      */
    case Iso extends PyText("TEXT_ISO", "str", "str | datetime.date | datetime.time")

    /** A decimal, read as a `decimal.Decimal`. */
    case Decimal
        extends PyText("TEXT_DECIMAL", "decimal.Decimal", "decimal.Decimal | int | float | str")

    /** A reference to an object whose identifier is an integer. */
    case IntId extends PyText("TEXT_INT_ID", "int", "int | str")

    /** Any JSON value, such as a union of types, a language string or `linkml:Any`. */
    case Json extends PyText("TEXT_JSON", "Any", "Any")
  }

  /** How many values a field holds. */
  enum Wrap {
    case Plain, Opt, List, Dict
  }

  /** A field of a case class, or a parameter of a function.
    *
    * @param c
    *   the name in C symbols
    * @param py
    *   the Python attribute or argument name
    * @param scala
    *   the Scala field name
    * @param elemType
    *   the Scala type of one value, without the `Option`, `Seq` or `Map`
    * @param default
    *   the Scala default, used when Python leaves the argument out
    */
  final case class Field(
      linkml: String,
      c: String,
      py: String,
      scala: String,
      elemType: String,
      elem: Elem,
      wrap: Wrap,
      default: Option[String],
      description: Option[String],
  ) {

    /** Whether the argument comes with a state: left out, None, or a value. */
    def hasState: Boolean = default.isDefined || wrap == Wrap.Opt

    /** The name of its C parameter in Scala, which cannot clash with the fixed ones. */
    def arg: String = "p_".concat(c)
  }

  /** Whether a value crosses the bridge as a string. */
  def isString(e: Elem): Boolean = e match {
    case Elem.Str | Elem.Other | Elem.Text(_, _, _) => true
    case _ => false
  }

  /** A name usable in a C symbol. */
  def cName(name: String): String =
    name.map(ch => if ch.isLetterOrDigit && ch < 128 then ch else '_')

  private def pyString(s: String): String =
    "\"" + s.flatMap {
      case '\\' => "\\\\"
      case '"' => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case ch => ch.toString
    } + "\""

  private def cString(s: String): String =
    "\"" + s.flatMap {
      case '\\' => "\\\\"
      case '"' => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case '?' => "\\?"
      case ch => ch.toString
    } + "\""

  private def docstring(text: Option[String], indent: String): String =
    text.fold("")(t =>
      s"$indent\"\"\"${t.replace("\\", "\\\\").replace("\"\"\"", "\\\"\\\"\\\"")}\"\"\"\n",
    )
}
