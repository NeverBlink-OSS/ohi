package eu.neverblink.linkml.rdf

/** An RDF term. Serialize with [[NTriplesWriter]] or [[TurtleWriter]]. */
sealed trait Node

sealed trait Resource extends Node

final case class Iri(value: String) extends Resource

/** A blank node, either standalone ([[BlankNode]]) or inlined into its one reference
  * ([[InlineBlankNode]]). The two differ only in how Turtle writes them. N-Triples writes both as
  * `_:id`.
  */
sealed trait AnyBlankNode extends Resource {
  def id: String
}

final case class BlankNode(id: String) extends AnyBlankNode

/** A blank node that is referenced exactly once, as an object, and whose own triples are pushed
  * into the sink immediately after that reference. [[TurtleWriter]] writes it as `[ ... ]`.
  */
final case class InlineBlankNode(id: String) extends AnyBlankNode

/** @param value
  *   The lexical value of the literal
  * @param datatype
  *   The datatype of the literal
  */
final case class Literal(
    value: String,
    datatype: Iri = XmlSchema.string,
) extends Node

/** @throws IllegalArgumentException
  *   if `language` is not a language tag of Turtle and N-Triples, such as `en` or `en-GB`
  */
final case class LanguageLiteral(
    value: String,
    language: String,
) extends Node:
  require(LanguageLiteral.isLanguageTag(language), s"Invalid language tag '$language'")

  def datatype: Iri = Rdf.langString

object LanguageLiteral {

  /** Whether `tag` matches `[a-zA-Z]+ ('-' [a-zA-Z0-9]+)*`, the language tags of Turtle and
    * N-Triples. Other text would be written into the document as it is.
    */
  def isLanguageTag(tag: String): Boolean = {
    var i = 0
    while (i < tag.length && isLetter(tag.charAt(i))) i += 1
    if (i == 0) return false
    while (i < tag.length) {
      if (tag.charAt(i) != '-') return false
      i += 1
      val start = i
      while (i < tag.length && (isLetter(tag.charAt(i)) || isDigit(tag.charAt(i)))) i += 1
      if (i == start) return false
    }
    true
  }

  private def isLetter(c: Char): Boolean = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'

  private def isDigit(c: Char): Boolean = c >= '0' && c <= '9'
}

object Literal {
  val one: Literal = Literal("1", XmlSchema.integer)
}

final case class Triple(subj: Resource, pred: Iri, obj: Node)

final case class Namespace(prefix: String, name: String)
