package eu.neverblink.linkml.generator.ossie.expression

import eu.neverblink.linkml.generator.util.SourceName
import fastparse.*
import fastparse.NoWhitespace.given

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
  def parse(text: String): Option[Expression] =
    fastparse.parse(text, expression(using _)) match {
      case Parsed.Success(e, _) => Some(e)
      case _: Parsed.Failure => None
    }

  private def expression[$: P]: P[Expression] =
    P(
      ws ~ (regexpLike | lengthAtLeast | lengthAtMost | inList | equalsAny | atLeast | atMost |
        greaterThan | lessThan | member) ~ ws ~ End,
    )

  /** A bare identifier, or a name in double quotes, in which a doubled quote is an escaped one.
    * Bare names can have non-ASCII letters, and `$` after the first character. [[Ref.quoted]]
    * always quotes those.
    */
  private def ident[$: P]: P[SourceName] =
    P(
      (CharPred(c => Ref.isStart(c) || c > 0xa0) ~
        CharsWhile(c => Ref.isPart(c) || c == '$' || c > 0xa0, 0)).! | quotedIdent,
    ).map(SourceName.apply)

  private def quotedIdent[$: P]: P[String] =
    P("\"" ~ (P("\"\"").map(_ => "\"") | CharPred(_ != '"').!).rep ~ "\"").map(_.mkString)

  private def ref[$: P]: P[Ref] = ident.map(Ref.apply)

  /** A single-quoted string, in which a doubled quote is an escaped one. */
  private def literalStr[$: P]: P[Literal.Text] =
    P("'" ~ (P("''").map(_ => "'") | CharPred(_ != '\'').!).rep ~ "'")
      .map(_.mkString).map(Literal.Text.apply)

  /** A bare number. Read as a whole token and checked with the same test [[Literal.fromLinkml]]
    * uses, so the writer and the reader cannot disagree about what counts as one.
    */
  private def literalNum[$: P]: P[Literal.Number] =
    P(CharsWhile(c => c != ' ' && c != '\t' && c != ',' && c != ')').!)
      .filter(Literal.isNumber)
      .map(Literal.Number.apply)

  private def value[$: P]: P[Literal] = P(literalStr | literalNum)

  private def member[$: P]: P[Member] = P(ref ~ "." ~ ident).map(Member.apply)

  private def inList[$: P]: P[InList] =
    P(ref ~ ws1 ~ IgnoreCase("IN") ~ ws ~ "(" ~ ws ~ literalStr.rep(sep = ws ~ "," ~ ws) ~ ws ~ ")")
      .map(InList.apply)

  /** `Ref == 'a' OR Ref = 'b'`, with the same name in every comparison. SQL compares with `=`. */
  private def equalsAny[$: P]: P[InList] =
    P((ref ~ ws ~ ("==" | "=") ~ ws ~ literalStr).rep(min = 1, sep = ws1 ~ IgnoreCase("OR") ~ ws1))
      .filter(cs => cs.forall(_._1 == cs.head._1))
      .map(cs => InList(cs.head._1, cs.map(_._2)))

  private def atLeast[$: P]: P[AtLeast] =
    P(ref ~ ws ~ ">=" ~ ws ~ value).map(AtLeast.apply) |
      P(value ~ ws ~ "<=" ~ ws ~ ref).map((v, r) => AtLeast(r, v))

  private def atMost[$: P]: P[AtMost] =
    P(ref ~ ws ~ "<=" ~ ws ~ value).map(AtMost.apply) |
      P(value ~ ws ~ ">=" ~ ws ~ ref).map((v, r) => AtMost(r, v))

  private def greaterThan[$: P]: P[GreaterThan] =
    P(ref ~ ws ~ ">" ~ ws ~ value).map(GreaterThan.apply) |
      P(value ~ ws ~ "<" ~ ws ~ ref).map((v, r) => GreaterThan(r, v))

  private def lessThan[$: P]: P[LessThan] =
    P(ref ~ ws ~ "<" ~ ws ~ value).map(LessThan.apply) |
      P(value ~ ws ~ ">" ~ ws ~ ref).map((v, r) => LessThan(r, v))

  private def lengthOf[$: P]: P[Ref] = P(IgnoreCase("LENGTH") ~ ws ~ "(" ~ ws ~ ref ~ ws ~ ")")

  /** A length: digits that fit in an `Int`. */
  private def count[$: P]: P[Int] = P(CharsWhileIn("0-9").!).filter(_.length <= 9).map(_.toInt)

  private def lengthAtLeast[$: P]: P[LengthAtLeast] =
    P(lengthOf ~ ws ~ ">=" ~ ws ~ count).map(LengthAtLeast.apply)

  private def lengthAtMost[$: P]: P[LengthAtMost] =
    P(lengthOf ~ ws ~ "<=" ~ ws ~ count).map(LengthAtMost.apply)

  private def regexpLike[$: P]: P[RegexpLike] =
    P(IgnoreCase("REGEXP_LIKE") ~ ws ~ "(" ~ ws ~ ref ~ ws ~ "," ~ ws ~ literalStr ~ ws ~ ")").map(
      RegexpLike.apply,
    )

  private def ws[$: P]: P[Unit] = P(CharsWhileIn(" \t", 0))

  private def ws1[$: P]: P[Unit] = P(CharsWhileIn(" \t"))
}
