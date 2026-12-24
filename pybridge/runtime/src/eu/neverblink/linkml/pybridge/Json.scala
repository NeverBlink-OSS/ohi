package eu.neverblink.linkml.pybridge

import scala.collection.immutable.VectorMap

/** A small JSON reader and writer, for the values that cross the bridge as JSON text: unions of
  * types and language strings. Objects become a `VectorMap[String, Any]`, arrays a `Vector[Any]`,
  * integers a `Long`, other numbers a `BigDecimal`, and `null` a `null`.
  */
private[pybridge] object Json {

  def parse(text: String): Any = {
    val reader = Reader(text)
    reader.skipSpace()
    val value = reader.value()
    reader.skipSpace()
    if reader.i != text.length then reader.fail("text after the value")
    value
  }

  def write(value: Any): String = {
    val sb = java.lang.StringBuilder()
    write(value, sb)
    sb.toString
  }

  private def write(value: Any, sb: java.lang.StringBuilder): Unit = value match {
    case null => sb.append("null")
    case s: String => quote(s, sb)
    case b: Boolean => sb.append(b)
    case i: Int => sb.append(i)
    case l: Long => sb.append(l)
    case f: Float => number(f.toDouble, f.toString, sb)
    case d: Double => number(d, d.toString, sb)
    case d: BigDecimal => sb.append(d.toString)
    case m: Map[?, ?] =>
      sb.append('{')
      var first = true
      for (k, v) <- m do {
        if !first then sb.append(',')
        first = false
        quote(k.toString, sb)
        sb.append(':')
        write(v, sb)
      }
      sb.append('}')
    case xs: Iterable[?] =>
      sb.append('[')
      var first = true
      for v <- xs do {
        if !first then sb.append(',')
        first = false
        write(v, sb)
      }
      sb.append(']')
    case other => throw new IllegalArgumentException(s"Cannot write $other as JSON")
  }

  private def number(d: Double, text: String, sb: java.lang.StringBuilder): Unit =
    if d.isNaN || d.isInfinite then
      throw new IllegalArgumentException(s"$text is not a JSON number")
    else sb.append(text)

  private def quote(s: String, sb: java.lang.StringBuilder): Unit = {
    sb.append('"')
    var i = 0
    while i < s.length do {
      val c = s.charAt(i)
      c match {
        case '"' => sb.append("\\\"")
        case '\\' => sb.append("\\\\")
        case '\n' => sb.append("\\n")
        case '\r' => sb.append("\\r")
        case '\t' => sb.append("\\t")
        case _ if c < ' ' => sb.append(f"\\u${c.toInt}%04x")
        case _ => sb.append(c)
      }
      i += 1
    }
    sb.append('"')
  }

  private final class Reader(text: String) {
    var i = 0

    def fail(what: String): Nothing =
      throw new IllegalArgumentException(s"Invalid JSON at $i: $what, in ${text.take(100)}")

    def skipSpace(): Unit =
      while i < text.length && " \t\r\n".indexOf(text.charAt(i)) >= 0 do i += 1

    private def expect(word: String): Unit =
      if text.startsWith(word, i) then i += word.length else fail(s"expected $word")

    /** The current nesting depth of arrays and objects. The reader recurses, so the depth is
      * limited to [[Bridge.MaxDepth]].
      */
    private var depth = 0

    private def nested[T](read: => T): T = {
      depth += 1
      if depth > Bridge.MaxDepth then fail(s"nested deeper than ${Bridge.MaxDepth} levels")
      val value = read
      depth -= 1
      value
    }

    def value(): Any = {
      if i >= text.length then fail("expected a value")
      text.charAt(i) match {
        case '"' => string()
        case '{' => nested(obj())
        case '[' => nested(array())
        case 't' => expect("true"); true
        case 'f' => expect("false"); false
        case 'n' => expect("null"); null
        case _ => number()
      }
    }

    private def obj(): VectorMap[String, Any] = {
      i += 1
      val b = VectorMap.newBuilder[String, Any]
      skipSpace()
      if i < text.length && text.charAt(i) == '}' then i += 1
      else {
        var more = true
        while more do {
          skipSpace()
          if i >= text.length || text.charAt(i) != '"' then fail("expected a key")
          val k = string()
          skipSpace()
          expect(":")
          skipSpace()
          b += k -> value()
          skipSpace()
          if i < text.length && text.charAt(i) == ',' then i += 1
          else { expect("}"); more = false }
        }
      }
      b.result()
    }

    private def array(): Vector[Any] = {
      i += 1
      val b = Vector.newBuilder[Any]
      skipSpace()
      if i < text.length && text.charAt(i) == ']' then i += 1
      else {
        var more = true
        while more do {
          skipSpace()
          b += value()
          skipSpace()
          if i < text.length && text.charAt(i) == ',' then i += 1
          else { expect("]"); more = false }
        }
      }
      b.result()
    }

    private def string(): String = {
      i += 1
      val sb = java.lang.StringBuilder()
      while {
        if i >= text.length then fail("unterminated string")
        val c = text.charAt(i)
        i += 1
        if c == '"' then false
        else {
          if c != '\\' then sb.append(c)
          else {
            if i >= text.length then fail("unterminated string")
            val e = text.charAt(i)
            i += 1
            e match {
              case '"' | '\\' | '/' => sb.append(e)
              case 'b' => sb.append('\b')
              case 'f' => sb.append('\f')
              case 'n' => sb.append('\n')
              case 'r' => sb.append('\r')
              case 't' => sb.append('\t')
              case 'u' =>
                if i + 4 > text.length then fail("short \\u escape")
                val hex = text.substring(i, i + 4)
                if !hex.forall(c => "0123456789abcdefABCDEF".indexOf(c) >= 0) then
                  fail(s"bad escape \\u$hex")
                sb.append(Integer.parseInt(hex, 16).toChar)
                i += 4
              case _ => fail(s"bad escape \\$e")
            }
          }
          true
        }
      } do ()
      sb.toString
    }

    private def number(): Any = {
      val start = i
      while i < text.length && "+-0123456789.eE".indexOf(text.charAt(i)) >= 0 do i += 1
      val s = text.substring(start, i)
      if s.isEmpty then fail("expected a value")
      try
        if s.forall(c => c.isDigit || c == '-') then s.toLongOption.getOrElse(BigDecimal(s))
        else BigDecimal(s)
      catch { case _: NumberFormatException => fail(s"bad number $s") }
    }
  }
}
