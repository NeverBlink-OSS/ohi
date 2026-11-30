package eu.neverblink.linkml.generator.rust

/** Removes the `#[cfg(...)]` and `#[cfg_attr(...)]` attributes from generated Rust code when the
  * generator already knows whether their features are on or off:
  *   - `#[cfg(...)]` with a true condition is removed, and its item stays. With a false condition,
  *     the attribute and its item are both removed.
  *   - `#[cfg_attr(..., attribute)]` with a true condition becomes `#[attribute]`. With a false
  *     condition, it is removed.
  *   - A condition that depends on a feature whose state isn't known stays as it is.
  *
  * The generator writes the code as for a crate with Cargo features. This turns it into code
  * without them: the single `.rs` file, or a crate in which some options are off.
  */
private[rust] object CfgResolver {

  /** Resolves the conditions in [[code]]. [[features]] says which features are on or off. */
  def resolve(code: String, features: Map[String, Boolean]): String =
    if features.isEmpty then code else Resolver(code, features).run()

  private final class Resolver(code: String, features: Map[String, Boolean]) {
    private val out = StringBuilder()
    // The open brackets around the current position
    private val brackets = scala.collection.mutable.Stack.empty[Char]
    private var removed = false

    def run(): String = {
      var i = 0
      while i < code.length do {
        val skipped = skipLiteral(i)
        if skipped > i then {
          out ++= code.substring(i, skipped)
          i = skipped
        } else if code.startsWith("#[cfg(", i) || code.startsWith("#[cfg_attr(", i) then
          i = attribute(i)
        else {
          code(i) match {
            case c @ ('(' | '[' | '{') => brackets.push(c)
            case ')' | ']' | '}' => if brackets.nonEmpty then brackets.pop()
            case _ =>
          }
          out += code(i)
          i += 1
        }
      }
      // Collapse the blank lines that removed items leave behind
      if removed then out.result().replaceAll("\n{3,}", "\n\n") else out.result()
    }

    /** Processes the attribute at [[start]], and returns the position to go on from. */
    private def attribute(start: Int): Int = {
      val end = closing(start + 1) // the `]`
      val content = code.substring(start + 2, end)
      val (name, arguments) = content.span(_ != '(')
      val inner = arguments.substring(1, arguments.length - 1)
      val (condition, rest) = Condition.parse(inner, features)
      name match {
        case "cfg" =>
          condition match {
            case None =>
              out ++= code.substring(start, end + 1)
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
              out ++= code.substring(start, end + 1)
              end + 1
            case Some(true) =>
              val indentation = lineIndentation
              out ++= splitTopLevel(rest).map(a => s"#[${a.trim}]").mkString("\n" + indentation)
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
      val startsLine = out.reverseIterator.takeWhile(_ != '\n').forall(c => c == ' ' || c == '\t')
      if afterSpaces < code.length && code(afterSpaces) == '\n' && startsLine then {
        out.setLength(out.length - out.reverseIterator.takeWhile(_ != '\n').length)
        afterSpaces + 1
      } else if startsLine then afterSpaces
      else to
    }

    private def lineIndentation: String =
      out.reverseIterator.takeWhile(_ != '\n').toSeq.reverse.mkString

    /** The end of the item that starts at [[start]]. An item ends after its `;` or its `{...}`
      * block. Inside parentheses, such as the fields of a tuple struct, it ends after its `,` or
      * just before the closing parenthesis.
      */
    private def itemEnd(start: Int): Int = {
      val inParentheses = brackets.headOption.contains('(')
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
