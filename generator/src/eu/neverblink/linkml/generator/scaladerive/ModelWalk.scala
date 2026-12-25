package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*
import eu.neverblink.linkml.runtime.walk.ValueKind

import scala.collection.mutable

/** Writes a walk over all classes of the model that takes its actions later, when code that uses it
  * is compiled or run. A [[MetaWalkDerivation]] instead has the actions as text in its rules.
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
  private val context = unusedName("C", model.typeNames)
  private val result = unusedName("R", model.typeNames)
  private val copyName = unusedName("Copy", model.typeNames)

  private def unusedName(name: String, used: String => Boolean): String =
    if (used(name)) unusedName(name.concat("_"), used) else name

  // --- The kinds of values ---

  private val classes = model.classes.filter(_.implName.isDefined)

  /** The types of the values that have a [[ValueKind]], by index. Objects come last, so that the
    * types that share a bit in a large schema are objects. An interface has no kind of its own: its
    * values have the kinds of their case classes.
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
      val name = unusedName(kindName(t), used.contains)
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
      classes.filter(c => c.name == n || c.ancestors.contains(n))
        .foldLeft(0L)((acc, c) => acc | bitsInClass(c.implName.get))
    case other => ownBit(other)
  }

  private def literal(bits: Long): String = s"0x${bits.toHexString}L"

  // --- The walk ---

  /** Rules whose code calls the methods of `actions`. The generated code skips a part if `kinds`,
    * the bits of the kinds that the actions handle, has none of the bits of that part.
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

    override private[scaladerive] def methodName(t: Ty): String = t match {
      case Ty.One(ValueType.Impl(_)) => "walk"
      case _ => super.methodName(t)
    }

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
      s"WalkActions.reaches(kinds, ${literal(bits)}, ${env("c")})"

    private def field(c: ClassDef, f: Field): String =
      s"${ScalaGenerator.scalaStringLiteral(c.name)}, ${ScalaGenerator.scalaStringLiteral(f.key)}"
  }

  private val methods: Seq[WalkMethod] = Walk(model, Rules).allMethods()

  private val (objectMethods, partMethods) = methods.partition(m => isObject(m.tpe))

  private def isObject(t: Ty): Boolean = t match {
    case Ty.One(v) => isObject(v)
    case _ => false
  }

  private def signature(m: WalkMethod): String =
    s"def ${m.name}(x: ${m.tpe.scalaType}, c: $context): $result"

  // --- The files ---

  def files: Seq[(String, String)] = Seq(
    s"$kindsName.scala" -> kindsFile,
    s"$walkName.scala" -> walkFile,
    s"$visitorName.scala" -> visitorFile,
  )

  private def kindsFile: String = {
    val values = types.indices.map { i =>
      val tpe = types(i).scalaType
      s"  val ${kindNames(i)}: ValueKind[$tpe] =\n" +
        s"    new ValueKind[$tpe](${ScalaGenerator.scalaStringLiteral(tpe)}, $i)\n"
    }.mkString
    s"""package ${model.pkg}
       |
       |import eu.neverblink.linkml.runtime.*
       |import eu.neverblink.linkml.runtime.walk.ValueKind
       |
       |/** The kinds of values in the classes of the schema, to choose what a [[$visitorName]] looks for. */
       |object $kindsName {
       |$values
       |  /** All kinds, by index. */
       |  val all: IndexedSeq[ValueKind[?]] = Vector(${kindNames.mkString(", ")})
       |}
       |""".stripMargin
  }

  private def walkFile: String = {
    val typeParams = s"[$context, $result]"
    val actions = s"inline actions: WalkActions$typeParams"
    // A model with only abstract classes has no kinds
    val handled =
      if (types.isEmpty) "0L"
      else {
        types.map { t =>
          s"(inline if (actions.handles[${t.scalaType}]) ${literal(ownBit(t))} else 0L)"
        }.mkString(" |\n      ")
      }
    val delegates = objectMethods.map { m =>
      s"      ${signature(m)} = $walkName.fields$typeParams(actions, kinds, this, x, c)\n"
    }.mkString
    val parts = partMethods.map { m =>
      s"      ${signature(m)} =\n" +
        s"  if ((kinds & ${literal(bitsIn(m.tpe.value))}) != 0L) {\n${m.body}  } else actions.empty\n"
    }.mkString
    val fields = objectMethods.map { m =>
      s"""  inline def fields$typeParams(
         |      $actions,
         |      inline kinds: Long,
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
       |import eu.neverblink.linkml.runtime.walk.WalkActions
       |
       |/** A walk over the values in objects of the schema's classes, at any depth.
       |  *
       |  * [[$walkName.apply]] makes one from [[WalkActions]]. The generated code uses the methods other
       |  * than `walk` for lists, maps and options.
       |  *
       |  * @tparam $context
       |  *   the context passed down
       |  * @tparam $result
       |  *   the result of each part
       |  */
       |trait $walkName$typeParams {
       |${methods.map(m => s"  ${signature(m)}\n").mkString}}
       |
       |object $walkName {
       |
       |  /** Returns a walk with the code of `actions` copied into it. Every use compiles a new copy of
       |    * the walk, so keep the result in a `val`.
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
       |  /** Returns the bits of the kinds that `actions` handles, as a constant. */
       |  transparent inline def kindsOf$typeParams($actions): Long =
       |    $handled
       |
       |  // Each `fields` method walks one object with `actions` and the objects in it with `w`. Call it
       |  // directly to use other actions for the first object, such as ones that skip some of its fields.
       |
       |$fields}
       |""".stripMargin
  }

  private def visitorFile: String = {
    val walks = objectMethods.map { m =>
      s"  def walk(x: ${m.tpe.scalaType}): Unit = $visitorName.walk.walk(x, handlers.start)\n"
    }.mkString
    s"""package ${model.pkg}
       |
       |import eu.neverblink.linkml.runtime.walk.*
       |
       |/** Runs lambdas on the values in an object of the schema's classes, at any depth.
       |  *
       |  * Choose the values with [[on]] and the kinds in [[$kindsName]], then call `walk`. A visitor is
       |  * immutable, so `on` returns a new one.
       |  */
       |final class $visitorName private (handlers: ValueHandlers) {
       |
       |  /** Creates a visitor without handlers. */
       |  def this() = this(ValueHandlers($kindsName.all))
       |
       |  /** Returns this visitor with a handler for the values of a kind. An object is handled before the
       |    * values in it, and handlers of the same kind run in the order they were added.
       |    */
       |  def on[T](kind: ValueKind[T], handler: ValueHandler[T]): $visitorName =
       |    new $visitorName(handlers.on(kind, handler))
       |
       |$walks}
       |
       |object $visitorName {
       |  private val walk: $walkName[VisitorContext, Unit] = $walkName(VisitorActions)
       |}
       |""".stripMargin
  }
}
