package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaModel
import eu.neverblink.linkml.generator.scala.ScalaModel.*

import scala.collection.mutable

/** Rules for a [[Rewrite]]: the code that rewrites one value of a class after its fields have been
  * rewritten.
  *
  * A rewrite maps a value of the model's classes to a new value of the same type, bottom-up, like a
  * `map` over a syntax tree. [[InferDerivation]] uses one to fill in the slots that have an
  * `equals_expression`.
  */
trait RewriteRules {

  /** Prefix of the generated method names, such as `i` in `i_CSlotDefinition`. */
  def prefix: String

  /** Returns the code that computes the new value of `x`, or None if the rules never change a value
    * of `c`. `x` is an expression of the case class of `c` whose fields have already been
    * rewritten.
    */
  def rewriteClass(c: ClassDef, x: String): Option[String]
}

/** Writes the methods of a rewrite that follows [[RewriteRules]]: one method for each type of value
  * that may change, written the first time it is needed.
  *
  * A value that doesn't change is returned as it is, not copied. The rewrite only visits fields
  * that can hold, at any depth, a value that the rules change, and copies a value only if at least
  * one of those fields changed. A field whose type is an abstract class is rewritten by matching on
  * the case class of its value.
  */
final class Rewrite(model: ScalaModel, rules: RewriteRules) {
  import rules.*

  /** For each class, the case classes that implement it, including its own. */
  private val implementations: Map[String, Seq[String]] =
    model.classes.map { c =>
      c.name -> model.classes.filter(d => d.name == c.name || d.ancestors.contains(c.name))
        .flatMap(_.implName)
    }.toMap

  /** The case classes that may change: those the rules change, and those with a field that can hold
    * one of them, at any depth.
    */
  private val changing: Set[String] = {
    val found = mutable.HashSet.empty[String]
    model.classes.foreach { c =>
      c.implName.foreach(n => if rewriteClass(c, "x").isDefined then found.add(n))
    }
    var changed = true
    while (changed) {
      changed = false
      model.classes.foreach { c =>
        c.implName.foreach { n =>
          if (
            !found.contains(n) && c.fields.exists(f => mayChangeIn(f.valueType.dealiased, found))
          ) {
            found.add(n)
            changed = true
          }
        }
      }
    }
    found.toSet
  }

  private def mayChangeIn(v: ValueType, found: collection.Set[String]): Boolean = v match {
    case ValueType.Impl(n) => found.contains(n)
    case ValueType.Interface(n) => implementations.getOrElse(n, Nil).exists(found.contains)
    case _ => false
  }

  /** Returns true if a value of type `v` may change. */
  def mayChange(v: ValueType): Boolean = mayChangeIn(v.dealiased, changing)

  private val out = new java.lang.StringBuilder(1 << 14)
  private val names = mutable.LinkedHashMap.empty[Ty, String]
  private val pending = mutable.Queue.empty[Ty]

  private def method(t: Ty): String = names.getOrElseUpdate(
    t, {
      pending.enqueue(t)
      s"${prefix}_${t.key}"
    },
  )

  /** Returns the name of the method that rewrites a value of type `v`, or None if such a value
    * never changes.
    */
  def methodFor(v: ValueType): Option[String] =
    Option.when(mayChange(v))(method(Ty.One(v.dealiased)))

  private def emit(t: Ty): Unit = {
    val name = names(t)
    val tpe = t.scalaType
    out.append(s"  private def $name(x: $tpe): $tpe =\n")
    t match {
      case Ty.One(ValueType.Impl(n)) => out.append(classBody(model.classByImpl(n)))
      case Ty.One(ValueType.Interface(n)) =>
        out.append("    x match {\n")
        implementations(n).filter(changing.contains).foreach { impl =>
          out.append(s"      case y: $impl => ${method(Ty.One(ValueType.Impl(impl)))}(y)\n")
        }
        out.append("      case _ => x\n    }\n")
      case Ty.Opt(v) =>
        val f = method(Ty.One(v))
        out.append(
          s"    if (x eq None) x\n    else {\n      val a = x.get\n      val b = $f(a)\n" +
            "      if (b eq a) x else new Some(b)\n    }\n",
        )
      case Ty.Many(v) =>
        val f = method(Ty.One(v))
        // Starts a new list at the first element that changes; until then `x` is kept
        out.append(
          s"""    {
             |      var b: scala.collection.immutable.VectorBuilder[${v.scalaType}] = null
             |      var i = 0
             |      val it = x.iterator
             |      while (it.hasNext) {
             |        val a = it.next()
             |        val c = $f(a)
             |        if (b ne null) b.addOne(c)
             |        else if (c ne a) {
             |          b = new scala.collection.immutable.VectorBuilder[${v.scalaType}]
             |          b.addAll(x.iterator.take(i))
             |          b.addOne(c)
             |        }
             |        i += 1
             |      }
             |      if (b eq null) x else b.result()
             |    }
             |""".stripMargin,
        )
      case Ty.Dict(v) =>
        val f = method(Ty.One(v))
        out.append(
          s"""    {
             |      var m = x
             |      x.foreachEntry { (k, a) =>
             |        val c = $f(a)
             |        if (c ne a) m = m.updated(k, c)
             |      }
             |      m
             |    }
             |""".stripMargin,
        )
      case Ty.One(_) =>
        throw IllegalStateException(
          s"Rewrite asked for a method for ${t.scalaType}, whose values never change",
        )
    }
    out.append('\n')
  }

  private def classBody(c: ClassDef): String = {
    val sb = new java.lang.StringBuilder
    sb.append("  {\n")
    val parts = c.fields.filter(f => mayChange(f.valueType)).zipWithIndex.map { (f, i) =>
      (f, s"f_$i", method(Ty.of(f)))
    }
    parts.foreach((f, local, m) => sb.append(s"    val $local = $m(x.${f.scalaName})\n"))
    val inner =
      if (parts.isEmpty) "x"
      else {
        sb.append(
          parts.map((f, local, _) => s"($local eq x.${f.scalaName})")
            .mkString("    val y = if (", " && ", ") x\n"),
        )
        sb.append(
          parts.map((f, local, _) => s"${f.scalaName} = $local")
            .mkString("      else x.copy(", ", ", ")\n"),
        )
        "y"
      }
    sb.append(rewriteClass(c, inner).fold(s"    $inner\n")(code => s"    $code\n"))
    sb.append("  }\n")
    sb.toString
  }

  /** Returns the code of a function that rewrites a value of any class of the model by matching on
    * its case class, or None if no value of the model changes.
    */
  def anyClass(): Option[String] = {
    val impls = model.classes.flatMap(_.implName).filter(changing.contains)
    Option.when(impls.nonEmpty) {
      impls.map(n => s"    case y: $n => ${method(Ty.One(ValueType.Impl(n)))}(y)\n")
        .mkString("{\n", "", "    case y => y\n  }")
    }
  }

  /** Returns the code of the methods asked for so far, and of the methods they call. Call it after
    * [[methodFor]] and [[anyClass]].
    */
  def methods(): String = {
    while (pending.nonEmpty) emit(pending.dequeue())
    out.toString
  }
}
