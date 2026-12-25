package eu.neverblink.linkml.rdf.codec

import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.PrefixMap

/** What it takes to turn identifiers and CURIEs into IRIs and back.
  *
  * @param prefixes
  *   pairs of prefix and namespace. They expand and compact CURIEs, and are declared in the output.
  * @param base
  *   the IRI that string and number identifiers are resolved against, such as
  *   `https://example.org/data/`. Writing such an identifier without a base is an error.
  */
final case class RdfContext(
    prefixes: Seq[(String, String)] = Nil,
    base: Option[String] = None,
) {
  lazy val prefixMap: PrefixMap = PrefixMap(prefixes)
}

/** A value that can't be written as RDF. */
final class RdfEncodeError(message: String) extends RuntimeException(message)

/** RDF that isn't a value of the expected type.
  *
  * @param subject
  *   the node the problem is on, if known
  * @param property
  *   the property of `subject` whose value has the problem, if it is about one
  */
final class RdfDecodeError(
    val reason: String,
    val subject: Option[Resource] = None,
    val property: Option[Iri] = None,
) extends RuntimeException(
      reason + property.fold("")(p => s", in ${p.value}") +
        subject.fold("") {
          case Iri(value) => s" of <$value>"
          case b: AnyBlankNode => s" of _:${b.id}"
        },
    )

/** Reads and writes values of `A` as RDF. `RdfCodecDerivation` generates the codecs of a schema's
  * classes. The mapping is the one that the `data.ttl` files of the model catalogue show.
  */
trait RdfCodec[A] {

  /** The prefixes that the schema declares, without a base IRI. */
  def context: RdfContext

  /** Pushes the triples of `x` and of everything inlined in it. */
  def writeDocument(x: A, out: RdfDataWriter): Unit

  /** Reads the value that a whole graph holds. */
  def readDocument(in: RdfDataReader): A

  /** Writes `x` to `sink` as a document of its own, with the prefixes of `context`.
    *
    * @throws RdfEncodeError
    *   if `x` holds a value that has no RDF form
    */
  final def encode(x: A, sink: RdfSink, context: RdfContext = context): Unit = {
    context.prefixes.foreach(sink.namespace(_, _))
    writeDocument(x, new RdfDataWriter(sink, context))
    sink.finish()
  }

  /** Reads the value that `graph` holds.
    *
    * @throws RdfDecodeError
    *   if the graph doesn't hold one
    */
  final def decode(graph: Graph, context: RdfContext = context): A =
    readDocument(new RdfDataReader(graph, context))
}

object RdfCodec {
  def apply[A](using c: RdfCodec[A]): RdfCodec[A] = c

  /** A document with one object or none. */
  def optional[A](of: RdfObjectCodec[A]): RdfCodec[Option[A]] = new RdfCodec[Option[A]] {
    override def context: RdfContext = of.context
    override def writeDocument(x: Option[A], out: RdfDataWriter): Unit =
      x.foreach(of.writeDocument(_, out))
    override def readDocument(in: RdfDataReader): Option[A] = {
      val roots = of.roots(in)
      if (roots.isEmpty) None else Some(of.readRoot(roots, in))
    }
  }

  /** A document with any number of objects, in the order of the graph. */
  def many[A](of: RdfObjectCodec[A]): RdfCodec[Seq[A]] = new RdfCodec[Seq[A]] {
    override def context: RdfContext = of.context
    override def writeDocument(x: Seq[A], out: RdfDataWriter): Unit =
      x.foreach(of.writeDocument(_, out))
    override def readDocument(in: RdfDataReader): Seq[A] = of.roots(in).map(of.readObject(_, in))
  }

  /** A document of type `B` that holds the same objects as an `A`. */
  def mapped[A, B](of: RdfCodec[A])(from: (A, RdfDataReader) => B)(to: B => A): RdfCodec[B] =
    new RdfCodec[B] {
      override def context: RdfContext = of.context
      override def writeDocument(x: B, out: RdfDataWriter): Unit = of.writeDocument(to(x), out)
      override def readDocument(in: RdfDataReader): B = from(of.readDocument(in), in)
    }
}

/** The codec of a class, whose values are nodes with an `rdf:type`.
  *
  * @param context
  *   the prefixes that the schema declares
  * @param types
  *   the IRIs of the classes that a value can be of
  * @param inlining
  *   the properties of the schema whose values are inlined objects. An object of one of them is
  *   part of another object, so it isn't the root of the document.
  */
abstract class RdfObjectCodec[A](
    override val context: RdfContext,
    types: => Seq[Iri],
    inlining: => Set[Iri],
) extends RdfCodec[A] {

  /** Returns the IRI that the identifier of `x` gives, or null if its class has no identifier. */
  def iriOrNull(x: A, out: RdfDataWriter): Iri

  /** Pushes the triples about `x`, whose node is `s`. */
  def writeProperties(x: A, s: Resource, out: RdfDataWriter): Unit

  /** Reads the object at `s`. */
  def readProperties(s: Resource, in: RdfDataReader): A

  /** Writes `x` as the value of a property. An object without an identifier is a blank node inside
    * this one. One with an identifier is written after the current object.
    */
  final def writeObject(s: Resource, pred: Iri, x: A, out: RdfDataWriter): Unit = {
    val iri = iriOrNull(x, out)
    if (iri eq null) {
      val node = new InlineBlankNode(out.nextLabel())
      out.triple(s, pred, node)
      writeProperties(x, node, out)
    } else {
      out.triple(s, pred, iri)
      out.later(() => writeProperties(x, iri, out))
    }
  }

  final def readObject(node: Node, in: RdfDataReader): A = node match {
    case s: Resource => in.inside(s)(readProperties(s, in))
    case _ => in.unexpected(node, "an object")
  }

  override final def writeDocument(x: A, out: RdfDataWriter): Unit = {
    val iri = iriOrNull(x, out)
    writeProperties(x, if (iri eq null) new BlankNode(out.nextLabel()) else iri, out)
    out.writeLater()
  }

  override final def readDocument(in: RdfDataReader): A = readRoot(roots(in), in)

  /** Reads the object at `subject`, for a graph that holds more than one document. */
  final def decodeAt(graph: Graph, subject: Resource, context: RdfContext = context): A =
    readObject(subject, new RdfDataReader(graph, context))

  private[codec] def roots(in: RdfDataReader): Seq[Resource] = in.roots(types.toSet, inlining)

  private[codec] def readRoot(roots: Seq[Resource], in: RdfDataReader): A =
    if (roots.sizeIs == 1) readObject(roots.head, in)
    else {
      val names = types.map(t => s"<${t.value}>").mkString(" or ")
      throw RdfDecodeError(
        s"Expected one object of type $names that isn't part of another object, but the graph " +
          s"has ${roots.size}",
      )
    }
}
