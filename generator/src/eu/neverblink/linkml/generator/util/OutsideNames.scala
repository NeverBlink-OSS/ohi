package eu.neverblink.linkml.generator.util

import scala.collection.mutable

/** Library and helper names used in generated code.
  *
  * If a schema element has the same name, such as `Option`, the element keeps it. The generated
  * code then uses the full library name, such as `_root_.scala.Option`. Helpers get a `_` at the
  * end.
  *
  * Use [[code]] or [[in]] for generated code, and [[apply]] for a single name. Interpolated values
  * are never changed, because they can contain schema names.
  *
  * @param clashing
  *   names that clash with the schema, and their replacements
  * @param syntax
  *   comments and imports in the target language
  */
final class OutsideNames private (
    clashing: Map[String, String],
    syntax: OutsideNames.Syntax,
) {
  private val written = mutable.HashSet.empty[String]

  /** The name to use in generated code: short, or in full if it clashes. */
  def apply(name: String): String = clashing.get(name) match {
    case Some(other) =>
      written += name
      other
    case None => name
  }

  /** Whether a schema element has this name. Such names can't be imported. */
  def clashes(name: String): Boolean = clashing.contains(name)

  /** Clashing names replaced so far. */
  def rewritten: collection.Set[String] = written

  /** Replaces clashing names in [[code]], which must not contain schema names. */
  def in(code: String): String =
    if clashing.isEmpty then code else rewrite(Seq(code), Nil).head

  /** Replaces clashing names in the [[parts]] of an interpolated string. Strings and comments can
    * span several parts.
    */
  private[util] def rewrite(parts: Seq[String], values: Seq[String]): Seq[String] =
    if clashing.isEmpty then parts
    else {
      val lexer = Lexer()
      parts.indices.map { k =>
        val before = if k == 0 then ' ' else values(k - 1).lastOption.getOrElse(' ')
        val after = if k < values.length then values(k).headOption.getOrElse(' ') else ' '
        lexer.read(parts(k), before, after)
      }
    }

  private def isWord(c: Char): Boolean = c.isLetterOrDigit || c == '_' || c == '$'

  /** Replaces clashing names in code. Skips strings, comments, imports and members, such as `Name`
    * in `a.Name`.
    */
  private final class Lexer {
    // End of the current string, comment or import, or null outside of them
    private var end: String = null

    /** @param before
      *   the character before [[code]]
      * @param after
      *   the character after [[code]]
      */
    def read(code: String, before: Char, after: Char): String = {
      val out = java.lang.StringBuilder(code.length + 32)
      var i = 0
      def copy(length: Int): Unit = {
        out.append(code, i, i + length)
        i += length
      }
      while i < code.length do {
        val c = code.charAt(i)
        if (end ne null) {
          if c == '\\' && end == "\"" && i + 1 < code.length then copy(2)
          else if code.startsWith(end, i) then {
            copy(end.length)
            end = null
          } else copy(1)
        } else if c == '"' then {
          end = "\""
          copy(1)
        } else if code.startsWith(syntax.lineComment, i) then {
          end = "\n"
          copy(syntax.lineComment.length)
        } else if syntax.blockComments && code.startsWith("/*", i) then {
          end = "*/"
          copy(2)
        } else if isWord(c) then {
          var stop = i
          while stop < code.length && isWord(code.charAt(stop)) do stop += 1
          val word = code.substring(i, stop)
          val previous = if i == 0 then before else code.charAt(i - 1)
          // `a.Name` and `a::Name` are members of `a`
          val member = previous == '.' ||
            previous == ':' && i > 1 && code.charAt(i - 2) == ':'
          // The word continues in an interpolated value
          val part = i == 0 && isWord(before) || stop == code.length && isWord(after)
          if syntax.importWord == word && isLineStart(code, i) then {
            end = "\n"
            copy(word.length)
          } else if member || part then copy(word.length)
          else if code.startsWith("::", stop) && clashes(word.concat("::")) then {
            out.append(apply(word.concat("::")))
            i = stop + 2
          } else {
            out.append(apply(word))
            i = stop
          }
        } else copy(1)
      }
      out.toString
    }

    private def isLineStart(code: String, at: Int): Boolean = {
      var i = at - 1
      while i >= 0 && (code.charAt(i) == ' ' || code.charAt(i) == '|') do i -= 1
      i < 0 || code.charAt(i) == '\n'
    }
  }
}

object OutsideNames {

  /** @param lineComment
    *   start of a line comment
    * @param importWord
    *   start of an import line
    * @param blockComments
    *   whether the language has `/* */` comments
    */
  final case class Syntax(
      lineComment: String = "//",
      importWord: String = "import",
      blockComments: Boolean = true,
  )

  /** @param full
    *   full names by short name. A key ending in `::`, such as a Rust crate, matches only at the
    *   start of a path.
    * @param helpers
    *   names of the generator's helpers
    * @param taken
    *   names of all types generated from the schema
    * @param ignoreCase
    *   ignore case for helpers, because each one is a file
    */
  def apply(
      full: Map[String, String],
      helpers: Set[String],
      taken: IterableOnce[String],
      syntax: Syntax = Syntax(),
      ignoreCase: Boolean = false,
  ): OutsideNames = {
    val names = taken.iterator.toSet
    def key(name: String) = if ignoreCase then name.toLowerCase(java.util.Locale.ROOT) else name
    lazy val keys = names.map(key)
    val clashingFull = names.iterator.flatMap(n => Iterator(n, n.concat("::")))
      .flatMap(n => full.get(n).map(n -> _))
    val clashingHelpers = helpers.iterator.filter(h => keys(key(h))).map { h =>
      h -> (Renamer.helper(h, n => keys(key(n)) || helpers(n)): String)
    }
    new OutsideNames((clashingFull ++ clashingHelpers).toMap, syntax)
  }
}

extension (sc: StringContext)(using names: OutsideNames)

  /** Like `s"..."`, but replaces clashing names. See: [[OutsideNames]]. */
  def code(args: Any*): String = {
    val values = args.map(_.toString)
    val parts = names.rewrite(sc.parts.map(StringContext.processEscapes), values)
    val sb = java.lang.StringBuilder(parts.head)
    values.lazyZip(parts.tail).foreach((value, part) => sb.append(value).append(part))
    sb.toString
  }

  /** Like [[margin]], but replaces clashing names. */
  def codeMargin(args: Any*): String = {
    val values = args.map(_.toString)
    stripMargins(names.rewrite(sc.parts.map(StringContext.processEscapes), values), values)
  }

  /** Like [[indentMargin]], but replaces clashing names. */
  def codeIndentMargin(args: Printable.PrintableOrSimple*): String = {
    val values = indentedValues(sc, args)
    stripMargins(names.rewrite(sc.parts.map(_.translateEscapes()), values), values)
  }
