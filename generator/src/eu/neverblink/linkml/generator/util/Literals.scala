package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.LinkmlAny
import eu.neverblink.linkml.runtime.StringUtils.hexDigit

import scala.util.control.NonFatal

/** Literals in the generated code, for the generators of languages with C-like literals. */
object Literals {

  /** A double-quoted string literal. `"`, `\` and line breaks get a backslash, and each code point
    * that `unicodeEscape` accepts is written as `\uXXXX`, one per UTF-16 unit.
    */
  def string(value: String, unicodeEscape: Int => Boolean): String = {
    val sb = java.lang.StringBuilder(value.length + 2)
    sb.append('"')
    var i = 0
    while (i < value.length) {
      val cp = value.codePointAt(i)
      cp match {
        case '"' => sb.append("\\\"")
        case '\\' => sb.append("\\\\")
        case '\n' => sb.append("\\n")
        case '\r' => sb.append("\\r")
        case '\t' => sb.append("\\t")
        case _ if unicodeEscape(cp) =>
          Character.toChars(cp).foreach { c =>
            sb.append('\\').append('u').append(hexDigit(c >> 12)).append(hexDigit(c >> 8))
              .append(hexDigit(c >> 4)).append(hexDigit(c))
          }
        case _ => sb.appendCodePoint(cp)
      }
      i += Character.charCount(cp)
    }
    sb.append('"').toString
  }

  /** A bound as a decimal number, or None if it is not a number or its digits without an exponent
    * would be more than [[MaxDigits]], like those of `1e999999999`.
    */
  def decimal(value: Option[LinkmlAny]): Option[String] =
    try
      value.flatMapFast { v =>
        val d = BigDecimal(v.value.trim).bigDecimal
        if (math.max(d.precision.toLong - d.scale, d.scale.toLong) > MaxDigits) None
        else new Some(d.toPlainString)
      }
    catch {
      case ex if NonFatal(ex) => None
    }

  /** The most digits [[decimal]] writes out. */
  final val MaxDigits = 1000
}
