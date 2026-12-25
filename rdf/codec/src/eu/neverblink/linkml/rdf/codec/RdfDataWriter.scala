package eu.neverblink.linkml.rdf.codec

import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, NodeJson}
import org.virtuslab.yaml.{Node as YamlNode, Tag}

import scala.collection.mutable

/** Pushes the triples of one document into `sink`. The generated codecs call it. */
final class RdfDataWriter(sink: RdfSink, context: RdfContext) {
  private val names = Identifiers(context)
  private val pending = mutable.Queue.empty[() => Unit]
  private var labels = 0

  def triple(s: Resource, pred: Iri, value: Node): Unit = sink.triple(s, pred, value)

  /** Returns a new blank node label. */
  def nextLabel(): String = {
    labels += 1
    labels.toString
  }

  /** Writes an object after the current one, so that the triples of each stay together. */
  def later(write: () => Unit): Unit = pending.enqueue(write)

  /** Writes the objects left for [[later]], and those that they leave in turn. */
  def writeLater(): Unit = while (pending.nonEmpty) pending.dequeue()()

  // --- IRIs ---

  /** The IRI of a `uri` value, which is the value itself. */
  def uri(value: String): Iri = new Iri(value)

  /** The IRI of a `curie` value. */
  def curie(value: String): Iri = {
    val expanded = context.prefixMap.expandOrNull(value)
    if (expanded eq null)
      throw new RdfEncodeError(s"The CURIE '$value' has a prefix that isn't declared")
    new Iri(expanded)
  }

  /** The IRI of a `uriorcurie` value. */
  def uriOrCurie(value: UriOrCurie): Iri = value match {
    case Uri(uri) => new Iri(uri)
    case Curie(curie) => uriOrCurie(curie)
  }

  /** The IRI of the text of a `uriorcurie` value. */
  def uriOrCurie(value: String): Iri = UriOrCurie.expanded(value, context.prefixMap) match {
    case Uri(uri) => new Iri(uri)
    case Curie(curie) =>
      throw new RdfEncodeError(s"'$curie' isn't a URI, or a CURIE with a declared prefix")
  }

  /** The IRI of a value with an `implicit_prefix`. */
  def prefixed(namespace: String, value: String): Iri =
    new Iri(namespace.concat(Identifiers.escape(value)))

  /** The IRI of an identifier that is a string or a number. */
  def resolved(id: String): Iri = new Iri(names.resolve(id))

  // --- Literals ---

  def text(s: Resource, pred: Iri, value: LocalizedText): Unit = value match {
    case PlainText(text) => triple(s, pred, new Literal(text))
    case MultilingualText(texts) =>
      texts.foreachEntry((language, text) => triple(s, pred, new LanguageLiteral(text, language)))
  }

  /** The literal of a `linkml:Any` value: a string as it is, and an object as its JSON text. The
    * model catalogue has no other values, so they are an error.
    */
  def any(value: LinkmlAny): Literal =
    LinkmlYamlCodec.anythingCodec.encode(value, false, PrefixMap.empty) match {
      case s: YamlNode.ScalarNode if s.tag == Tag.str => new Literal(s.value)
      case m: YamlNode.MappingNode => new Literal(json(m))
      case _ =>
        throw new RdfEncodeError(
          s"Only a string or an object can be the RDF value of linkml:Any, not: ${value.value.trim}",
        )
    }

  private def json(node: YamlNode): String = node match {
    case m: YamlNode.MappingNode =>
      m.mappings.map((k, v) => s"${NodeJson.write(k)}: ${json(v)}").mkString("{", ", ", "}")
    case s: YamlNode.SequenceNode => s.nodes.map(json).mkString("[", ", ", "]")
    case scalar => NodeJson.write(scalar)
  }
}

object RdfDataWriter {

  /** The XSD form of a `float` or `double`. */
  def floating(x: Double, text: String): String =
    if (x.isNaN) "NaN"
    else if (x.isPosInfinity) "INF"
    else if (x.isNegInfinity) "-INF"
    else text
}
