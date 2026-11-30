package eu.neverblink.linkml.generator.rust

import scala.collection.mutable

/** Removes the `#[cfg(...)]` and `#[cfg_attr(...)]` attributes from generated Rust code when the
  * generator already knows whether their features are on or off:
  *   - `#[cfg(...)]` with a true condition is removed, and its item stays. With a false condition,
  *     the attribute and its item are both removed.
  *   - `#[cfg_attr(..., attribute)]` with a true condition becomes `#[attribute]`. With a false
  *     condition, it is removed.
  *   - A condition that depends on a feature whose state isn't known stays as it is.
  *
  * The generator writes the code as for a crate with Cargo features, mostly without the items of
  * the features that are off. This turns it into code without them: the single `.rs` file, or a
  * crate in which some options are off.
  */
private[rust] object CfgResolver {

  /** Resolves the conditions in [[code]]. [[features]] says which features are on or off. Only the
    * first [[upTo]] characters are read, as the rest must be the output of an earlier call.
    */
  def resolve(code: String, features: Map[String, Boolean], upTo: Int = Int.MaxValue): String = {
    val (resolved, removed) = resolveItems(code, features, upTo)
    if removed then collapseBlankLines(resolved) else resolved
  }

  /** [[resolve]] without collapsing the blank lines that removed items leave, and whether it
    * removed any.
    */
  def resolveItems(
      code: String,
      features: Map[String, Boolean],
      upTo: Int = Int.MaxValue,
  ): (String, Boolean) = {
    val end = upTo min code.length
    val first = code.indexOf("#[cfg")
    // A condition on features that aren't in `features` stays as it is
    if first < 0 || first >= end || !features.keys.exists(f => code.contains(s"\"$f\"")) then
      (code, false)
    else Resolver(code, features).run(end)
  }

  /** [[code]] with the runs of blank lines that removed items leave collapsed into one. */
  def collapseBlankLines(code: String): String = {
    // Not a regex, as that is several times slower on a large crate
    var run = code.indexOf("\n\n\n")
    if run < 0 then code
    else {
      val out = java.lang.StringBuilder(code.length)
      var from = 0
      while run >= 0 do {
        var end = run + 3
        while end < code.length && code.charAt(end) == '\n' do end += 1
        out.append(code, from, run + 2)
        from = end
        run = code.indexOf("\n\n\n", end)
      }
      out.append(code, from, code.length)
      out.toString
    }
  }

  private final class Resolver(code: String, features: Map[String, Boolean]) {
    private val out = java.lang.StringBuilder(code.length)
    // The open brackets around the current position
    private val brackets = java.lang.StringBuilder()
    private var removed = false
    private val conditions = mutable.HashMap.empty[String, (Option[Boolean], String)]

    def run(end: Int): (String, Boolean) = {
      // The code from `from` to `i` is copied to `out` as it is
      var from = 0
      var i = 0
      while i < end do {
        val skipped = skipLiteral(i)
        if skipped > i then i = skipped
        else
          code.charAt(i) match {
            case '#' if code.startsWith("#[cfg(", i) || code.startsWith("#[cfg_attr(", i) =>
              out.append(code, from, i)
              i = attribute(i)
              from = i
            case c =>
              if c == '(' || c == '[' || c == '{' then brackets.append(c)
              else if (c == ')' || c == ']' || c == '}') && !brackets.isEmpty then
                brackets.setLength(brackets.length - 1)
              i += 1
          }
      }
      out.append(code, from, code.length)
      (out.toString, removed)
    }

    /** Processes the attribute at [[start]], and returns the position to go on from. */
    private def attribute(start: Int): Int = {
      val end = closing(start + 1) // the `]`
      val content = code.substring(start + 2, end)
      val name = content.substring(0, content.indexOf('('))
      val inner = content.substring(name.length + 1, content.length - 1)
      val (condition, rest) = conditions.getOrElseUpdate(inner, Condition.parse(inner, features))
      name match {
        case "cfg" =>
          condition match {
            case None =>
              out.append(code, start, end + 1)
              end + 1
            case Some(true) =>
              removed = true
              dropLine(end + 1)
            case Some(false) =>
              removed = true
              dropLine(itemEnd(skipSpace(end + 1)))
          }
        case _ =>
          condition match {
            case None =>
              out.append(code, start, end + 1)
              end + 1
            case Some(true) =>
              val indentation = lineIndentation
              out.append(splitTopLevel(rest).map(a => s"#[${a.trim}]").mkString("\n" + indentation))
              end + 1
            case Some(false) =>
              removed = true
              dropLine(end + 1)
          }
      }
    }

    /** Skips the code up to [[to]]. If that leaves the line empty, the whole line goes, with its
      * indentation. Returns the position to go on from.
      */
    private def dropLine(to: Int): Int = {
      val afterSpaces = skipSpaces(to)
      val lineStart = out.lastIndexOf("\n") + 1
      var startsLine = true
      for k <- lineStart until out.length do
        if out.charAt(k) != ' ' && out.charAt(k) != '\t' then startsLine = false
      if afterSpaces < code.length && code(afterSpaces) == '\n' && startsLine then {
        out.setLength(lineStart)
        afterSpaces + 1
      } else if startsLine then afterSpaces
      else to
    }

    private def lineIndentation: String = out.substring(out.lastIndexOf("\n") + 1)

    /** The end of the item that starts at [[start]]. An item ends after its `;` or its `{...}`
      * block. Inside parentheses, such as the fields of a tuple struct, it ends after its `,` or
      * just before the closing parenthesis.
      */
    private def itemEnd(start: Int): Int = {
      val inParentheses = !brackets.isEmpty && brackets.charAt(brackets.length - 1) == '('
      var depth = 0
      var i = start
      while i < code.length do {
        val skipped = skipLiteral(i)
        if skipped > i then i = skipped
        else {
          code(i) match {
            case '(' | '[' | '{' => depth += 1
            case ')' | ']' | '}' if depth == 0 => return i
            case c @ (')' | ']' | '}') =>
              depth -= 1
              if c == '}' && depth == 0 && !inParentheses then {
                val next = skipSpace(i + 1)
                return if next < code.length && code(next) == ';' then next + 1 else i + 1
              }
            case ';' if depth == 0 => return i + 1
            case ',' if depth == 0 && inParentheses => return i + 1
            case _ =>
          }
          i += 1
        }
      }
      i
    }

    /** The position of the bracket that closes the one at [[open]]. */
    private def closing(open: Int): Int = {
      var depth = 0
      var i = open
      while i < code.length do {
        val skipped = skipLiteral(i)
        if skipped > i then i = skipped
        else {
          code(i) match {
            case '(' | '[' | '{' => depth += 1
            case ')' | ']' | '}' =>
              depth -= 1
              if depth == 0 then return i
            case _ =>
          }
          i += 1
        }
      }
      throw new IllegalStateException(s"Unclosed bracket in generated Rust at $open")
    }

    private def skipSpace(from: Int): Int = {
      var i = from
      while i < code.length && code(i).isWhitespace do i += 1
      i
    }

    private def skipSpaces(from: Int): Int = {
      var i = from
      while i < code.length && (code(i) == ' ' || code(i) == '\t') do i += 1
      i
    }

    /** The position after the string, character literal or comment that starts at [[i]], or [[i]]
      * if none starts there. A `'` that starts a lifetime, such as `'a`, isn't a character literal.
      */
    private def skipLiteral(i: Int): Int =
      code(i) match {
        case '"' =>
          var j = i + 1
          while j < code.length && code(j) != '"' do j += (if code(j) == '\\' then 2 else 1)
          j + 1
        case '\'' if i + 1 < code.length && code(i + 1) == '\\' =>
          code.indexOf('\'', i + 2) + 1
        case '\'' if i + 2 < code.length && code(i + 2) == '\'' => i + 3
        case '/' if code.startsWith("//", i) =>
          val end = code.indexOf('\n', i)
          if end < 0 then code.length else end
        case '/' if code.startsWith("/*", i) => code.indexOf("*/", i + 2) + 2
        case _ => i
      }
  }

  /** Splits [[text]] at its commas outside brackets and strings. */
  private def splitTopLevel(text: String): Seq[String] = {
    val parts = Seq.newBuilder[String]
    var depth = 0
    var inString = false
    var from = 0
    var i = 0
    while i < text.length do {
      val c = text(i)
      if inString then {
        if c == '\\' then i += 1
        else if c == '"' then inString = false
      } else
        c match {
          case '"' => inString = true
          case '(' | '[' | '{' => depth += 1
          case ')' | ']' | '}' => depth -= 1
          case ',' if depth == 0 =>
            parts += text.substring(from, i)
            from = i + 1
          case _ =>
        }
      i += 1
    }
    parts += text.substring(from)
    parts.result().filter(_.trim.nonEmpty)
  }

  /** A `cfg` condition: `feature = "x"`, `all(...)`, `any(...)` or `not(...)`. */
  private object Condition {

    /** Parses the condition at the start of [[text]]. Returns its value, or `None` if it depends on
      * an unknown feature, and the text after the comma that follows the condition.
      */
    def parse(text: String, features: Map[String, Boolean]): (Option[Boolean], String) = {
      val parts = splitTopLevel(text)
      (evaluate(parts.head.trim, features), parts.tail.mkString(","))
    }

    private def evaluate(condition: String, features: Map[String, Boolean]): Option[Boolean] = {
      def arguments(prefix: String) =
        splitTopLevel(condition.stripPrefix(prefix).stripSuffix(")")).map(c =>
          evaluate(c.trim, features),
        )
      if condition.startsWith("feature") then
        features.get(condition.dropWhile(_ != '"').stripPrefix("\"").takeWhile(_ != '"'))
      else if condition.startsWith("not(") then arguments("not(").head.map(!_)
      else if condition.startsWith("all(") then {
        val values = arguments("all(")
        if values.contains(Some(false)) then Some(false)
        else if values.forall(_.contains(true)) then Some(true)
        else None
      } else if condition.startsWith("any(") then {
        val values = arguments("any(")
        if values.contains(Some(true)) then Some(true)
        else if values.forall(_.contains(false)) then Some(false)
        else None
      } else None
    }
  }
}
