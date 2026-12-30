package org.virtuslab.yaml

import scala.annotation.switch

/** Tells which strings scala-yaml writes in double quotes. The patterns it uses are
  * `private[yaml]`, so this lives in scala-yaml's own package.
  */
object PlainScalar {

  /** Whether `s` would read back as something other than the same string if written plain. The same
    * check as scala-yaml's `PresenterImpl.requiresDoubleQuoting`, and also true for `<<` and `=`,
    * which PyYAML reads as a merge key and a value key.
    */
  def needsQuotes(s: String): Boolean = {
    val len = s.length
    if (len == 0 || s == "<<" || s == "=") return true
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

  /** Whether `c` must be escaped in a double-quoted string. Besides control characters, these are
    * U+2028 and U+2029, which PyYAML reads as line breaks, and the byte order mark U+FEFF.
    */
  def isNonPrintable(c: Char): Boolean =
    c <= '\u001F' || // C0 control block
      c == '\u007F' ||
      c >= '\u0080' && c <= '\u009F' || // C1 control block
      c == '\u2028' || c == '\u2029' || c == '\uFEFF' ||
      c == '￾' || c == '￿'

  /** Whether YAML 1.1, which PyYAML reads, takes `s` written plain as other than a string, such as
    * `yes` for `true` or `1_000` for `1000`. As a key, it could then be the same key as another
    * one.
    */
  def isYaml11NonString(s: String): Boolean = yaml11NonString.pattern.matcher(s).matches

  /** The implicit types of PyYAML: bool, float, int, merge, null, timestamp and value. */
  private val yaml11NonString = Seq(
    "yes|Yes|YES|no|No|NO|true|True|TRUE|false|False|FALSE|on|On|ON|off|Off|OFF",
    "[-+]?(?:[0-9][0-9_]*)\\.[0-9_]*(?:[eE][-+][0-9]+)?|\\.[0-9][0-9_]*(?:[eE][-+][0-9]+)?" +
      "|[-+]?[0-9][0-9_]*(?::[0-5]?[0-9])+\\.[0-9_]*|[-+]?\\.(?:inf|Inf|INF)|\\.(?:nan|NaN|NAN)",
    "[-+]?0b[0-1_]+|[-+]?0[0-7_]+|[-+]?(?:0|[1-9][0-9_]*)|[-+]?0x[0-9a-fA-F_]+" +
      "|[-+]?[1-9][0-9_]*(?::[0-5]?[0-9])+",
    "<<",
    "~|null|Null|NULL|",
    "[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]" +
      "|[0-9][0-9][0-9][0-9]-[0-9][0-9]?-[0-9][0-9]?(?:[Tt]|[ \\t]+)[0-9][0-9]?:[0-9][0-9]:[0-9][0-9]" +
      "(?:\\.[0-9]*)?(?:[ \\t]*(?:Z|[-+][0-9][0-9]?(?::[0-9][0-9])?))?",
    "=",
  ).mkString("(?:", "|", ")").r

  /** Whether `s`, written plain, reads back as a value with `tag`, such as `12` for `!!int`. */
  def readsAs(s: String, tag: Tag): Boolean = Tag.resolveTag(s) == tag
}
