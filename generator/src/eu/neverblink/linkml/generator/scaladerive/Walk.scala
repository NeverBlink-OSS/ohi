package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaModel
import eu.neverblink.linkml.generator.scala.ScalaModel.*

import scala.collection.mutable

/** The step from a value to one of its parts. The parameters of the cases are Scala expressions. */
enum Step {

  /** The field of a class with this YAML key. */
  case Field(key: String)

  /** An element of a list. `i` is an `Int` expression for its index. */
  case Index(i: String)

  /** An entry of a map. `k` is a `String` expression for its key. */
  case Key(k: String)
}

/** What each method of a walk returns. */
enum WalkResult {

  /** `Unit`: the walk works through side effects on its parameters, such as adding to a buffer. */
  case Effect

  /** A result built from the results of the parts, such as a list of problems.
    *
    * @param tpe
    *   the Scala type of the result
    * @param empty
    *   the Scala expression of an empty result
    * @param isEmpty
    *   returns the Scala expression that checks whether a result is empty
    * @param plus
    *   returns the Scala expression that combines two results
    * @param at
    *   returns the Scala expression of a part's result as seen from the value that holds the part,
    *   given the step to the part, such as `r.prependedPath("range/")`
    */
  case Combined(
      tpe: String,
      empty: String,
      isEmpty: String => String,
      plus: (String, String) => String,
      at: (String, Step) => String,
  )
}

/** The rules of a walk that [[Walk]] writes: the code for the values the walk doesn't go into, and
  * how the parameters change on the way down.
  *
  * A walk is a set of methods that visit the values inside a value of the model's classes. The
  * macros `ReferenceCollector.derived` and `MacroValidator.derived` in schemaview are walks. They
  * go through values in the same way and differ only in these rules.
  *
  * Each rule returns Scala source. It refers to the parameters through the expressions in an
  * [[Env]], which the rules may change on the way down.
  */
trait WalkRules {

  /** The prefix of each method name, such as `c` in `c_CSlotDefinition`. */
  def prefix: String

  /** The parameters passed down, after the value: (name, Scala type). The names must differ from
    * `x`, `e`, `i`, `k`, `it`, `acc` and `r`, which the generated code uses for its own values.
    */
  def params: Seq[(String, String)]

  /** What each method of the walk returns. */
  def result: WalkResult

  /** Returns the code for `x`, a value of type `v` that the walk doesn't go into: a statement for
    * [[WalkResult.Effect]], an expression of the result type otherwise. Returns None if the walk
    * does nothing with values of type `v`. Whether it returns None must depend only on `v`:
    * [[Walk]] calls it with placeholder arguments to decide which fields to leave out.
    *
    * Called for every value type except case classes. For an interface, None means that the walk
    * goes into the value, by matching on its case class.
    */
  def leaf(v: ValueType, x: String, env: Env): Option[String]

  /** Returns the code for `x`, a `c`, to run before the walk goes into its fields: a statement or
    * an expression as for [[leaf]]. Returns None to do nothing. As with [[leaf]], whether it
    * returns None must not depend on `env`.
    */
  def visit(c: ClassDef, x: String, env: Env): Option[String] = None

  /** Returns the fields of `c` that the walk goes into. */
  def fields(c: ClassDef): Seq[Field] = c.fields

  /** Returns the parameters for the fields of `x`, a `c`. */
  @scala.annotation.nowarn("msg=unused explicit parameter")
  def enterClass(c: ClassDef, x: String, env: Env): Env = env

  /** Returns a condition for going into the field `f` of a `c`, or None to always go into it. */
  def condition(c: ClassDef, f: Field, env: Env): Option[String] = None

  /** Returns the parameters for the value of the field `f` of a `c`. */
  @scala.annotation.nowarn("msg=unused explicit parameter")
  def enterField(c: ClassDef, f: Field, env: Env): Env = env

  /** Returns the parameters for a part of a value at the step. Called only if [[tracksSteps]]. */
  @scala.annotation.nowarn("msg=unused explicit parameter")
  def enterStep(step: Step, env: Env): Env = env

  /** True if the walk needs the step to each part: when [[enterStep]] changes the parameters, or
    * when [[WalkResult.Combined.at]] uses the step. With `false`, the code from `at` must not use
    * the index `i`, which is then not declared.
    */
  def tracksSteps: Boolean

  /** Returns the code to run when the optional field `f` of a `c` is `None`, or None to do nothing.
    * As with [[leaf]], whether it returns None must not depend on `env`.
    */
  def whenNone(c: ClassDef, f: Field, env: Env): Option[String] = None

  /** The name of the method for values of type `t`. */
  private[scaladerive] def methodName(t: Ty): String = s"${prefix}_${t.key}"
}

/** A method that [[Walk]] writes for values of type `tpe`. `body` is its Scala code. */
private[scaladerive] final case class WalkMethod(name: String, tpe: Ty, body: String)

/** The Scala expressions of the parameters of a walk, by name. */
type Env = Map[String, String]

/** Writes the methods of a walk that follows [[WalkRules]]: one method for each type the walk goes
  * into, written the first time it is needed.
  *
  * The walk skips the parts of a value where [[WalkRules.leaf]], [[WalkRules.visit]] and
  * [[WalkRules.whenNone]] return None at every depth, such as a list of strings when the rules
  * handle only references. In a value of an interface type, it finds only the case classes of the
  * model.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  */
final class Walk(model: ScalaModel, rules: WalkRules) {
  import rules.*

  private val start: Env = params.map((n, _) => n -> n).toMap

  private def effect: Boolean = result == WalkResult.Effect

  // --- Which values the walk goes into ---

  /** For each class, the case classes that implement it, including its own. */
  private val implementations: Map[String, Seq[String]] =
    model.classes.map { c =>
      c.name -> model.classes.filter(d => d.name == c.name || d.ancestors.contains(c.name))
        .flatMap(_.implName)
    }.toMap

  /** The case classes whose values contain, at some depth, a value that the rules handle. */
  private val relevantClasses: Set[String] = {
    val found = mutable.HashSet.empty[String]
    def holds(c: ClassDef): Boolean = visit(c, "x", start).isDefined || fields(c).exists { f =>
      (f.wrapper == Wrapper.Optional && whenNone(c, f, start).isDefined) ||
      relevantIn(f.valueType.dealiased, found)
    }
    val classes = model.classes.filter(_.implName.isDefined)
    var changed = true
    while (changed) {
      changed = false
      classes.foreach { c =>
        val impl = c.implName.get
        if (!found.contains(impl) && holds(c)) {
          found.add(impl)
          changed = true
        }
      }
    }
    found.toSet
  }

  private def relevant(v: ValueType): Boolean = relevantIn(v, relevantClasses)

  /** Returns true if the rules handle something in values of type `v`, given the case classes where
    * they do.
    */
  private def relevantIn(v: ValueType, relevantClasses: collection.Set[String]): Boolean =
    v match {
      case ValueType.Impl(n) => relevantClasses.contains(n)
      case v if leaf(v, "x", start).isDefined => true
      case ValueType.Interface(n) => implementations(n).exists(relevantClasses.contains)
      case _ => false
    }

  private def relevantField(c: ClassDef, f: Field): Boolean =
    relevant(f.valueType.dealiased) ||
      (f.wrapper == Wrapper.Optional && whenNone(c, f, start).isDefined)

  // --- The methods ---

  private val out = new java.lang.StringBuilder(1 << 14)
  private val names = mutable.LinkedHashMap.empty[Ty, String]
  private val pending = mutable.Queue.empty[Ty]
  private var roots = 0

  private def method(t: Ty): String = names.getOrElseUpdate(
    t, {
      pending.enqueue(t)
      methodName(t)
    },
  )

  private def call(name: String, x: String, env: Env): String =
    params.map((n, _) => env(n)).mkString(s"$name($x, ", ", ", ")")

  /** Returns the code for `x`, a value of type `t`: a statement, or an expression of the result
    * type. Returns None if there is nothing to do.
    */
  private def code(t: Ty, x: String, env: Env): Option[String] = t match {
    case Ty.One(ValueType.Impl(n)) =>
      if (relevantClasses.contains(n)) Some(call(method(t), x, env)) else None
    case Ty.One(v @ ValueType.Interface(_)) =>
      leaf(v, x, env).orElse(Option.when(relevant(v))(call(method(t), x, env)))
    case Ty.One(v) => leaf(v, x, env)
    case Ty.Opt(v) =>
      if (!relevant(v)) None
      else if (isSimple(v)) {
        // An option of a non-class value is handled in place, without a method of its own
        val inner = code(Ty.One(v), s"$x.get", env).get
        Some(if (effect) s"if ($x ne None) $inner" else s"if ($x ne None) $inner else $emptyValue")
      } else Some(call(method(t), x, env))
    case Ty.Many(v) => if (relevant(v)) Some(call(method(t), x, env)) else None
    case Ty.Dict(v) => if (relevant(v)) Some(call(method(t), x, env)) else None
  }

  private def isSimple(v: ValueType): Boolean = v match {
    case ValueType.Impl(_) | ValueType.Interface(_) => false
    case _ => true
  }

  private def emptyValue: String = result match {
    case WalkResult.Combined(_, empty, _, _, _) => empty
    case WalkResult.Effect => "()"
  }

  private def resultType: String = result match {
    case WalkResult.Combined(tpe, _, _, _, _) => tpe
    case WalkResult.Effect => "Unit"
  }

  private def header(name: String, tpe: String): String =
    params.map((n, t) => s"$n: $t")
      .mkString(s"  private def $name(x: $tpe, ", ", ", s"): $resultType =")

  /** Writes a `val` for each parameter whose expression differs from the one in `before`, named
    * after the parameter plus `suffix`. Returns the statements and the env that uses the new names.
    */
  private def bind(env: Env, before: Env, suffix: String, indent: String): (String, Env) = {
    val sb = new java.lang.StringBuilder
    val bound = env.map { (n, e) =>
      if (before.get(n).contains(e)) n -> e
      else {
        val name = n.concat(suffix)
        sb.append(s"${indent}val $name = $e\n")
        n -> name
      }
    }
    (sb.toString, bound)
  }

  /** Returns the statement that runs the code of a part and, for [[WalkResult.Combined]], adds its
    * result at the step to `acc`.
    */
  private def part(partCode: String, step: Step, indent: String): String = result match {
    case WalkResult.Effect => s"$indent$partCode\n"
    case WalkResult.Combined(_, _, isEmpty, plus, at) =>
      s"$indent{\n$indent  val r = $partCode\n" +
        s"$indent  if (!${isEmpty("r")}) acc = ${plus("acc", at("r", step))}\n$indent}\n"
  }

  private def stepEnv(step: Step, env: Env): Env = if (tracksSteps) enterStep(step, env) else env

  private def body(t: Ty): String = {
    val out = new java.lang.StringBuilder
    t match {
      case Ty.One(ValueType.Impl(n)) => out.append(classBody(model.classByImpl(n), Set.empty))
      case Ty.One(ValueType.Interface(n)) =>
        out.append("    x match {\n")
        implementations(n).filter(relevantClasses.contains).foreach { impl =>
          val inner = code(Ty.One(ValueType.Impl(impl)), "e", start).get
          out.append(s"      case e: $impl => $inner\n")
        }
        out.append(s"      case _ => $emptyValue\n    }\n")
      case Ty.Opt(v) =>
        val inner = code(Ty.One(v), "x.get", start).get
        out.append(s"    if (x ne None) $inner${if (effect) "" else s" else $emptyValue"}\n")
      case Ty.Many(v) =>
        val ind = if (effect) "    " else "      "
        val (binds, env) = bind(stepEnv(Step.Index("i"), start), start, "1", ind + "  ")
        val inner = code(Ty.One(v), "e", env).get
        if (effect) out.append("  {\n")
        else out.append(s"    if (x.isEmpty) $emptyValue\n    else {\n")
        if (!effect) out.append(s"${ind}var acc = $emptyValue\n")
        out.append(s"${ind}val it = x.iterator\n")
        if (tracksSteps) out.append(s"${ind}var i = 0\n")
        out.append(s"${ind}while (it.hasNext) {\n$ind  val e = it.next()\n")
        out.append(binds)
        out.append(part(inner, Step.Index("i"), ind + "  "))
        if (tracksSteps) out.append(s"$ind  i += 1\n")
        out.append(s"$ind}\n")
        if (effect) out.append("  }\n")
        else out.append(s"${ind}acc\n    }\n")
      case Ty.Dict(v) =>
        val ind = if (effect) "    " else "      "
        val (binds, env) = bind(stepEnv(Step.Key("k"), start), start, "1", ind + "  ")
        val inner = code(Ty.One(v), "e", env).get
        if (!effect) out.append(s"    if (x.isEmpty) $emptyValue\n    else {\n")
        if (!effect) out.append(s"${ind}var acc = $emptyValue\n")
        out.append(s"${ind}x.foreachEntry { (k, e) =>\n")
        out.append(binds)
        out.append(part(inner, Step.Key("k"), ind + "  "))
        out.append(s"$ind}\n")
        if (!effect) out.append(s"${ind}acc\n    }\n")
      case Ty.One(_) => throw IllegalStateException(s"No method for ${t.scalaType}")
    }
    out.toString
  }

  /** Returns the body that walks the fields of `x`, a `c`, except those with the YAML keys in
    * `skipped`.
    */
  private def classBody(c: ClassDef, skipped: Set[String]): String = {
    val sb = new java.lang.StringBuilder
    sb.append("  {\n")
    val (binds, env) = bind(enterClass(c, "x", start), start, "1", "    ")
    sb.append(binds)
    val own = visit(c, "x", start)
    if (effect) own.foreach(code => sb.append(s"    $code\n"))
    else sb.append(s"    var acc = ${own.getOrElse(emptyValue)}\n")
    fields(c).filter(f => !skipped.contains(f.key) && relevantField(c, f)).foreach { f =>
      val x = s"x.${f.scalaName}"
      val step = Step.Field(f.key)
      val fieldEnv = stepEnv(step, enterField(c, f, env))
      val t = Ty.of(f.valueType, f.wrapper)
      val fieldCode = (t, whenNone(c, f, fieldEnv)) match {
        case (Ty.Opt(v), Some(none)) =>
          val some = code(Ty.One(v), s"$x.get", fieldEnv)
          s"if ($x ne None) ${some.getOrElse(emptyValue)} else $none"
        case _ => code(t, x, fieldEnv).get
      }
      condition(c, f, env).foreach(cond => sb.append(s"    if ($cond)\n"))
      sb.append(part(fieldCode, step, "    "))
    }
    if (!effect) sb.append("    acc\n")
    sb.append("  }\n")
    sb.toString
  }

  /** Returns the name of the method that walks a `c`, leaving out the fields with the YAML keys in
    * `skipped`, or None if no field is left to walk. Each call with a non-empty `skipped` writes a
    * new method.
    */
  def root(c: ClassDef, skipped: Set[String] = Set.empty): Option[String] = {
    val impl = c.implName.getOrElse(
      throw IllegalArgumentException(s"Can't walk ${c.name}: it is abstract and has no case class"),
    )
    skipped.find(k => !c.fields.exists(_.key == k)).foreach { k =>
      throw IllegalArgumentException(s"Can't skip '$k': ${c.name} has no field with that YAML key")
    }
    if (skipped.isEmpty)
      Option.when(relevantClasses.contains(impl))(method(Ty.One(ValueType.Impl(impl))))
    else if (!fields(c).exists(f => !skipped.contains(f.key) && relevantField(c, f))) None
    else {
      roots += 1
      val name = s"${prefix}_root$roots"
      out.append(header(name, impl)).append('\n').append(classBody(c, skipped)).append('\n')
      Some(name)
    }
  }

  /** Returns the code of all methods. Call it after [[root]] for every root. */
  def methods(): String = {
    drain().foreach(m =>
      out.append(header(m.name, m.tpe.scalaType)).append('\n').append(m.body).append('\n'),
    )
    out.toString
  }

  /** Returns a method for each case class the walk goes into, and the methods that these call. */
  private[scaladerive] def allMethods(): Seq[WalkMethod] = {
    model.classes.flatMap(_.implName).filter(relevantClasses.contains)
      .foreach(n => method(Ty.One(ValueType.Impl(n))))
    drain()
  }

  private def drain(): Seq[WalkMethod] = {
    val done = mutable.ArrayBuffer.empty[WalkMethod]
    while (pending.nonEmpty) {
      val t = pending.dequeue()
      done += WalkMethod(names(t), t, body(t))
    }
    done.toSeq
  }
}
