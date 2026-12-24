package eu.neverblink.linkml.yaml

import eu.neverblink.linkml.runtime.*
import org.virtuslab.yaml.*

/** Helpers that the generated YAML codecs call. Each one does what [[LinkmlYamlCodec.derived]]
  * writes inline in every codec it derives. Not meant to be called by hand.
  */
object GeneratedCodec {

  /** A codec made of a decoding and a writing function. */
  final class Of[T](
      decodeF: (Node, Option[Any], PrefixMap) => T,
      writeF: (T, NodeSink, Boolean, PrefixMap) => Unit,
  ) extends LinkmlYamlCodec[T] {
    override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): T =
      decodeF(node, id, prefixes)

    override def write(x: T, out: NodeSink, skipId: Boolean, prefixes: PrefixMap): Unit =
      writeF(x, out, skipId, prefixes)
  }

  def string(node: Node): String = node match {
    case n: Node.ScalarNode
        if (Tag.str eq n.tag) || (Tag.int eq n.tag) || (Tag.float eq n.tag) ||
          (Tag.boolean eq n.tag) =>
      n.value
    case n => LinkmlYamlCodec.decodeError("string value", n)
  }

  /** Returns the text of a string scalar, or null for any other node. Unions and enums use it, so
    * that `42` is not read as a string.
    */
  def stringOrNull(node: Node): String = node match {
    case n: Node.ScalarNode if Tag.str eq n.tag => n.value
    case _ => null
  }

  def int(node: Node): Int = node match {
    case n: Node.ScalarNode if Tag.int eq n.tag =>
      try java.lang.Integer.parseInt(n.value)
      catch {
        case _: NumberFormatException =>
          LinkmlYamlCodec.decodeError("32-bit signed integer number value", n)
      }
    case n => LinkmlYamlCodec.decodeError("32-bit signed integer number value", n)
  }

  def double(node: Node): Double = node match {
    case n: Node.ScalarNode if (Tag.int eq n.tag) || (Tag.float eq n.tag) =>
      val value =
        try java.lang.Double.parseDouble(n.value)
        catch {
          case _: NumberFormatException => LinkmlYamlCodec.decodeError("double number value", n)
        }
      if (!java.lang.Double.isFinite(value))
        LinkmlYamlCodec.decodeError("finite double number value", n)
      value
    case n => LinkmlYamlCodec.decodeError("double number value", n)
  }

  def boolean(node: Node): Boolean = node match {
    case n: Node.ScalarNode if Tag.boolean eq n.tag => java.lang.Boolean.parseBoolean(n.value)
    case n => LinkmlYamlCodec.decodeError("boolean value", n)
  }

  def writeDouble(out: NodeSink, value: Double): Unit = {
    require(java.lang.Double.isFinite(value), "Expected finite double number value")
    LinkmlYamlCodec.writePlain(out, value.toString)
  }

  /** Returns the fields of a mapping, or null for a null node. Fails on any other node.
    *
    * @param rejectUnknown
    *   whether a key that is not a string is an error
    */
  def fieldsOrNull(
      node: Node,
      tpeName: String,
      rejectUnknown: Boolean,
  ): java.util.HashMap[String, Node] = node match {
    case n: Node.MappingNode => fields(n, tpeName, rejectUnknown)
    case n: Node.ScalarNode if Tag.nullTag eq n.tag => null
    case n => LinkmlYamlCodec.decodeError("map or null value", n)
  }

  def fields(
      n: Node.MappingNode,
      tpeName: String,
      rejectUnknown: Boolean,
  ): java.util.HashMap[String, Node] =
    if (rejectUnknown) LinkmlYamlCodec.getKnownFields(n, tpeName)
    else LinkmlYamlCodec.getFields(n)

  def missing(key: String, tpeName: String, node: Node): Nothing =
    LinkmlYamlCodec.decodeError(s"required field '$key' of '$tpeName'", node)

  def badId(fieldType: String, key: String, node: Node): Nothing =
    LinkmlYamlCodec.decodeError(s"value of type '$fieldType' for id field '$key'", node)

  def idMismatch(key: String, tpeName: String, id: Any, node: Node): Nothing =
    LinkmlYamlCodec.decodeError(
      s"field '$key' of '$tpeName' to match the enclosing key '$id'",
      node,
    )

  /** Returns the id of an object in a dict, made from its key, for an id field of type
    * `UriOrCurie`. Expands the key with `prefixes` unless it is a `UriOrCurie` already.
    */
  def uriOrCurieId(s: Any, prefixes: PrefixMap): UriOrCurie = s match {
    case u: UriOrCurie => u
    case _ => UriOrCurie.expanded(s.toString, prefixes)
  }

  /** Like [[uriOrCurieId]], for an id field of type `Uri`. Keeps the key as written. */
  def uriId(s: Any): Uri = s match {
    case u: Uri => u
    case x: UriOrCurie => new Uri(x.original)
    case _ => new Uri(s.toString)
  }

  /** Like [[uriOrCurieId]], for an id field of type `Curie`. Keeps the key as written. */
  def curieId(s: Any): Curie = s match {
    case c: Curie => c
    case x: UriOrCurie => new Curie(x.original)
    case _ => new Curie(s.toString)
  }

  def notAMember(x: Any, tpeName: String): Nothing = throw new IllegalArgumentException(
    s"Value '$x' of class '${x.getClass.getName}' is not a member of '$tpeName'",
  )

  def enumError(node: Node): Nothing =
    LinkmlYamlCodec.decodeError("enumeration string value", node)

  def writeNull(out: NodeSink): Unit = out.scalar(null, Tag.nullTag)
}
