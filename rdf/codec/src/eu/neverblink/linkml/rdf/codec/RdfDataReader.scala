package eu.neverblink.linkml.rdf.codec

import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.yaml.LinkmlYamlCodec
import org.virtuslab.yaml.{Node as YamlNode, StringNode, parseYaml}

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Reads the objects of one graph. The generated codecs call it. */
final class RdfDataReader(graph: Graph, context: RdfContext) {
  private val names = Identifiers(context)

  /** The objects being read, each inside the one before it. */
  private val open = mutable.HashSet.empty[Resource]

  // --- Errors ---

  def unexpected(node: Node, expected: String): Nothing = {
    val found = node match {
      case Iri(value) => s"<$value>"
      case b: AnyBlankNode => s"_:${b.id}"
      case LanguageLiteral(value, language) => s"\"$value\"@$language"
      case Literal(value, datatype) => s"\"$value\"^^<${datatype.value}>"
    }
    throw new RdfDecodeError(s"Expected $expected, not $found")
  }

  /** Runs `read`, adding `s` and `pred` to an error that doesn't say where it is. */
  private def at[A](s: Resource, pred: Iri)(read: => A): A =
    try read
    catch {
      case e: RdfDecodeError if e.subject.isEmpty =>
        throw new RdfDecodeError(e.reason, Some(s), Some(pred))
    }

  private def missing(s: Resource, pred: Iri): Nothing =
    throw new RdfDecodeError("A required value is missing", Some(s), Some(pred))

  // --- Objects ---

  /** Returns the subjects with one of `types` that no triple with an `inlining` property points to,
    * in the order of the graph.
    */
  def roots(types: Set[Iri], inlining: Set[Iri]): Seq[Resource] = {
    val inlined = mutable.HashSet.empty[Node]
    graph.triples.foreach(t => if (inlining.contains(t.pred)) inlined.add(t.obj))
    (0 until graph.subjectCount).iterator.map(graph.subjectAt(_).subject)
      .filter(s =>
        !inlined.contains(s) && values(s, Rdf.`type`).exists {
          case t: Iri => types.contains(t)
          case _ => false
        },
      )
      .toVector
  }

  /** Reads the object at `s`. Fails if `s` is inlined in itself, which no value can hold. */
  def inside[A](s: Resource)(read: => A): A =
    if (!open.add(s)) throw new RdfDecodeError("An object is inlined in itself", Some(s))
    else
      try read
      finally open.remove(s)

  def hasType(s: Resource, tpe: Iri): Boolean = values(s, Rdf.`type`).contains(tpe)

  /** Checks that `s` is of the class `tpe`, and has no properties other than `properties`, unless
    * that is null.
    */
  def check(s: Resource, tpe: Iri, properties: Set[Iri]): Unit = {
    if (!hasType(s, tpe)) wrongType(s, tpe)
    if (properties ne null) graph.about(s).foreach { i =>
      val pred = graph.triples(i).pred
      if (pred != Rdf.`type` && !properties.contains(pred))
        throw new RdfDecodeError(
          s"The class <${tpe.value}> has no slot with this URI",
          Some(s),
          Some(pred),
        )
    }
  }

  /** Fails because `s` isn't of any of the classes `expected`. */
  def wrongType(s: Resource, expected: Iri*): Nothing =
    throw new RdfDecodeError(
      s"Expected an object of type ${expected.map(t => s"<${t.value}>").mkString(" or ")}",
      Some(s),
      Some(Rdf.`type`),
    )

  // --- Properties ---

  private def values(s: Resource, pred: Iri): Vector[Node] = {
    val out = Vector.newBuilder[Node]
    graph.about(s).foreach { i =>
      val t = graph.triples(i)
      if (t.pred == pred) out.addOne(t.obj)
    }
    out.result()
  }

  /** The only value of a property, or null if it has none. */
  private def singleOrNull(s: Resource, pred: Iri): Node = {
    val all = values(s, pred)
    if (all.sizeIs > 1)
      throw new RdfDecodeError(s"Expected one value, not ${all.size}", Some(s), Some(pred))
    if (all.isEmpty) null else all.head
  }

  def one[A](s: Resource, pred: Iri)(read: Node => A): A =
    oneOr(s, pred, missing(s, pred))(read)

  def oneOr[A](s: Resource, pred: Iri, default: => A)(read: Node => A): A = {
    val node = singleOrNull(s, pred)
    if (node eq null) default else at(s, pred)(read(node))
  }

  def option[A](s: Resource, pred: Iri, required: Boolean, default: => Option[A])(
      read: Node => A,
  ): Option[A] = {
    val node = singleOrNull(s, pred)
    if (node ne null) Some(at(s, pred)(read(node)))
    else if (required) missing(s, pred)
    else default
  }

  def many[A](s: Resource, pred: Iri, required: Boolean)(read: Node => A): Seq[A] = {
    val all = values(s, pred)
    if (required && all.isEmpty) missing(s, pred)
    all.map(n => at(s, pred)(read(n)))
  }

  def dict[A](s: Resource, pred: Iri, required: Boolean)(read: Node => A)(
      key: A => String,
  ): Map[String, A] = at(s, pred)(byKey(many(s, pred, required)(read))(key))

  /** Returns `values` as a dict. Fails if two have the same key. */
  def byKey[A](values: Seq[A])(key: A => String): Map[String, A] = {
    val out = VectorMap.newBuilder[String, A]
    val seen = mutable.HashSet.empty[String]
    values.foreach { v =>
      val k = key(v)
      if (!seen.add(k)) throw new RdfDecodeError(s"Two objects have the key '$k'")
      out.addOne((k, v))
    }
    out.result()
  }

  /** Checks that an identifier that is also written as a property is the IRI of its object. */
  def checkIdentifier(s: Resource, pred: Iri): Unit =
    values(s, pred).foreach { n =>
      if (n != s) at(s, pred)(unexpected(n, "the IRI of the object"))
    }

  // --- Localized text ---

  /** Groups literals into texts. The languages of one text differ, so a repeated language starts
    * the next text. So does a literal without a language, which is a text of its own.
    */
  private def texts(s: Resource, pred: Iri): Seq[LocalizedText] = {
    val out = Vector.newBuilder[LocalizedText]
    var current = VectorMap.empty[String, String]
    def end(): Unit = if (current.nonEmpty) {
      out.addOne(MultilingualText(current))
      current = VectorMap.empty
    }
    values(s, pred).foreach {
      case LanguageLiteral(value, language) =>
        if (current.contains(language)) end()
        current = current.updated(language, value)
      case Literal(value, XmlSchema.string) =>
        end()
        out.addOne(PlainText(value))
      case n => at(s, pred)(unexpected(n, "a string, with or without a language"))
    }
    end()
    out.result()
  }

  def manyTexts(s: Resource, pred: Iri, required: Boolean): Seq[LocalizedText] = {
    val all = texts(s, pred)
    if (required && all.isEmpty) missing(s, pred)
    all
  }

  def optionText(
      s: Resource,
      pred: Iri,
      required: Boolean,
      default: => Option[LocalizedText],
  ): Option[LocalizedText] = {
    val all = manyTexts(s, pred, required)
    if (all.sizeIs > 1)
      throw new RdfDecodeError(
        "Expected one string, or strings in different languages",
        Some(s),
        Some(pred),
      )
    if (all.isEmpty) default else all.headOption
  }

  def oneText(s: Resource, pred: Iri): LocalizedText = optionText(s, pred, true, None).get

  // --- IRIs ---

  def iri(node: Node): String = node match {
    case Iri(value) => value
    case _ => unexpected(node, "an IRI")
  }

  def curie(node: Node): String = {
    val curie = context.prefixMap.compactOrNull(iri(node))
    if (curie eq null) unexpected(node, "an IRI that a declared prefix makes a CURIE of")
    curie
  }

  /** The text of a reference or dict key of type `uriorcurie`: a CURIE if a prefix allows it. */
  def compact(iri: String): String = {
    val curie = context.prefixMap.compactOrNull(iri)
    if (curie eq null) iri else curie
  }

  def prefixed(namespace: String, node: Node): String = {
    val value = iri(node)
    if (!value.startsWith(namespace)) unexpected(node, s"an IRI that starts with $namespace")
    Identifiers.unescape(value.substring(namespace.length))
  }

  /** The string or number identifier whose IRI is `node`. */
  def relative(node: Node): String = names.relative(iri(node))

  // --- Literals ---

  /** The text of a literal, which must have the datatype `datatype`. */
  def string(node: Node, datatype: Iri): String = node match {
    case Literal(value, `datatype`) => value
    case _ => unexpected(node, s"a literal of type <${datatype.value}>")
  }

  private def parsed[A](node: Node, datatype: Iri)(parse: String => Option[A]): A =
    parse(string(node, datatype)).getOrElse(
      unexpected(node, s"a valid literal of type <${datatype.value}>"),
    )

  def int(node: Node, datatype: Iri): Int = parsed(node, datatype)(_.toIntOption)

  def boolean(node: Node, datatype: Iri): Boolean = parsed(node, datatype) {
    case "true" | "1" => Some(true)
    case "false" | "0" => Some(false)
    case _ => None
  }

  def decimal(node: Node, datatype: Iri): BigDecimal = parsed(node, datatype) { s =>
    // xsd:decimal has no exponent
    if (s.exists(c => c == 'e' || c == 'E')) None else scala.util.Try(BigDecimal(s)).toOption
  }

  def double(node: Node, datatype: Iri): Double =
    floating(node, datatype, Double.PositiveInfinity, Double.NaN, -_, _.toDoubleOption)

  def float(node: Node, datatype: Iri): Float =
    floating(node, datatype, Float.PositiveInfinity, Float.NaN, -_, _.toFloatOption)

  private def floating[A](
      node: Node,
      datatype: Iri,
      infinity: A,
      nan: A,
      negate: A => A,
      parse: String => Option[A],
  ): A = parsed(node, datatype) {
    case "INF" | "+INF" => Some(infinity)
    case "-INF" => Some(negate(infinity))
    case "NaN" => Some(nan)
    // The rest of what Scala reads, such as `1f` and `Infinity`, isn't in XSD
    case s if s.forall(c => (c >= '0' && c <= '9') || "+-.eE".indexOf(c) >= 0) => parse(s)
    case _ => None
  }

  /** A `linkml:Any` value: the object, for text that is a JSON object, or else the string. */
  def any(node: Node): LinkmlAny = {
    val text = string(node, XmlSchema.string)
    val content =
      if (!text.startsWith("{")) None
      else parseYaml(text).toOption.collect { case m: YamlNode.MappingNode => m }
    LinkmlYamlCodec.anythingCodec.decode(content.getOrElse(StringNode(text)), None, PrefixMap.empty)
  }

  /** Reads `node` as the first of the alternatives that accepts it. */
  def firstOf[A](node: Node, expected: String)(alternatives: (Node => A)*): A = {
    val it = alternatives.iterator
    while (it.hasNext) {
      try return it.next()(node)
      catch { case _: RdfDecodeError => }
    }
    unexpected(node, expected)
  }
}
