package eu.neverblink.linkml.generator.scaladerive

/** A Scala string literal of `s`. */
private[scaladerive] def scalaLiteral(s: String): String = {
  val sb = new java.lang.StringBuilder(s.length + 2).append('"')
  s.foreach {
    case '"' => sb.append("\\\"")
    case '\\' => sb.append("\\\\")
    case '\n' => sb.append("\\n")
    case '\r' => sb.append("\\r")
    case '\t' => sb.append("\\t")
    case c if c < ' ' => sb.append(f"\\u${c.toInt}%04x")
    case c => sb.append(c)
  }
  sb.append('"').toString
}
