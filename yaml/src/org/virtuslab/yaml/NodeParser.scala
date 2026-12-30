package org.virtuslab.yaml

import org.virtuslab.yaml.internal.load.parse.{Anchor, Event, EventKind, ParserImpl}
import org.virtuslab.yaml.internal.load.reader.Tokenizer

import scala.annotation.tailrec
import scala.collection.AbstractMapView
import scala.collection.immutable.ListMap
import scala.collection.mutable

/** Parses YAML into the same [[Node]] as [[parseYaml]], but takes the parser's events one at a time
  * instead of holding them all. It also can omit source positions. In a large document the
  * positions take more memory than the nodes.
  */
object NodeParser {

  /** Without `aliases`, fails on anchors and aliases, as JSON has neither. A few aliases can stand
    * for a tree too large to walk.
    */
  def parse(text: String, positions: Boolean, aliases: Boolean = true): Either[YamlError, Node] =
    try new Right(Composer(ParserImpl(Tokenizer.make(text)), positions, aliases).document())
    catch { case e: YamlError => new Left(e) }

  /** Scalars at most this long are shared within a document. Longer ones rarely repeat. */
  private final val MaxShared = 64

  /** Maximum nesting depth of collections. Deeper input is an error instead of a stack overflow. */
  final val MaxDepth = 1000

  /** A copy of scala-yaml's `ComposerImpl`, reading from the parser. */
  private final class Composer(parser: ParserImpl, positions: Boolean, allowAliases: Boolean) {
    private var aliases: java.util.HashMap[Anchor, Node] = null

    // Repeated keys and values share one string, which the decoded document then keeps
    private val strings = java.util.HashMap[String, String]()

    // Nesting depth of the current node
    private var depth = 0

    private def shared(s: String): String =
      if ((s eq null) || s.length > MaxShared) s
      else {
        val known = strings.putIfAbsent(s, s)
        if (known eq null) s else known
      }

    def document(): Node = {
      val root = node(next())
      // parseYaml reads the whole stream first, so it fails on errors after the first document too
      while (next().kind ne EventKind.StreamEnd) ()
      root
    }

    private def next(): Event = parser.getNextEvent() match {
      case Right(e) => e
      case Left(e) => throw e
    }

    private def pos(e: Event): Option[Range] = if (positions) e.pos else None

    private def addAlias(anchor: Option[Anchor], n: Node): Unit = if (anchor.isDefined) {
      if (!allowAliases) throw new ComposerError("YAML anchors are not allowed here")
      if (aliases eq null) aliases = java.util.HashMap[Anchor, Node]()
      aliases.put(anchor.get, n)
    }

    @tailrec
    private def node(e: Event): Node = e.kind match {
      case s: EventKind.Scalar =>
        val tag = s.metadata.tag match {
          case Some(t) => t
          case _ => Tag.resolveTag(s.value, new Some(s.style))
        }
        val n = new Node.ScalarNode(shared(s.value), tag, pos(e))
        addAlias(s.metadata.anchor, n)
        n
      case s: EventKind.SequenceStart => sequence(s.metadata.anchor)
      case m: EventKind.MappingStart => mapping(m.metadata.anchor)
      case a: EventKind.Alias =>
        if (!allowAliases) throw new ComposerError("YAML aliases are not allowed here")
        val n = if (aliases eq null) null else aliases.get(a.id)
        if (n eq null) throw new ComposerError(s"There is no anchor for ${a.id} alias")
        n
      case _: EventKind.StreamStart.type | _: EventKind.DocumentStart => node(next())
      case kind => throw new ComposerError(s"Expected YAML node, but found: $kind")
    }

    private def enter(): Unit = {
      depth += 1
      if (depth > MaxDepth)
        throw new ComposerError(s"Collections are nested deeper than $MaxDepth levels")
    }

    private def sequence(anchor: Option[Anchor]): Node.SequenceNode = {
      enter()
      val children = new mutable.ListBuffer[Node]
      // Like scala-yaml, a sequence takes the position of its first child
      var first: Option[Range] = None
      var e = next()
      while (e.kind ne EventKind.SequenceEnd) {
        val child = node(e)
        if (first eq None) first = child.pos
        children.addOne(child)
        e = next()
      }
      depth -= 1
      val n = new Node.SequenceNode(children.result(), Tag.seq, first)
      addAlias(anchor, n)
      n
    }

    private def mapping(anchor: Option[Anchor]): Node.MappingNode = {
      enter()
      val entries = new mutable.ListBuffer[(Node, Node)]
      // Like scala-yaml, a mapping takes the position of its last key
      var last: Option[Range] = None
      var e = next()
      while (e.kind ne EventKind.MappingEnd) {
        val key = node(e)
        entries.addOne((key, node(next())))
        last = key.pos
        e = next()
      }
      depth -= 1
      val n = new Node.MappingNode(
        ListMap.newBuilder[Node, Node].addAll(new AbstractMapView[Node, Node] {
          override def iterator: Iterator[(Node, Node)] = entries.iterator
          override def get(key: Node): Option[Node] = None // only iterator will be used
        }).result(),
        Tag.map,
        last,
      )
      addAlias(anchor, n)
      n
    }
  }
}
