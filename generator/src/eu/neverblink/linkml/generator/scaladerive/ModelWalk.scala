package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import eu.neverblink.linkml.runtime.walk.ValueKind

import scala.collection.mutable

/** Writes a walk over all classes of the model, without fixed actions. The code that uses the walk
  * passes the actions, which are compiled into it or run as lambdas. In a [[MetaWalkDerivation]],
  * the actions are part of the generated code.
  *
  * For the schema `meta` it writes three files:
  *   - `MetaValueKinds`: a [[ValueKind]] for each kind of value in the model.
  *   - `MetaWalk`: the walk. `MetaWalk(actions)` returns a walk with the code of
  *     [[eu.neverblink.linkml.runtime.walk.WalkActions]] copied into it at compile time.
  *   - `MetaVisitor`: a `MetaWalk` that runs lambdas, for use from Java and Kotlin, or when the
  *     actions are known only at run time.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  */
object ModelWalkDerivation extends Derivation {
  def files(model: ScalaModel): Seq[(String, String)] = ModelWalk(model).files
}

private final class ModelWalk(model: ScalaModel) {
  private val kindsName = Derivation.objectName(model, "ValueKinds")
  private val walkName = Derivation.objectName(model, "Walk")
  private val visitorName = Derivation.objectName(model, "Visitor")

  // Types that the generated walk defines, with names that hide no class of the model
  private val context = Derivation.unusedName("C", model.typeNames)
  private val result = Derivation.unusedName("R", model.typeNames)
  private val copyName = Derivation.unusedName("Copy", model.typeNames)

  // Types that the generated code uses. Their full names are needed only if the model has a class
  // with the same name.
  private val unit = typeName("scala", "Unit")
  private val long = typeName("scala", "Long")
  private val vector = typeName("scala.collection.immutable", "Vector")
  private val indexedSeq = typeName("scala.collection.immutable", "IndexedSeq")
  private val walkPackage = "eu.neverblink.linkml.runtime.walk"
  private val valueKind = typeName(walkPackage, "ValueKind")
  private val valueHandler = typeName(walkPackage, "ValueHandler")
  private val valueHandlers = typeName(walkPackage, "ValueHandlers")
  private val visitorActions = typeName(walkPackage, "VisitorActions")
  private val visitorContext = typeName(walkPackage, "VisitorContext")
  private val walkActions = typeName(walkPackage, "WalkActions")

  private def typeName(pkg: String, name: String): String =
    if (model.typeNames.contains(name)) s"_root_.$pkg.$name" else name

  /** Returns the import of those of the runtime's walk types that the code uses by their short
    * name.
    */
  private def walkImport(names: String*): String =
    names.filterNot(_.startsWith("_root_")).sorted match {
      case Seq() => ""
      case Seq(name) => s"import $walkPackage.$name\n"
      case several => several.mkString(s"import $walkPackage.{", ", ", "}\n")
    }

  // --- The kinds of values ---

  private val classes = model.classes.filter(_.implName.isDefined)

  /** The types of the values that have a [[ValueKind]], by index. Objects come last, so they are
    * the first to share a bit in a large schema. An interface has no kind: its values have the
    * kinds of their case classes.
    */
  private val types: Seq[ValueType] = {
    val fieldTypes = classes.flatMap(_.fields).map(_.valueType.dealiased).distinct
    fieldTypes.filterNot(v => isObject(v) || isInterface(v)) ++ classes.flatMap(_.implName).map(
      ValueType.Impl(_),
    )
  }

  private val indexes: Map[ValueType, Int] = types.zipWithIndex.toMap

  /** The names of the kinds in the generated object, by index. */
  private val kindNames: Seq[String] = {
    val used = mutable.HashSet.empty[String]
    types.map { t =>
      val name = Derivation.unusedName(kindName(t), used.contains)
      used.add(name)
      name
    }
  }

  private def isObject(v: ValueType): Boolean = v match {
    case ValueType.Impl(_) => true
    case _ => false
  }

  private def isInterface(v: ValueType): Boolean = v match {
    case ValueType.Interface(_) => true
    case _ => false
  }

  private def kindName(v: ValueType): String = v match {
    case ValueType.Ref(c) => Derivation.valueName(c, "Reference")
    case ValueType.Impl(n) => Derivation.valueName(n, "Object")
    case ValueType.Union(ms, _) =>
      Derivation.valueName(ms.map(m => ScalaModel.ident(m.scalaType)).mkString("Or"), "Value")
    case other => Derivation.valueName(other.scalaType, "Value")
  }

  private def kind(v: ValueType): String = s"$kindsName.${kindNames(indexes(v))}"

  /** The bits of the kinds of values that an object of each case class can hold at any depth,
    * including its own.
    */
  private val bitsInClass: Map[String, Long] = {
    val found = mutable.HashMap.empty[String, Long]
    classes.foreach(c => found(c.implName.get) = ownBit(ValueType.Impl(c.implName.get)))
    var changed = true
    while (changed) {
      changed = false
      classes.foreach { c =>
        val impl = c.implName.get
        val bits =
          c.fields.foldLeft(found(impl))((acc, f) => acc | bitsIn(f.valueType.dealiased, found))
        if (bits != found(impl)) {
          found(impl) = bits
          changed = true
        }
      }
    }
    found.toMap
  }

  private def ownBit(v: ValueType): Long = ValueKind.bit(indexes(v))

  private def bitsIn(v: ValueType): Long = bitsIn(v, bitsInClass)

  private def bitsIn(v: ValueType, bitsInClass: collection.Map[String, Long]): Long = v match {
    case ValueType.Impl(n) => bitsInClass(n)
    case ValueType.Interface(n) =>
      model.implementations(n).foldLeft(0L)((acc, impl) => acc | bitsInClass(impl))
    case other => ownBit(other)
  }

  private def literal(bits: Long): String = s"0x${bits.toHexString}L"

  // --- The walk ---

  /** Rules whose code calls the methods of `actions`. In the generated code, `kinds` has the bits
    * of the kinds that the actions handle. A part that can't hold any of those kinds is skipped.
    */
  private object Rules extends WalkRules {
    def prefix = "walk"
    def params = Seq("c" -> context)
    def tracksSteps = true
    def result = WalkResult.Combined(
      ModelWalk.this.result,
      "actions.empty",
      r => s"actions.isEmpty($r)",
      (a, b) => s"actions.plus($a, $b)",
      (r, step) =>
        step match {
          case Step.Field(key) =>
            s"actions.fromField($r, ${ScalaGenerator.scalaStringLiteral(key)})"
          case Step.Index(i) => s"actions.fromItem($r, $i)"
          case Step.Key(k) => s"actions.fromEntry($r, $k)"
        },
    )

    def leaf(v: ValueType, x: String, env: Env): Option[String] =
      Option.when(!isInterface(v))(value(v, x, env))

    override def visit(c: ClassDef, x: String, env: Env): Option[String] = c.implName.map { n =>
      val v = ValueType.Impl(n)
      s"if (${reaches(ownBit(v), env)}) ${value(v, x, env)} else actions.empty"
    }

    override def enterClass(c: ClassDef, x: String, env: Env): Env =
      env.updated("c", s"actions.enterObject($x, ${env("c")})")

    override def condition(c: ClassDef, f: Field, env: Env): Option[String] =
      Some(s"actions.enters(${field(c, f)}) && ${reaches(bitsIn(f.valueType.dealiased), env)}")

    override def enterField(c: ClassDef, f: Field, env: Env): Env =
      env.updated("c", s"actions.enterField(${field(c, f)}, ${env("c")})")

    override def enterStep(step: Step, env: Env): Env = step match {
      case Step.Field(_) => env // `enterField` has done it
      case Step.Index(i) => env.updated("c", s"actions.enterItem($i, ${env("c")})")
      case Step.Key(k) => env.updated("c", s"actions.enterEntry($k, ${env("c")})")
    }

    override def whenNone(c: ClassDef, f: Field, env: Env): Option[String] =
      Some(s"actions.missing(${field(c, f)}, ${env("c")})")

    private def value(v: ValueType, x: String, env: Env): String =
      s"actions.value[${v.scalaType}](${kind(v)}, $x, ${env("c")})"

    private def reaches(bits: Long, env: Env): String =
      s"$walkActions.reaches(kinds, ${literal(bits)}, ${env("c")})"

    private def field(c: ClassDef, f: Field): String =
      s"${ScalaGenerator.scalaStringLiteral(c.name)}, ${ScalaGenerator.scalaStringLiteral(f.key)}"
  }

  private val methods: Seq[WalkMethod] = Walk(model, Rules).allMethods()

  private val (objectMethods, partMethods) = methods.partition(m => isObject(m.tpe))

  private def isObject(t: Ty): Boolean = t match {
    case Ty.One(v) => isObject(v)
    case _ => false
  }

  private def signature(name: String, m: WalkMethod): String =
    s"def $name(x: ${m.tpe.scalaType}, c: $context): $result"

  /** The name of the method that walks the fields of an object with the actions as a parameter. */
  private def fieldsName(m: WalkMethod): String = s"fields_${m.tpe.key}"

  /** Returns `terms` joined with `|`, with parentheses that keep the nesting shallow. The compiler
    * runs out of stack on a long chain.
    */
  private def union(terms: Seq[String]): String =
    if (terms.isEmpty) "0L" // A model with only abstract classes has no kinds
    else if (terms.sizeIs == 1) terms.head
    else {
      val (left, right) = terms.splitAt(terms.size / 2)
      s"(${union(left)} |\n      ${union(right)})"
    }

  // --- The files ---

  def files: Seq[(String, String)] = Seq(
    s"$kindsName.scala" -> kindsFile,
    s"$walkName.scala" -> walkFile,
    s"$visitorName.scala" -> visitorFile,
  )

  private def kindsFile: String = {
    val values = types.indices.map { i =>
      val tpe = types(i).scalaType
      s"  val ${kindNames(i)}: $valueKind[$tpe] =\n" +
        s"    new $valueKind[$tpe](${ScalaGenerator.scalaStringLiteral(tpe)}, $i)\n"
    }.mkString
    s"""package ${model.pkg}
       |
       |import eu.neverblink.linkml.runtime.*
       |${walkImport(valueKind)}
       |/** The kinds of values in the classes of the schema. Pass one to `on` of a [[$visitorName]] to
       |  * handle the values of that kind.
       |  */
       |object $kindsName {
       |$values
       |  /** All kinds, by index. */
       |  val all: $indexedSeq[$valueKind[?]] = $vector(${kindNames.mkString(", ")})
       |}
       |""".stripMargin
  }

  private def walkFile: String = {
    val typeParams = s"[$context, $result]"
    val actions = s"inline actions: $walkActions$typeParams"
    val handled = union(types.map { t =>
      s"(inline if (actions.handles[${t.scalaType}]) ${literal(ownBit(t))} else 0L)"
    })
    val entries = objectMethods.map { m =>
      s"  final ${signature("walk", m)} = ${m.name}(x, c)\n"
    }.mkString
    val signatures = methods.map(m => s"  ${signature(m.name, m)}\n").mkString
    val delegates = objectMethods.map { m =>
      s"      ${signature(m.name, m)} =\n" +
        s"        $walkName.${fieldsName(m)}$typeParams(actions, kinds, this, x, c)\n"
    }.mkString
    val parts = partMethods.map { m =>
      s"      ${signature(m.name, m)} =\n" +
        s"  if ((kinds & ${literal(bitsIn(m.tpe.value))}) != 0L) {\n${m.body}  } else actions.empty\n"
    }.mkString
    val fieldsEntries = objectMethods.map { m =>
      s"""  inline def fields$typeParams(
         |      $actions,
         |      w: $walkName$typeParams,
         |      x: ${m.tpe.scalaType},
         |      c: $context,
         |  ): $result = ${fieldsName(m)}$typeParams(actions, kindsOf$typeParams(actions), w, x, c)
         |""".stripMargin
    }.mkString("\n")
    val fields = objectMethods.map { m =>
      s"""  inline def ${fieldsName(m)}$typeParams(
         |      $actions,
         |      inline kinds: $long,
         |      w: $walkName$typeParams,
         |      x: ${m.tpe.scalaType},
         |      c: $context,
         |  ): $result = {
         |    import w.*
         |${m.body}  }
         |""".stripMargin
    }.mkString("\n")
    s"""package ${model.pkg}
       |
       |import eu.neverblink.linkml.runtime.*
       |${walkImport(walkActions)}
       |/** A walk over the values in objects of the schema's classes, at any depth.
       |  *
       |  * Create one from [[$walkActions]] with [[$walkName.apply]], then call `walk`. The other methods
       |  * are for the generated code.
       |  *
       |  * @tparam $context
       |  *   the context passed down
       |  * @tparam $result
       |  *   the result for a value, such as a list of problems, or `Unit`
       |  */
       |trait $walkName$typeParams {
       |$entries
       |$signatures}
       |
       |object $walkName {
       |
       |  /** Returns a walk with the code of `actions` copied into it. Each call adds another copy of the
       |    * whole walk to the compiled code, so keep the result in a `val`.
       |    */
       |  inline def apply$typeParams($actions): $walkName$typeParams = {
       |    inline val kinds = kindsOf$typeParams(actions)
       |    // Not an anonymous class, because the compiler warns about those in inline methods
       |    final class $copyName extends $walkName$typeParams {
       |$delegates
       |$parts    }
       |    new $copyName
       |  }
       |
       |  // Each `fields` method walks one object with `actions`, and the objects inside it with `w`. Call
       |  // it to use other actions for the first object, for example to skip some of its fields.
       |
       |$fieldsEntries
       |  // The methods below are for the generated code
       |
       |  /** Returns the bits of the kinds that `actions` handles, as a constant. */
       |  transparent inline def kindsOf$typeParams($actions): $long =
       |    $handled
       |
       |$fields}
       |""".stripMargin
  }

  private def visitorFile: String = {
    val walks = objectMethods.map { m =>
      s"  def walk(x: ${m.tpe.scalaType}): $unit = $visitorName.walk.${m.name}(x, handlers.start)\n"
    }.mkString
    val imports =
      walkImport(valueHandler, valueHandlers, valueKind, visitorActions, visitorContext)
    s"""package ${model.pkg}
       |
       |$imports
       |/** Runs lambdas on an object of the schema's classes and on the values in it, at any depth.
       |  *
       |  * Add a lambda for a kind of value with [[on]], then call `walk`. The kinds are in
       |  * [[$kindsName]]. An abstract class has no kind: use the kinds of its concrete classes. A field
       |  * with a union type has a kind of its own, and so do `uriorcurie` fields, whose values a handler
       |  * for `uri` doesn't get. A visitor is immutable, so `on` returns a new one.
       |  */
       |final class $visitorName private (handlers: $valueHandlers) {
       |
       |  /** Creates a visitor without handlers. */
       |  def this() = this($valueHandlers($kindsName.all))
       |
       |  /** Returns this visitor with a handler for the values of a kind. An object is handled before the
       |    * values in it, and handlers of the same kind run in the order they were added.
       |    */
       |  def on[T](kind: $valueKind[T], handler: $valueHandler[T]): $visitorName =
       |    new $visitorName(handlers.on(kind, handler))
       |
       |$walks}
       |
       |object $visitorName {
       |  private val walk: $walkName[$visitorContext, $unit] = $walkName($visitorActions)
       |}
       |""".stripMargin
  }
}
