package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import eu.neverblink.linkml.generator.scaladerive.JavaBridgeRenamer as Names
import eu.neverblink.linkml.generator.util.margin

/** Writes the builders of [[JavaBridgeDerivation]].
  *
  * A builder holds Scala values, not Java ones: `from` and `build` copy references, and only the
  * values that are set get converted.
  */
private final class JavaBuilderWriter(model: ScalaModel, names: JavaBridgeRenamer) {
  import JavaBridgeDerivation.scalarConvert

  private val javaPackage = Names.packageName(model.pkg)

  /** The unions of the fields, each with the name of its `Convert`. */
  private val unions: Map[ValueType, String] =
    model.classes.flatMap(_.fields).map(_.valueType.dealiased).distinct
      .collect { case u: ValueType.Union => u -> u.key }.toMap

  /** A type that Java code can pass for a value.
    *
    * @param tpe
    *   the Scala name of the type
    * @param toScala
    *   returns the Scala expression that converts a value of this type to the type of the field
    */
  private final case class Input(tpe: String, toScala: String => String = identity) {
    def isPrimitive: Boolean = JavaBuilderWriter.boxed.contains(tpe)
  }

  /** What Java code can pass for the values of a [[ValueType]].
    *
    * @param main
    *   the type that lists and `Optional`s hold
    * @param others
    *   other types that setters take, such as `String` for a reference
    * @param varargs
    *   the type that the setter of a list takes as varargs, if there is one. There can only be one,
    *   as Scala also makes a `Seq` overload for each.
    */
  private final case class JavaType(
      main: Input,
      others: Seq[Input] = Nil,
      varargs: Option[Input] = None,
  ) {
    def inputs: Seq[Input] = main +: others

    /** The main type as a type argument. */
    def boxed: String = JavaBuilderWriter.boxed.getOrElse(main.tpe, main.tpe)
  }

  /** @param builder
    *   the name of the builder with the setter
    */
  private def javaType(v: ValueType, builder: String): JavaType = v match {
    case ValueType.Union(_, _) =>
      v.flatMembers match {
        // Types that are the same in Scala, such as two that are based on `string`
        case Seq(only) => javaType(only, builder)
        // One setter for all members, as for the wrapper. Overloads could have the same type, such
        // as `String` for a URI and a CURIE.
        case _ =>
          val convert = s"$builder.${unions(v.dealiased)}.convert[${v.scalaType}]"
          JavaType(Input("JObject", x => s"$convert($x)"))
      }
    case ValueType.Ref(c) =>
      withOther(Input(v.scalaType), Input("String", x => s"Reference[$c]($x)"))
    case ValueType.Enum(n) =>
      // The full name, as `n` alone is the Scala enum
      val main = Input(s"_root_.$javaPackage.${Names.typeName(n)}", x => s"$x.toScala()")
      JavaType(main, Seq(Input(n)), Some(main))
    case ValueType.Impl(_) | ValueType.Interface(_) => plain(v.scalaType)
    case ValueType.Scalar(b, _) =>
      def other(tpe: String, f: String): JavaType =
        withOther(Input(b.scalaName), Input(tpe, x => s"$f($x)"))
      b match {
        case Builtin.Decimal =>
          val main = Input("JBigDecimal", x => s"BigDecimal($x)")
          JavaType(main, varargs = Some(main))
        case Builtin.Any => other("String", "LinkmlAny.text")
        case Builtin.Text => other("String", "PlainText")
        case Builtin.UriOrCurie => other("String", "JavaBridge.uriOrCurie")
        case Builtin.Uri => other("String", "Uri")
        case Builtin.Curie => other("String", "Curie")
        case Builtin.Date => other("JLocalDate", "JavaBridge.date")
        case Builtin.Time => other("JOffsetTime", "JavaBridge.time")
        case Builtin.DateTime => other("JOffsetDateTime", "JavaBridge.dateTime")
        case Builtin.NcName => plain("String")
        case _ => plain(b.scalaName)
      }
  }

  private def plain(tpe: String): JavaType = JavaType(Input(tpe), varargs = Some(Input(tpe)))

  private def withOther(main: Input, other: Input): JavaType =
    JavaType(main, others = Seq(other), varargs = Some(other))

  def builderFile(c: ClassDef, impl: String): (String, String) = {
    val name = names.builder(c)
    // The full name, as the short one is the Scala class
    val wrapper = s"_root_.$javaPackage.${Names.wrapper(c, impl)}"
    val fields = c.fields.zip(names.builderMembers(c)).map(BuilderField(name, impl, _, _))
    def lines(f: BuilderField => Seq[String]): String = fields.flatMap(f).map(_ + "\n").mkString
    val methods = fields.map(_.methods).mkString("\n\n")
    val converts = unions.toSeq.filter((_, u) => methods.contains(s"$name.$u.")).sortBy(_._2)
      .map { (v, u) =>
        val members = v.flatMembers.collect { case ValueType.Scalar(b, _) => scalarConvert(b) }
        s"  private val $u = bridge.Convert.union(${members.mkString(", ")})\n"
      }.mkString
    file(
      name,
      margin"""/** Builds a [[$impl]] from Java values.
         |  *
         |  * A setter replaces the value of a field, and an `add` method adds to a list or map.
         |  * A null or an empty `Optional` clears an optional field. A null collection is an
         |  * empty one. A map can be set from a collection, keyed by the identifiers of its
         |  * values.
         |  *
         |  * A builder can build more than once. It is not thread-safe.
         |  */
         |final class $name private () {
         |${lines(_.variables)}
         |$methods
         |
         |  /** Returns a [[$impl]] with the values set so far.
         |    *
         |    * @throws IllegalStateException
         |    *   if a required field is not set
         |    */
         |  def build(): $impl = {
         |${lines(_.check.toSeq)}    new $impl(
         |${lines(f => Seq(s"      ${f.result},"))}    )
         |  }
         |
         |  /** Returns the result of [[build]] in its Java wrapper. */
         |  def buildWrapped(): $wrapper = $wrapper.of(build())
         |}
         |
         |object $name {
         |$converts
         |  /** Returns a builder whose fields have the defaults of the schema. */
         |  def create(): $name = {
         |    val b = new $name
         |${lines(_.setDefault.toSeq)}    b
         |  }
         |
         |  /** Returns a builder whose fields have the values of `value`. */
         |  def from(value: $impl): $name = {
         |    val b = new $name
         |${lines(_.copy)}    b
         |  }
         |}
         |""",
    )
  }

  /** The parts of the builder `builder` of the case class `impl` for the field `f`. */
  private final class BuilderField(
      builder: String,
      impl: String,
      f: Field,
      member: Names.BuilderMember,
  ) {
    import member.{add, javaName, method, variable}

    private val java = javaType(f.valueType, builder)
    private val default = JavaBridgeDerivation.default(f)
    private val shape = f.wrapper.shape
    private val scalaType = f.valueType.scalaType

    /** The variable that is true once the field is set, for a primitive, which can't be null. */
    private val isSet: Option[String] =
      Option.when(default.isEmpty && shape == Shape.One && java.main.isPrimitive)(
        member.isSet,
      )

    def variables: Seq[String] =
      s"  private var $variable: ${f.scalaType} = uninitialized" +:
        isSet.map(v => s"  private var $v = false").toSeq

    def setDefault: Option[String] = default.map(d => s"    b.$variable = $d")

    def copy: Seq[String] =
      s"    b.$variable = value.${f.scalaName}" +: isSet.map(v => s"    b.$v = true").toSeq

    def check: Option[String] = Option.when(default.isEmpty) {
      val missing = isSet.fold(s"JavaBridge.isMissing($variable)")("!".concat)
      s"    if ($missing) throw JavaBridge.missing(${literal(impl)}, ${literal(javaName)})"
    }

    def result: String = shape match {
      case Shape.One | Shape.Opt => variable
      case Shape.Many => s"JavaBridge.toSeq($variable)"
      case Shape.Dict => s"JavaBridge.toMap($variable)"
    }

    def methods: String = (shape match {
      case Shape.One =>
        java.inputs.map { i =>
          val value =
            if (i.isPrimitive) "value"
            else i.toScala(s"JavaBridge.nonNull(value, ${literal(javaName)})")
          setter(method, s"value: ${i.tpe}", value)
        } ++ Option.when(f.wrapper == Wrapper.FalseByDefault && default.isDefined)(
          setter(method, "value: JBoolean", "(value ne null) && value.booleanValue"),
        )
      case Shape.Opt =>
        java.inputs.map { i =>
          val converted = i.toScala("value")
          val value =
            if (i.isPrimitive) "Some(value)"
            else if (converted == "value") "Option(value)"
            else s"if (value eq null) None else Some($converted)"
          setter(method, s"value: ${i.tpe}", value)
        } ++ Option.when(java.main.isPrimitive)(
          setter(
            method,
            s"value: ${java.boxed}",
            s"JavaBridge.nullable[$scalaType](value)",
          ),
        ) :+ setter(
          method,
          s"value: JOptional[? <: ${java.boxed}]",
          fromJava("JavaBridge.option", "value"),
        )
      case Shape.Many =>
        Seq(
          setter(
            method,
            s"values: JCollection[? <: ${java.boxed}]",
            fromJava("JavaBridge.seq", s"${input("values")}, $field"),
          ),
        ) ++ java.varargs.map { i =>
          val converted = i.toScala("x")
          val values = s"JavaBridge.varargs(${input("values")}, $field)"
          "  @varargs\n".concat(
            setter(
              method,
              s"values: ${i.tpe}*",
              if (converted == "x") values else s"$values.map(x => $converted)",
            ),
          )
        } ++ java.inputs.map { i =>
          setter(add, s"value: ${i.tpe}", s"JavaBridge.add($variable, ${element(i, "value")})")
        }
      case Shape.Dict => dictMethods
    }).mkString("\n\n")

    /** The name of the field for error messages, as a literal. */
    private def field: String = literal(javaName)

    /** Returns the expression for a collection, which can't be null if the field is required. */
    private def input(values: String): String =
      if (default.isEmpty) s"JavaBridge.nonNull($values, $field)" else values

    /** Returns the expression that converts `value`, which a list or map gets as an element. */
    private def element(i: Input, value: String): String =
      i.toScala(if (i.isPrimitive) value else s"JavaBridge.element($value, $field)")

    /** Returns the expression that converts a Java collection or `Optional` with `helper`, and then
      * its values.
      */
    private def fromJava(helper: String, arguments: String): String = {
      val converted = java.main.toScala("x")
      if (converted == "x") s"$helper[$scalaType]($arguments)"
      else s"$helper[${java.boxed}]($arguments).map(x => $converted)"
    }

    private def setter(name: String, parameter: String, value: String): String = {
      val set = isSet.filter(_ => name == method).fold("")(v => s"    $v = true\n")
      s"  def $name($parameter): $builder = {\n    $variable = $value\n$set    this\n  }"
    }

    private def dictMethods: Seq[String] = {
      val cls = f.valueType match {
        case ValueType.Impl(n) => model.classByImpl.get(n)
        case ValueType.Interface(n) => model.classByName.get(n)
        case _ => None
      }
      val byKey =
        setter(
          method,
          s"values: JMap[String, ? <: $scalaType]",
          s"JavaBridge.dict[$scalaType](${input("values")}, $field)",
        )
      val byId = cls.flatMap(_.idField).toSeq.flatMap { id =>
        val key = keyText(id)
        Seq(
          setter(
            method,
            s"values: JCollection[? <: $scalaType]",
            s"JavaBridge.dictBy[$scalaType](${input("values")}, $field)(x => ${key("x")})",
          ),
          setter(
            add,
            s"value: $scalaType",
            s"JavaBridge.put($variable, ${key(s"JavaBridge.element(value, $field)")}, value)",
          ),
        )
      }
      byKey +: (byId ++ cls.toSeq.flatMap(simpleAdds))
    }

    /** The `add` methods that take the key and the value of an entry of a simple dict. */
    private def simpleAdds(entry: ClassDef): Seq[String] = (for {
      _ <- Option.when(f.wrapper == Wrapper.Dict(DictForm.Simple))(())
      entryImpl <- entry.implName
      id <- entry.idField
      value <- entry.valueField
      if entry.fields.forall { x =>
        JavaBridgeDerivation.default(x).isDefined || (x eq id) || (x eq value)
      }
      idInput <- javaType(id.valueType, builder).inputs.find(_.tpe == "String")
      if id.wrapper == Wrapper.Plain
      wrap <- value.wrapper.shape match {
        case Shape.One => Some((x: String) => x)
        case Shape.Opt => Some((x: String) => s"Some($x)")
        case _ => None
      }
    } yield javaType(value.valueType, builder).inputs.map { i =>
      val entryValue = s"$entryImpl(${id.scalaName} = ${element(idInput, "key")}, " +
        s"${value.scalaName} = ${wrap(element(i, "value"))})"
      setter(add, s"key: String, value: ${i.tpe}", s"JavaBridge.put($variable, key, $entryValue)")
    }).getOrElse(Nil)

    /** Returns the expression for the key of a value in a map: the text of its identifier. */
    private def keyText(id: Field): String => String = id.valueType.dealiased match {
      case ValueType.Scalar(Builtin.Str, _) if id.wrapper == Wrapper.Plain =>
        x => s"$x.${id.scalaName}"
      case ValueType.Scalar(Builtin.UriOrCurie | Builtin.Uri | Builtin.Curie, _)
          if id.wrapper == Wrapper.Plain =>
        x => s"$x.${id.scalaName}.original"
      case _ => x => s"JavaBridge.keyText($x.${id.scalaName})"
    }
  }

  private def literal(text: String): String = ScalaGenerator.scalaStringLiteral(text)

  private def file(name: String, body: String): (String, String) = {
    val imports = JavaBuilderWriter.imports.collect {
      case (used, line) if body.contains(used) => s"import $line\n"
    }
    // The import makes `Book` the Scala class here, not its Java wrapper in the same package
    Names.path(model.pkg, name) ->
      s"package $javaPackage\n\nimport _root_.${model.pkg}.*\nimport eu.neverblink.linkml.runtime.*\n${imports.mkString}\n$body"
  }
}

private object JavaBuilderWriter {

  /** The boxed types of the Scala types that are primitives in Java. */
  private val boxed: Map[String, String] = Map(
    "Int" -> "Integer",
    "Float" -> "JFloat",
    "Double" -> "JDouble",
    "Boolean" -> "JBoolean",
  )

  /** The imports of the generated files, each with the text that shows that a file needs it. The
    * new names keep them apart from the classes of the schema, and from fields named `java`.
    */
  private val imports: Seq[(String, String)] = Seq(
    "JavaBridge." -> "eu.neverblink.linkml.javabridge.JavaBridge",
    "bridge." -> "eu.neverblink.linkml.javabridge as bridge",
    "JBigDecimal" -> "java.math.BigDecimal as JBigDecimal",
    "JBoolean" -> "java.lang.Boolean as JBoolean",
    "JCollection[" -> "java.util.Collection as JCollection",
    "JDouble" -> "java.lang.Double as JDouble",
    "JFloat" -> "java.lang.Float as JFloat",
    "JList[" -> "java.util.List as JList",
    "JLocalDate" -> "java.time.LocalDate as JLocalDate",
    "JMap[" -> "java.util.Map as JMap",
    "JObject" -> "java.lang.Object as JObject",
    "JOffsetDateTime" -> "java.time.OffsetDateTime as JOffsetDateTime",
    "JOffsetTime" -> "java.time.OffsetTime as JOffsetTime",
    "JOptional[" -> "java.util.Optional as JOptional",
    "@varargs" -> "scala.annotation.varargs",
    "uninitialized" -> "scala.compiletime.uninitialized",
  )
}
