package org.virtuslab.yaml

import scala.annotation.switch

/** Tells which strings scala-yaml writes in double quotes. The patterns it uses are
  * `private[yaml]`, so this lives in scala-yaml's own package.
  */
object PlainScalar {

  /** Whether `s` would read back as something other than the same string if written plain. The same
    * check as scala-yaml's `PresenterImpl.requiresDoubleQuoting`.
    */
  def needsQuotes(s: String): Boolean = {
    val len = s.length
    if (len == 0) return true
    var c = s.charAt(0)
    val cLast = s.charAt(len - 1)
    if (cLast == ':' || Character.isWhitespace(cLast)) return true
    (c: @switch) match {
      case 'n' | 'N' | '~' =>
        if (Tag.nullPattern.pattern.matcher(s).matches) return true
      case 'f' | 'F' =>
        if (Tag.falsePattern.pattern.matcher(s).matches) return true
      case 't' | 'T' =>
        if (Tag.truePattern.pattern.matcher(s).matches) return true
      case '-' =>
        if (
          len == 1 || Character.isWhitespace(s.charAt(1)) ||
          Tag.int10Pattern.pattern.matcher(s).matches ||
          Tag.floatPattern.pattern.matcher(s).matches ||
          Tag.minusInfinity.pattern.matcher(s).matches
        ) return true
      case '+' =>
        if (
          Tag.int10Pattern.pattern.matcher(s).matches ||
          Tag.floatPattern.pattern.matcher(s).matches ||
          Tag.plusInfinity.pattern.matcher(s).matches
        ) return true
      case '0' =>
        if (
          Tag.int8Pattern.pattern.matcher(s).matches ||
          Tag.int16Pattern.pattern.matcher(s).matches ||
          Tag.int10Pattern.pattern.matcher(s).matches ||
          Tag.floatPattern.pattern.matcher(s).matches
        ) return true
      case '1' | '2' | '3' | '4' | '5' | '6' | '7' | '8' | '9' =>
        if (
          Tag.int10Pattern.pattern.matcher(s).matches ||
          Tag.floatPattern.pattern.matcher(s).matches
        ) return true
      case '.' =>
        if (
          Tag.floatPattern.pattern.matcher(s).matches ||
          Tag.nan.pattern.matcher(s).matches ||
          Tag.plusInfinity.pattern.matcher(s).matches
        ) return true
      case '?' | ':' =>
        if (len == 1 || Character.isWhitespace(s.charAt(1))) return true
      case ',' | '[' | ']' | '{' | '}' | '#' | '&' | '*' | '!' | '|' | '>' | '\'' | '"' | '%' |
          '@' | '`' =>
        return true
      case _ =>
        if (isNonPrintable(c) || Character.isWhitespace(c)) return true
    }
    var prev = c
    var i = 1
    while (i < len) {
      c = s.charAt(i)
      i += 1
      if (isNonPrintable(c) || prev == ':' && c == ' ' || prev == ' ' && c == '#') return true
      prev = c
    }
    false
  }

  def isNonPrintable(c: Char): Boolean =
    c <= '\u001F' || // C0 control block
      c == '\u007F' ||
      c >= '\u0080' && c <= '\u009F' || // C1 control block
      c == '￾' || c == '￿'
}
