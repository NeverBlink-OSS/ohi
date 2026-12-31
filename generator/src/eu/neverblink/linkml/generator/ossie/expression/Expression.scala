package eu.neverblink.linkml.generator.ossie.expression

import eu.neverblink.linkml.generator.util.SourceName

import scala.annotation.tailrec

/** One expression of the SQL-like expression language used in the Ossie ontology specification.
  *
  * This is a model of a subset of the language, as supported in ohi LinkML. As of Ossie 0.3.0 the
  * language has no formal grounding for ontologies (`core-spec/expression_language.md` covers the
  * logical layer only), so this is rough in places. We will try to make it more robust when the
  * language is better defined.
  *
  * Keywords are read in any case, as in SQL. The importer warns about expressions it cannot read,
  * or those that we don't support yet.
  */
private[ossie] sealed trait Expression {

  /** The name this expression is about. */
  def ref: Ref

  /** Render this expression as a string, in the same form that [[parse]] can read. */
  def render: String
}

private[ossie] object Expression {

  /** `Ref.relationship` - how a concept states that a relationship is mandatory. */
  final case class Member(ref: Ref, relationship: SourceName) extends Expression {
    override def render: String = s"${ref.written}.${Ref.quoted(relationship)}"
  }

  /** `Ref IN ('a', 'b')` - how an enumerated value type states the values it allows. Also read from
    * `Ref == 'a' OR Ref = 'b'`, but always written as `IN`.
    */
  final case class InList(ref: Ref, values: Seq[Literal.Text]) extends Expression {
    override def render: String =
      s"${ref.written} IN (${values.map(_.render).mkString(", ")})"
  }

  /** `Ref >= 1`. Also read from `1 <= Ref`, but always written this way. */
  final case class AtLeast(ref: Ref, value: Literal) extends Expression {
    override def render: String = s"${ref.written} >= ${value.render}"
  }

  /** `Ref <= 10`. Also read from `10 >= Ref`, but always written this way. */
  final case class AtMost(ref: Ref, value: Literal) extends Expression {
    override def render: String = s"${ref.written} <= ${value.render}"
  }

  /** `Ref > 0`. Also read from `0 < Ref`. Only read for integers, as `Ref >= 1`. */
  final case class GreaterThan(ref: Ref, value: Literal) extends Expression {
    override def render: String = s"${ref.written} > ${value.render}"
  }

  /** `Ref < 10`. Also read from `10 > Ref`. Only read for integers, as `Ref <= 9`. */
  final case class LessThan(ref: Ref, value: Literal) extends Expression {
    override def render: String = s"${ref.written} < ${value.render}"
  }

  /** `LENGTH(Ref) >= 1` */
  final case class LengthAtLeast(ref: Ref, length: Int) extends Expression {
    override def render: String = s"LENGTH(${ref.written}) >= $length"
  }

  /** `LENGTH(Ref) <= 10` */
  final case class LengthAtMost(ref: Ref, length: Int) extends Expression {
    override def render: String = s"LENGTH(${ref.written}) <= $length"
  }

  /** `REGEXP_LIKE(Ref, '^x')` */
  final case class RegexpLike(ref: Ref, pattern: Literal.Text) extends Expression {
    override def render: String =
      s"REGEXP_LIKE(${ref.written}, ${pattern.render})"
  }

  /** Read an expression, or None if it is not one of the shapes above. */
  def parse(text: String): Option[Expression] = Parser(text).expression

  /** Methods return None if they can't read the text at `pos`. */
  private final class Parser(text: String) {
    private var pos = 0

    /** The first shape that matches must cover the whole text. */
    def expression: Option[Expression] =
      regexpLike
        .orElse(length(">=")(LengthAtLeast.apply))
        .orElse(length("<=")(LengthAtMost.apply))
        .orElse(inList)
        .orElse(equalsAny)
        .orElse(bound(">=", "<=")(AtLeast.apply))
        .orElse(bound("<=", ">=")(AtMost.apply))
        .orElse(bound(">", "<")(GreaterThan.apply))
        .orElse(bound("<", ">")(LessThan.apply))
        .orElse(member)
        .filter { _ =>
          skipBlanks()
          pos == text.length
        }

    /** Starts from the beginning, as the previous shape may have moved `pos`. */
    private def shape(read: => Option[Expression]): Option[Expression] = {
      pos = 0
      skipBlanks()
      read
    }

    private def regexpLike: Option[Expression] = shape {
      for {
        _ <- keyword("REGEXP_LIKE")
        _ <- symbol("(")
        r <- ref
        _ <- symbol(",")
        pattern <- literalStr
        _ <- symbol(")")
      } yield RegexpLike(r, pattern)
    }

    private def length(operator: String)(make: (Ref, Int) => Expression): Option[Expression] =
      shape {
        for {
          _ <- keyword("LENGTH")
          _ <- symbol("(")
          r <- ref
          _ <- symbol(")")
          _ <- symbol(operator)
          n <- count
        } yield make(r, n)
      }

    private def inList: Option[Expression] = shape {
      for {
        r <- ref
        _ <- blanks
        _ <- keyword("IN")
        _ <- symbol("(")
        values = separated(literalStr)(symbol(","))
        _ <- symbol(")")
      } yield InList(r, values)
    }

    /** `Ref == 'a' OR Ref = 'b'`, with the same name in every comparison. SQL compares with `=`. */
    private def equalsAny: Option[Expression] = shape {
      val comparisons = separated {
        for {
          r <- ref
          _ <- symbol("==").orElse(symbol("="))
          v <- literalStr
        } yield (r, v)
      } {
        for {
          _ <- blanks
          _ <- keyword("OR")
          _ <- blanks
        } yield ()
      }
      comparisons.headOption.map(_._1)
        .filter(r => comparisons.forall(_._1 == r))
        .map(InList(_, comparisons.map(_._2)))
    }

    /** `Ref operator value`, or `value flipped Ref`. */
    private def bound(operator: String, flipped: String)(
        make: (Ref, Literal) => Expression,
    ): Option[Expression] =
      shape {
        for {
          r <- ref
          _ <- symbol(operator)
          v <- value
        } yield make(r, v)
      }.orElse(shape {
        for {
          v <- value
          _ <- symbol(flipped)
          r <- ref
        } yield make(r, v)
      })

    private def member: Option[Expression] = shape {
      for {
        r <- ref
        _ <- Option.when(at('.'))(pos += 1)
        relationship <- ident
      } yield Member(r, relationship)
    }

    private def ref: Option[Ref] = ident.map(Ref.apply)

    /** A bare identifier, or a name in double quotes. Bare names can have non-ASCII letters, and
      * `$` after the first character. [[Ref.quoted]] always quotes those.
      */
    private def ident: Option[SourceName] = {
      val name =
        if pos < text.length && (Ref.isStart(text(pos)) || text(pos) > 0xa0) then
          Some(takeWhile(c => Ref.isPart(c) || c == '$' || c > 0xa0))
        else quoted('"')
      name.map(SourceName.apply)
    }

    private def value: Option[Literal] = literalStr.orElse(literalNum)

    private def literalStr: Option[Literal.Text] = quoted('\'').map(Literal.Text.apply)

    /** A bare number. Read as a whole token and checked with the same test [[Literal.fromLinkml]]
      * uses, so the writer and the reader cannot disagree about what counts as one.
      */
    private def literalNum: Option[Literal.Number] =
      Some(takeWhile(c => c != ' ' && c != '\t' && c != ',' && c != ')'))
        .filter(Literal.isNumber)
        .map(Literal.Number.apply)

    /** A length: digits that fit in an `Int`. */
    private def count: Option[Int] =
      Some(takeWhile(c => c >= '0' && c <= '9'))
        .filter(digits => digits.nonEmpty && digits.length <= 9)
        .map(_.toInt)

    /** Quoted text. A doubled quote is an escaped one. */
    private def quoted(quote: Char): Option[String] = {
      @tailrec
      def closing(from: Int): Int = {
        val i = text.indexOf(quote, from)
        if i >= 0 && i + 1 < text.length && text(i + 1) == quote then closing(i + 2) else i
      }
      val start = pos + 1
      val end = if at(quote) then closing(start) else -1
      Option.when(end >= 0) {
        pos = end + 1
        text.substring(start, end).replace(s"$quote$quote", quote.toString)
      }
    }

    /** Zero or more items. Doesn't read a trailing separator. */
    private def separated[T](item: => Option[T])(separator: => Option[Unit]): Seq[T] = {
      val items = Vector.newBuilder[T]
      var end = pos
      var next = item
      while next.isDefined do {
        items ++= next
        end = pos
        next = separator.flatMap(_ => item)
      }
      pos = end
      items.result()
    }

    /** A word in any case. */
    private def keyword(word: String): Option[Unit] =
      Option.when(
        pos + word.length <= text.length &&
          word.indices.forall(i => text(pos + i).toLower == word(i).toLower),
      )(pos += word.length)

    /** A symbol and any blanks around it. */
    private def symbol(s: String): Option[Unit] = {
      skipBlanks()
      Option.when(text.startsWith(s, pos)) {
        pos += s.length
        skipBlanks()
      }
    }

    /** At least one blank. */
    private def blanks: Option[Unit] = Option.when(at(' ') || at('\t'))(skipBlanks())

    private def skipBlanks(): Unit = while at(' ') || at('\t') do pos += 1

    private def at(c: Char): Boolean = pos < text.length && text(pos) == c

    private def takeWhile(p: Char => Boolean): String = {
      val start = pos
      while pos < text.length && p(text(pos)) do pos += 1
      text.substring(start, pos)
    }
  }
}
