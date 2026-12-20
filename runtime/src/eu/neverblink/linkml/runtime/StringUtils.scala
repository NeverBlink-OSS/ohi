package eu.neverblink.linkml.runtime

/** String helpers that go over the chars with `charAt` loops instead of the Scala collection
  * methods, which box every `Char`.
  */
object StringUtils {

  /** Split `text` into lines with trailing whitespace removed, breaking at `\n`, `\r` and `\r\n`
    * like `linesIterator` does.
    */
  def splitLines(text: String): Seq[String] = {
    val lines = Vector.newBuilder[String]
    val len = text.length
    var start = 0
    var i = 0
    while (i < len) {
      val c = text.charAt(i)
      i += 1
      if (c == '\n' || c == '\r') {
        lines.addOne(text.substring(start, i - 1).stripTrailing)
        if (c == '\r' && i < len && text.charAt(i) == '\n') i += 1
        start = i
      }
    }
    if (start < len) lines.addOne(text.substring(start).stripTrailing)
    lines.result()
  }

  /** Lowercase hex digit of the lowest 4 bits of `x`, as in `%04x`. */
  def hexDigit(x: Int): Char = "0123456789abcdef".charAt(x & 0xf)

  /** Replaces each lone surrogate in `text` with U+FFFD, because JSON writers reject them. A YAML
    * escape like `\uD800` gives one. Returns `null` for `null`.
    */
  def wellFormed(text: String): String = {
    var sb: java.lang.StringBuilder = null
    var i = 0
    while ((text ne null) && i < text.length) {
      val cp = text.codePointAt(i)
      if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) {
        if (sb eq null) sb = java.lang.StringBuilder(text.length).append(text, 0, i)
        sb.append('\uFFFD')
      } else if (sb ne null) sb.appendCodePoint(cp)
      i += Character.charCount(cp)
    }
    if (sb eq null) text else sb.toString
  }
}
