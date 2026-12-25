package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import eu.neverblink.linkml.generator.scaladerive.JavaBridgeRenamer as Names
import eu.neverblink.linkml.generator.util.margin

/** Writes Java classes that wrap the Scala classes of a schema, and builders for the Scala classes.
  *
  * Scala's `Option`, `Seq`, `Map`, default arguments and case objects are awkward in Java. The
  * output has a class for each class of the schema and an enum for each enum, in the package
  * `javaapi` next to the Scala classes. Their names, getters, setters and types are those of
  * `JavaGenerator`. `Book.of` wraps a Scala value, and `toScala()` returns one. `BookBuilder` makes
  * a Scala value, or a wrapper, in one expression.
  *
  * The differences to `JavaGenerator` come from the Scala classes:
  *
  *   - New objects have the defaults of the schema, and an optional boolean is false, not null.
  *   - A mixin is an interface, so that a field can hold any class with the mixin. The metamodel's
  *     `EnumExpression` is one too, so make a new one with `EnumExpressionImpl`.
  *   - Every class that is abstract in the schema is abstract, as it has no case class.
  *
  * The output is Scala, so it takes types and default values directly from the generated classes,
  * and can read fields that are Java keywords, such as `abstract`. It uses the classes in
  * `eu.neverblink.linkml.javabridge`, and runs on the JVM only.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  */
object JavaBridgeDerivation extends Derivation {

  /** Returns the files, with paths relative to the directory of the Scala classes. */
  override def files(model: ScalaModel): Seq[(String, String)] = {
    val names = Names(model)
    val writer = JavaBridgeWriter(model, names)
    val builders = JavaBuilderWriter(model, names)
    model.enums.map(writer.enumFile) ++ model.classes.flatMap { c =>
      writer.classFiles(c) ++ c.implName.map(builders.builderFile(c, _))
    }
  }

  /** Returns the default of a field, or None if Java code has to set the field. That includes a
    * slot that only a `slot_usage` makes required. Its Scala field has an empty default, as in the
    * parent class.
    */
  private[scaladerive] def default(f: Field): Option[String] =
    f.default.filter(_ => f.serializeDefault || !f.required)

  /** Returns the expression for the `Convert` of a type with single values. */
  private[scaladerive] def scalarConvert(b: Builtin): String = {
    val name = b match {
      case Builtin.Str | Builtin.NcName => "string"
      case Builtin.Int32 => "integer"
      case Builtin.Float32 => "float"
      case Builtin.Float64 => "double"
      case Builtin.Bool => "boolean"
      case Builtin.Decimal => "decimal"
      case Builtin.Any => "any"
      case Builtin.Text => "text"
      case Builtin.UriOrCurie => "uriOrCurie"
      case Builtin.Uri => "uri"
      case Builtin.Curie => "curie"
      case Builtin.Date => "date"
      case Builtin.Time => "time"
      case Builtin.DateTime => "dateTime"
      case Builtin.Unknown(_) => "unknown"
    }
    s"bridge.Convert.$name"
  }
}

private final class JavaBridgeWriter(model: ScalaModel, names: JavaBridgeRenamer) {
  import JavaBridgeDerivation.{default, scalarConvert}
  import names.families

  // --- Java types ---

  /** Returns the Java type of one value. */
  private def javaType(v: ValueType): String = v match {
    case ValueType.Union(_, _) =>
      v.flatMembers.map(javaType).distinct match {
        case Seq(only) => only
        case _ => "Object"
      }
    case ValueType.Ref(_) => if (isIntegerReference(v)) "JLong" else "String"
    case ValueType.Enum(n) => Names.typeName(n)
    case ValueType.Impl(n) => Names.typeName(model.classByImpl(n).name)
    case ValueType.Interface(n) => Names.typeName(n)
    case ValueType.Scalar(b, _) =>
      b match {
        case Builtin.Str | Builtin.NcName | Builtin.UriOrCurie | Builtin.Uri | Builtin.Curie =>
          "String"
        case Builtin.Int32 => "JLong"
        case Builtin.Float32 | Builtin.Float64 => "JDouble"
        case Builtin.Bool => "JBoolean"
        case Builtin.Decimal => "JBigDecimal"
        case Builtin.Date => "JLocalDate"
        case Builtin.Time => "JOffsetTime"
        case Builtin.DateTime => "JOffsetDateTime"
        case Builtin.Any | Builtin.Text | Builtin.Unknown(_) => "Object"
      }
  }

  private def isIntegerReference(v: ValueType): Boolean = v match {
    case ValueType.Ref(c) =>
      model.classByName.get(c).flatMap(_.idField)
        .exists(_.valueType.dealiased == ValueType.Scalar(Builtin.Int32))
    case _ => false
  }

  /** Returns the Java type of a field. A class can narrow the type of an inherited field, but a
    * Java setter has to keep its type. So this is the type in the class that declares the field, or
    * `Object` if there are several with different types.
    */
  private def fieldType(c: ClassDef, f: Field): String = {
    val types = families.declarations(c, f).map((_, declared) => javaType(declared.valueType))
    val value = if (types.distinct.sizeIs == 1) types.head else "Object"
    f.wrapper.shape match {
      case Shape.One | Shape.Opt => value
      case Shape.Many => s"JList[$value]"
      case Shape.Dict => s"JMap[String, $value]"
    }
  }

  // --- Conversions ---

  /** Returns the expression for the `Convert` of one value. */
  private def convert(v: ValueType): String = v match {
    case ValueType.Union(_, _) =>
      v.flatMembers.map(convert).mkString("bridge.Convert.union(", ", ", ")")
    case ValueType.Ref(_) =>
      if (isIntegerReference(v)) "bridge.Convert.integerReference" else "bridge.Convert.reference"
    case ValueType.Enum(n) => s"bridge.Convert.constant(${Names.typeName(n)}.of)(_.toScala())"
    case ValueType.Impl(n) => nested(v, n)
    case ValueType.Interface(n) => nested(v, n)
    case ValueType.Scalar(b, _) => scalarConvert(b)
  }

  private def nested(v: ValueType, target: String): String =
    s"bridge.Convert.nested(${javaType(v)}.of)(_.toScala(), classOf[data.$target])"

  /** Returns the expression for the `Convert` of a field. */
  private def convert(f: Field): String = {
    val item = convert(f.valueType)
    val required = if (default(f).isEmpty) ".required" else ""
    f.wrapper.shape match {
      case Shape.One => item
      case Shape.Opt => s"bridge.Convert.optional($item)$required"
      case Shape.Many => s"bridge.Convert.list($item)$required"
      case Shape.Dict => s"${dictConvert(f.valueType, item)}$required"
    }
  }

  private def dictConvert(v: ValueType, item: String): String = (for {
    c <- v match {
      case ValueType.Impl(n) => model.classByImpl.get(n)
      case ValueType.Interface(n) => model.classByName.get(n)
      case _ => None
    }
    key <- c.idField
    parse <- fieldType(c, key) match {
      case "String" => Some("identity")
      case "JLong" => Some("JLong.valueOf(_)")
      case _ => None
    }
  } yield {
    val (get, set) = (names.getter(c, key), names.setter(c, key))
    s"bridge.Convert.dictByKey($item)(_.$get())(_.$set(_), $parse)"
  }).getOrElse(s"bridge.Convert.dict($item)")

  // --- Classes ---

  /** Returns the class that the Java class of `c` extends: the closest ancestor that is not a
    * trait.
    */
  private def superclass(c: ClassDef): Option[ClassDef] = {
    val candidates = c.parents.map(model.classByName)
      .flatMap(p => if (p.isTrait) superclass(p) else Some(p))
    candidates.find(p => candidates.forall(o => (o eq p) || p.ancestors.contains(o.name)))
  }

  /** The fields of a class, starting with those of its superclass, in the same order. */
  private def ordered(c: ClassDef): Seq[Field] = {
    val inherited =
      superclass(c).fold(Nil)(ordered).flatMap(p => c.fields.find(_.scalaName == p.scalaName))
    inherited ++ c.fields.filterNot(inherited.contains)
  }

  def classFiles(c: ClassDef): Seq[(String, String)] =
    if (c.isTrait) interfaceFile(c) +: c.implName.map(classFile(c, _, Seq(c.name))).toSeq
    else Seq(classFile(c, c.name, c.parents.filter(model.classByName(_).isTrait)))

  private def interfaceFile(c: ClassDef): (String, String) = {
    val name = Names.typeName(c.name)
    val inherited = c.parents.flatMap(model.classByName(_).fields.map(_.scalaName)).toSet
    val accessors = c.fields.filterNot(f => inherited(f.scalaName)).map { f =>
      s"""  def ${names.getter(c, f)}(): ${fieldType(c, f)}
         |  def ${names.setter(c, f)}(value: ${fieldType(c, f)}): Unit
         |
         |""".stripMargin
    }
    val parents = c.parents.map(Names.typeName)
    file(
      name,
      margin"""/** A changeable [[data.${c.name}]] for Java. */
         |trait $name${if (parents.isEmpty) "" else parents.mkString(" extends ", ", ", "")} {
         |${accessors.mkString}  /** Returns this object as a value of the Scala class. */
         |  def toScala(): data.${c.name}
         |}
         |
         |object $name {
         |${of(c, name, None)}
         |}
         |""",
    )
  }

  /** Returns the class `scalaName` for `c`, which can be the case class of a trait. */
  private def classFile(
      c: ClassDef,
      scalaName: String,
      interfaces: Seq[String],
  ): (String, String) = {
    val name = Names.typeName(scalaName)
    val parent = superclass(c)
    val fields = ordered(c).zipWithIndex
    val accessors = fields.drop(parent.fold(0)(_.fields.size)).map { (f, i) =>
      val tpe = fieldType(c, f)
      s"""  def ${names.getter(c, f)}(): $tpe = get($i)
         |
         |  def ${names.setter(c, f)}(value: $tpe): Unit = set($i, value)
         |
         |""".stripMargin
    }
    val definitions = fields.map { (f, _) =>
      val read = s"(_: data.$scalaName).${f.scalaName}"
      s"    bridge.Field(${literal(names.field(c, f))}, $read, ${convert(f)}),\n"
    }
    val defaults = for {
      (f, i) <- fields
      value <- default(f)
      if !JavaBridgeWriter.emptyValues(value)
    } yield s"    init($i, $value)\n"
    // An abstract class has no objects of its own
    val (constructor, table) =
      if (c.implName.isEmpty) ("", "")
      else
        (
          margin"""  /** Makes an object with the defaults of the schema. */
             |  def this() = {
             |    this($name.fields, null)
             |${if (defaults.isEmpty) "" else JavaBridgeWriter.localImports}${defaults.mkString}  }
             |
             |""",
          margin"""  private val fields = bridge.Fields(
             |    ${literal(name)},
             |${definitions.mkString}  )
             |
             |""",
        )
    val extended = parent.fold("bridge.JavaObject")(p => Names.typeName(p.name))
    val mixed = interfaces.map(i => s", ${Names.typeName(i)}").mkString
    file(
      name,
      margin"""/** A changeable [[data.$scalaName]] for Java. Not thread-safe, even for reading. */
         |${
          if (c.implName.isEmpty) "abstract " else ""
        }class $name protected (fields: bridge.Fields, source: data.$scalaName)
         |    extends $extended(fields, source)$mixed {
         |
         |$constructor${accessors.mkString}${c.implName.fold(
          s"  override def toScala(): data.$scalaName",
        )(
          toScala(c, scalaName, _, fields.map(_._1)),
        )}
         |}
         |
         |object $name {
         |$table${of(c, scalaName, Some(name))}
         |}
         |""",
    )
  }

  private def toScala(c: ClassDef, tpe: String, impl: String, fields: Seq[Field]): String = {
    // In the order of the case class, as Scala doesn't infer the type of `value` otherwise. With
    // `this`, as the runtime library has an annotation called `value`.
    val arguments = c.fields.map { f =>
      val i = fields.indexOf(f)
      val value = default(f).filter(_ => f.wrapper.shape == Shape.One)
        .fold(s"this.value($i)")(d => s"this.valueOr($i, $d)")
      s"          ${f.scalaName} = $value,\n"
    }
    s"""  override def toScala(): data.$tpe =
       |    unchanged[data.$tpe]() match {
       |      case null =>
       |        import data.*
       |        import eu.neverblink.linkml.runtime.*
       |        new data.$impl(
       |${arguments.mkString}        )
       |      case value => value
       |    }""".stripMargin
  }

  /** Returns the method that wraps a value of the Scala class `scalaName`.
    *
    * @param wrapper
    *   the class to wrap values of `c` itself with, or None for a trait
    */
  private def of(c: ClassDef, scalaName: String, wrapper: Option[String]): String = {
    val name = Names.typeName(scalaName)
    val own = c.implName.map { impl =>
      val wrapped = wrapper.fold(s"${Names.typeName(impl)}.of(v)")(w => s"new $w(fields, v)")
      s"    case v: data.$impl => $wrapped\n"
    }
    // The case class of a trait has no subclasses
    val subclasses =
      if (c.isTrait && wrapper.isDefined) Nil
      else model.classes.filter(_.ancestors.contains(c.name))
    val cases = subclasses.flatMap { s =>
      s.implName.map { impl =>
        s"    case v: data.$impl => ${Names.wrapper(s, impl)}.of(v)\n"
      }
    }
    val body = (wrapper, cases) match {
      case (Some(w), Nil) if own.isDefined => s"new $w(fields, bridge.Fields.nonNull(value))"
      case _ =>
        s"""value match {
           |${own.mkString}${cases.mkString}    case _ => throw bridge.Fields.cannotWrap(value)
           |  }""".stripMargin
    }
    s"""  /** Wraps a Scala value, which doesn't change with the result. */
       |  def of(value: data.$scalaName): $name = $body""".stripMargin
  }

  // --- Enums ---

  def enumFile(e: EnumDef): (String, String) = {
    val name = Names.typeName(e.name)
    val constants = Names.constants(e)
    // The full name, as a constant can have the same name as the enum
    val scalaEnum = s"_root_.${model.pkg}.${e.name}"
    val cases = e.cases.zip(constants).map { case ((obj, text), constant) =>
      s"  case $constant extends $name($scalaEnum.$obj, ${literal(text)})"
    }
    file(
      name,
      margin"""/** The permissible values of [[data.${e.name}]] as a Java enum. */
         |enum $name(scalaValue: $scalaEnum, value: String) extends java.lang.Enum[$name] {
         |${cases.mkString("\n")}
         |
         |  /** Returns the value in the data. */
         |  def getValue(): String = value
         |
         |  def toScala(): $scalaEnum = scalaValue
         |
         |  override def toString: String = value
         |}
         |
         |object $name {
         |  private val constants = bridge.Constants(values)(${literal(
          name,
        )}, _.getValue(), _.toScala())
         |
         |  /** Returns the constant for a Scala value. */
         |  def of(value: $scalaEnum): $name = constants.of(value)
         |
         |  /** Returns the constant with the given value in the data.
         |    *
         |    * @throws IllegalArgumentException
         |    *   if no constant has it
         |    */
         |  def fromValue(value: Object): $name = constants.fromValue(value)
         |}
         |""",
    )
  }

  // --- Files ---

  private def literal(text: String): String = ScalaGenerator.scalaStringLiteral(text)

  private def file(name: String, body: String): (String, String) = {
    val imports = JavaBridgeWriter.imports.collect {
      case (used, line) if body.contains(used) => s"import $line\n"
    }
    Names.path(model.pkg, name) ->
      s"package ${Names.packageName(model.pkg)}\n\nimport _root_.${model.pkg} as data\n${imports.mkString}\n$body"
  }
}

private object JavaBridgeWriter {

  /** The defaults that are null in Java. */
  private val emptyValues = Set("None", "Seq()", "Map()")

  /** The imports for the default values, which refer to the Scala classes by their short names.
    * They are inside methods, as the Java classes have the same names.
    */
  private val localImports =
    "    import data.*\n    import eu.neverblink.linkml.runtime.*\n"

  /** The imports of the generated files, each with the text that shows that a file needs it. The
    * new names keep them apart from the classes of the schema.
    */
  private val imports: Seq[(String, String)] = Seq(
    "bridge." -> "eu.neverblink.linkml.javabridge as bridge",
    "JBigDecimal" -> "java.math.BigDecimal as JBigDecimal",
    "JBoolean" -> "java.lang.Boolean as JBoolean",
    "JDouble" -> "java.lang.Double as JDouble",
    "JList[" -> "java.util.List as JList",
    "JLocalDate" -> "java.time.LocalDate as JLocalDate",
    "JLong" -> "java.lang.Long as JLong",
    "JMap[" -> "java.util.Map as JMap",
    "JOffsetDateTime" -> "java.time.OffsetDateTime as JOffsetDateTime",
    "JOffsetTime" -> "java.time.OffsetTime as JOffsetTime",
  )
}
