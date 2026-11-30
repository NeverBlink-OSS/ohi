package eu.neverblink.linkml.generator.util

extension (sc: StringContext)
  /** `s"..."` with `stripMargin`, except that only the margins of the literal text are stripped.
    * The interpolated values aren't scanned again, which matters for large generated code, and a
    * line of a value that starts with `|` keeps it.
    */
  def margin(args: Any*): String =
    stripMargins(sc.parts.map(StringContext.processEscapes), args.map(_.toString))

/** [[parts]] with their margins stripped, with [[values]] between them as they are. */
private[util] def stripMargins(parts: Seq[String], values: Seq[String]): String = {
  val out = java.lang.StringBuilder()
  var lineStart = true
  for k <- parts.indices do {
    val part = parts(k)
    var i = 0
    while i < part.length do {
      if lineStart then {
        var j = i
        while j < part.length && part(j) <= ' ' && part(j) != '\n' do j += 1
        if j < part.length && part(j) == '|' then i = j + 1
      }
      val newline = part.indexOf('\n', i)
      val end = if newline < 0 then part.length else newline + 1
      out.append(part, i, end)
      lineStart = newline >= 0
      i = end
    }
    if k < values.length then {
      val value = values(k)
      out.append(value)
      if value.nonEmpty then lineStart = value.last == '\n'
    }
  }
  out.toString
}
