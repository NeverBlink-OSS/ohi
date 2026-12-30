package eu.neverblink.linkml.generator.util

import Printable.PrintableOrSimple

import java.lang

/** Base trait for classes that have a code-gen representation, to be used with the [[indent]]
  * interpolator
  */
trait Printable:
  def print: String

object Printable {

  /** Printable */
  type PrintableOrSimple = Printable | String | AnyVal
  extension (lp: PrintableOrSimple)
    def print: String = lp match {
      case p: Printable => p.print
      case s: String => s
      case _: Unit => ""
      case anyVal: AnyVal => anyVal.toString
    }
}

extension (sc: StringContext)
  /** String interpolator allowing automatic indentations that cooperate with `stripMargin`.
    *
    * @see
    *   [[scala.collection.immutable.StringOps.stripMargin]]
    *
    * @note
    *   This interpolator does not allow complex objects by default, but allows [[Printable]]
    *   objects. This allows defining intermediate models for chunks of code.
    */
  def indent(args: PrintableOrSimple*): String = {
    val sb = lang.StringBuilder()
    sc.parts.lazyZip(indentedValues(sc, args)).foreach { (part, value) =>
      sb.append(part.translateEscapes()).append(value)
    }
    sb.append(sc.parts.last.translateEscapes())
    sb.toString
  }

  /** [[indent]] with `stripMargin`, except that only the margins of the literal text are stripped,
    * as [[margin]] does.
    */
  def indentMargin(args: PrintableOrSimple*): String =
    stripMargins(sc.parts.map(_.translateEscapes()), indentedValues(sc, args))

/** The values of [[indent]]: each one stripped, and indented to the column it starts at if only
  * spaces, or spaces and a margin, come before it on its line.
  */
private[util] def indentedValues(sc: StringContext, args: Seq[PrintableOrSimple]): Seq[String] = {
  var first = true
  sc.parts.lazyZip(args).map { (part, arg) =>
    var i = part.length - 1
    while i >= 0 && part(i) == ' ' do i -= 1
    val value =
      if first && i == -1 then arg.print.indent(part.length).strip()
      else if i != -1 && part(i) == '|' then arg.print.indent(part.length - i - 1).strip()
      else arg.print.strip()
    first = false
    value
  }
}
