package eu.neverblink.linkml.yaml

import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.runtime.FastUtils.*
import org.virtuslab.yaml.*

import scala.collection.immutable.VectorMap
import scala.collection.mutable
import scala.quoted.*
import scala.util.control.NoStackTrace

/** Decodes values of `T` from YAML nodes.
  *
  * Decoding expands each URI or CURIE value that it can with the [[PrefixMap]]. With the default
  * [[PrefixMap.empty]], values are kept as they are written.
  */
trait LinkmlYamlDecoder[T] {
  def decode(node: Node, id: Option[Any] = None, prefixes: PrefixMap = PrefixMap.empty): T
}

/** Encodes values of `T` as YAML nodes.
  *
  * Encoding compacts each URI that it can with the [[PrefixMap]]. With the default
  * [[PrefixMap.empty]], values are kept as they are written.
  */
trait LinkmlYamlEncoder[T] {

  /** The node of `x`. Each encoder defines this or [[write]]. */
  def encode(x: T, skipId: Boolean = false, prefixes: PrefixMap = PrefixMap.empty): Node = {
    val builder = new NodeBuilder
    write(x, builder, skipId, prefixes)
    builder.result()
  }

  /** Writes the node of `x` to `out`, without making the node if the encoder can help it. */
  def write(
      x: T,
      out: NodeSink,
      skipId: Boolean = false,
      prefixes: PrefixMap = PrefixMap.empty,
  ): Unit = out.node(encode(x, skipId, prefixes))
}

/** Decodes values of `T` from YAML nodes and encodes them back. */
abstract class LinkmlYamlCodec[T] extends LinkmlYamlDecoder[T], LinkmlYamlEncoder[T]

object LinkmlYamlCodec {
  def decodeError(msg: String, node: Node): Nothing = throw new DecodeError(
    node.pos.foldFast(s"Expected $msg but got:\n$node") { pos =>
      s"Expected $msg at ${pos.start.line}:${pos.start.column} but got:\n${pos.errorMsg}"
    },
    node.pos,
    Some(msg),
  )

  implicit val anythingCodec: LinkmlYamlCodec[LinkmlAny] = new LinkmlYamlCodec[LinkmlAny] {
    override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): LinkmlAny =
      LinkmlAny.apply(node match {
        case s: Node.ScalarNode
            if (if (s.tag == Tag.str) !PlainScalar.needsQuotes(s.value)
                else s.tag != Tag.nullTag) =>
          plainText(s.value)
        case n => NodeYaml.write(n)
      })

    override def encode(x: LinkmlAny, skipId: Boolean, prefixes: PrefixMap): Node = {
      val text = x.toString
      val value =
        if (text.endsWith(YamlWriter.Newline))
          text.substring(0, text.length - YamlWriter.Newline.length)
        else null
      // The reverse of plainText. Document markers only mean something at the top, so they are parsed
      if (
        (value ne null) && !PlainScalar.needsQuotes(value) && !value.startsWith("---") &&
        !value.startsWith("...")
      ) Node.ScalarNode(value)
      else
        NodeParser.parse(text, positions = false) match {
          case Right(n) => n
          case _ => nullNode
        }
    }

    private val nullNode = Node.ScalarNode(null)

    // Values such as subset IRIs repeat often. Racing threads at worst miss a shared text.
    private val texts = new Array[String](4096)

    private def plainText(value: String): String = {
      val i = value.hashCode & (texts.length - 1)
      val known = texts(i)
      if (
        (known ne null) && known.length == value.length + YamlWriter.Newline.length &&
        known.startsWith(value)
      ) known
      else {
        val text = value + YamlWriter.Newline
        texts(i) = text
        text
      }
    }
  }

  implicit val uriOrCurieCodec: LinkmlYamlCodec[UriOrCurie] = new LinkmlYamlCodec[UriOrCurie] {
    override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): UriOrCurie =
      node match {
        case n: Node.ScalarNode if Tag.str eq n.tag => UriOrCurie.expanded(n.value, prefixes)
        case n => decodeError("URI or CURIE string value", n)
      }

    override def encode(x: UriOrCurie, skipId: Boolean, prefixes: PrefixMap): Node =
      StringNode(UriOrCurie.compacted(x, prefixes))

    override def write(x: UriOrCurie, out: NodeSink, skipId: Boolean, prefixes: PrefixMap): Unit =
      out.string(UriOrCurie.compacted(x, prefixes))
  }

  implicit val localizedTextCodec: LinkmlYamlCodec[LocalizedText] =
    new LinkmlYamlCodec[LocalizedText] {
      override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): LocalizedText =
        node match {
          case scalar: Node.ScalarNode if Tag.str eq scalar.tag => new PlainText(scalar.value)
          case mapping: Node.MappingNode =>
            if (mapping.mappings.nonEmpty) {
              new MultilingualText(mapping.mappings.map { kv =>
                kv._1 match {
                  case k: Node.ScalarNode if Tag.str eq k.tag =>
                    kv._2 match {
                      case v: Node.ScalarNode if Tag.str eq v.tag => (k.value, v.value)
                      case v => decodeError("A string in a language specified by the lang tag", v)
                    }
                  case k =>
                    decodeError("A langauge tag string (key of multilingual string mapping)", k)
                }
              })
            } else decodeError("At least one language entry in the language mapping", mapping)
          case other =>
            decodeError("Localized string (plain string or language to string mapping)", other)
        }

      override def encode(x: LocalizedText, skipId: Boolean, prefixes: PrefixMap): Node = x match {
        case plain: PlainText => StringNode(plain.value)
        case lang: MultilingualText =>
          Node.MappingNode(lang.mapping.map(StringNode(_) -> StringNode(_)))
      }

      override def write(
          x: LocalizedText,
          out: NodeSink,
          skipId: Boolean,
          prefixes: PrefixMap,
      ): Unit = x match {
        case plain: PlainText => out.string(plain.value)
        case _ => out.node(encode(x, skipId, prefixes))
      }
    }

  /** One concrete implementation handled by [[LinkmlYamlCodec.typeDesignatorCodec]].
    *
    * @param designatorValue
    *   Value that selects this implementation: the LinkML class name for a `string`-ranged
    *   designator, or the class URI / CURIE for uri-ranged ones.
    * @param cls
    *   Runtime class of the implementation, used to pick the codec when encoding.
    * @param codec
    *   Codec of the implementation.
    * @param aliases
    *   Additional accepted designator values, e.g. the class URI when [[designatorValue]] is the
    *   class name. The alias is kept during decoding, so we can round-trip a designator exactly.
    */
  final case class TypeDesignatorEntry[T](
      designatorValue: String,
      cls: Class[?],
      codec: LinkmlYamlCodec[? <: T],
      aliases: Seq[String] = Seq(),
  )

  /** Codec for an abstract class whose concrete implementations are told apart by a type designator
    * slot (LinkML `designates_type: true`).
    *
    * @see
    *   https://linkml.io/linkml/schemas/type-designators.html
    */
  def typeDesignatorCodec[T](
      designatorField: String,
      entries: Seq[TypeDesignatorEntry[T]],
  ): LinkmlYamlCodec[T] = new LinkmlYamlCodec[T] {
    private val byValue = {
      val m = new java.util.HashMap[String, LinkmlYamlCodec[? <: T]](entries.size << 2, 0.5f)
      for (e <- entries; v <- e.designatorValue +: e.aliases) {
        require(m.put(v, e.codec) eq null, s"Duplicate type designator value '$v'")
      }
      m
    }
    private val byClass = {
      val m = new java.util.HashMap[Class[?], LinkmlYamlCodec[? <: T]](entries.size << 1, 0.5f)
      entries.foreach { e =>
        require(m.put(e.cls, e.codec) eq null, s"Duplicate type designator class '${e.cls}'")
      }
      m
    }

    override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): T = {
      val v = typeDesignatorValue(node, designatorField)
      // A URI or CURIE value is matched by its expansion first, then as it is written
      val expanded = prefixes.expandOrNull(v.value)
      var codec = if (expanded ne null) byValue.get(expanded) else null
      if (codec eq null) codec = byValue.get(v.value)
      if (codec ne null) codec.decode(node, id, prefixes)
      else unknownTypeDesignatorError(v, designatorField)
    }

    override def encode(x: T, skipId: Boolean, prefixes: PrefixMap): Node =
      codecOf(x).asInstanceOf[LinkmlYamlCodec[T]].encode(x, skipId, prefixes)

    override def write(x: T, out: NodeSink, skipId: Boolean, prefixes: PrefixMap): Unit =
      codecOf(x).asInstanceOf[LinkmlYamlCodec[T]].write(x, out, skipId, prefixes)

    private def codecOf(x: T): LinkmlYamlCodec[? <: T] = {
      val codec = byClass.get(x.getClass)
      if (codec eq null) {
        throw new IllegalArgumentException(
          s"No codec registered for class '${x.getClass.getName}'. " +
            "Add a TypeDesignatorEntry for it.",
        )
      }
      codec
    }
  }

  /** Finds the value of the type designator field in a mapping.
    *
    * @throws DecodeError
    *   if the node is not a mapping, has no such field, or the value is not a string
    */
  def typeDesignatorValue(node: Node, designatorField: String): Node.ScalarNode = {
    var designator: Node = null
    node match {
      case n: Node.MappingNode =>
        val mappings = n.mappings
        // Scans keys only. This allocates no key-value tuples.
        val keys = mappings.keysIterator
        while ((designator eq null) && keys.hasNext) {
          keys.next() match {
            case k: Node.ScalarNode if (Tag.str eq k.tag) && k.value == designatorField =>
              designator = mappings(k)
            case _ =>
          }
        }
      case _ =>
    }
    designator match {
      case v: Node.ScalarNode if Tag.str eq v.tag => v
      case null => decodeError(s"map value with type designator field '$designatorField'", node)
      case v => decodeError(s"string value for type designator '$designatorField'", v)
    }
  }

  def unknownTypeDesignatorError(v: Node.ScalarNode, designatorField: String): Nothing =
    decodeError(s"a known value of type designator '$designatorField'", v)

  /** Derives a codec for `T` and the classes nested in it.
    *
    * For an abstract class or trait with [[eu.neverblink.linkml.runtime.typeDesignator]]:
    *   - decoding reads the type designator field and uses the implementation it selects,
    *   - encoding uses the first listed implementation that the value is an instance of.
    *
    * As in LinkML, a mapping may not have keys that match no field of the decoded class, unless the
    * class is annotated with [[eu.neverblink.linkml.runtime.extraSlotsAllowed]], which the Scala
    * generator does when its `extra_slots` metaslot allows extra data. Such keys are ignored when
    * allowed. Otherwise decoding fails on them, including on non-string keys.
    */
  inline def derived[T]: LinkmlYamlCodec[T] = ${ LinkmlYamlCodecImpl.make('{ false }) }

  /** Derives a codec for `T` and the classes nested in it.
    *
    * @param extraSlotsAllowed
    *   Whether a mapping may have keys that match no field of the decoded class, for all classes.
    *   Such keys are ignored when allowed. Otherwise decoding fails on them, including on
    *   non-string keys, unless the class is annotated with
    *   [[eu.neverblink.linkml.runtime.extraSlotsAllowed]].
    */
  inline def derived[T](inline extraSlotsAllowed: Boolean): LinkmlYamlCodec[T] =
    ${ LinkmlYamlCodecImpl.make('extraSlotsAllowed) }

  /** Derives only the decoding half of [[derived]], for a type that is never encoded. */
  inline def derivedDecoder[T]: LinkmlYamlDecoder[T] = ${ LinkmlYamlCodecImpl.makeDecoder }

  /** Derives only the encoding half of [[derived]], for a type that is never decoded. */
  inline def derivedEncoder[T]: LinkmlYamlEncoder[T] = ${ LinkmlYamlCodecImpl.makeEncoder }

  def getFields(n: Node.MappingNode): java.util.HashMap[String, Node] = {
    val m = new java.util.HashMap[String, Node](n.mappings.size << 1, 0.5f)
    n.mappings.foreachEntry { (k, v) =>
      k match {
        case s: Node.ScalarNode if Tag.str eq s.tag => m.put(s.value, v)
        case _ =>
      }
    }
    m
  }

  def getKnownFields(n: Node.MappingNode, tpeName: String): java.util.HashMap[String, Node] = {
    val m = new java.util.HashMap[String, Node](n.mappings.size << 1, 0.5f)
    n.mappings.foreachEntry { (k, v) =>
      k match {
        case s: Node.ScalarNode if Tag.str eq s.tag => m.put(s.value, v)
        case _ => decodeError(s"a known field of '$tpeName'", k)
      }
    }
    m
  }

  /** Writes `value` with the tag that scala-yaml reads from it, as `Node.ScalarNode(value)` does.
    * Not inlined: the encoders call it for many values, so inlining would repeat its code in each
    * place.
    */
  @noinline def writePlain(out: NodeSink, value: String): Unit =
    out.scalar(value, Tag.resolveTag(value))

  /** Whether a field holds a value other than its default. Not inlined, like [[writePlain]]. */
  @noinline def differs(value: Any, default: Any): Boolean = value != default

  /** Whether the decoded value of a `@required` field is `None` or an empty collection. */
  def isEmptyValue(value: Any): Boolean = value match {
    case o: Option[?] => o.isEmpty
    case i: Iterable[?] => i.isEmpty
    case _ => false
  }

  def unknownFieldError(
      n: Node,
      kvs: java.util.HashMap[String, Node],
      tpeName: String,
  ): Nothing = decodeError(
    s"a known field of '$tpeName'",
    n.asInstanceOf[Node.MappingNode].mappings.keys
      .find(k => kvs.containsKey(k.asInstanceOf[Node.ScalarNode].value)).get,
  )

  /** Checks that each value of a compact dict is a map or null. Rejects a bare value, which only
    * the simple dict form allows.
    */
  def checkCompactDict(node: Node): Unit = node match {
    case n: Node.MappingNode =>
      val values = n.mappings.valuesIterator
      while (values.hasNext) {
        values.next() match {
          case _: Node.MappingNode =>
          case v: Node.ScalarNode if Tag.nullTag eq v.tag =>
          case v => decodeError("map or null value", v)
        }
      }
    case _ =>
  }

  /** Writes each bare value of a compact dict as a map with one field, `valueName`. A value is bare
    * when it is not a map or null.
    */
  final class BareValues(out: NodeSink, valueName: String) extends NodeSink {
    // 1 inside the dict, where keys and values take turns
    private var depth = 0
    private var dict = false
    private var atKey = true
    private var wrapped = false

    override def mappingStart(): Unit = {
      if (depth == 0) dict = true
      depth += 1
      out.mappingStart()
    }

    override def sequenceStart(): Unit = {
      if (depth == 1 && dict && !atKey) wrap()
      depth += 1
      out.sequenceStart()
    }

    override def mappingEnd(): Unit = {
      out.mappingEnd()
      ended()
    }

    override def sequenceEnd(): Unit = {
      out.sequenceEnd()
      ended()
    }

    override def scalar(value: String, tag: Tag): Unit =
      if (depth == 1 && dict) {
        if (atKey) atKey = false
        else {
          if (Tag.nullTag ne tag) wrap()
          atKey = true
        }
        out.scalar(value, tag)
        if (wrapped) unwrap()
      } else out.scalar(value, tag)

    private def ended(): Unit = {
      depth -= 1
      if (depth == 1 && dict) {
        atKey = !atKey
        if (wrapped) unwrap()
      }
    }

    private def wrap(): Unit = {
      out.mappingStart()
      writePlain(out, valueName)
      wrapped = true
    }

    private def unwrap(): Unit = {
      out.mappingEnd()
      wrapped = false
    }
  }
}

private object LinkmlYamlCodecImpl {
  def make[T: Type](extraSlotsAllowed: Expr[Boolean])(using Quotes): Expr[LinkmlYamlCodec[T]] =
    new LinkmlYamlCodecImpl(extraSlotsAllowed.valueOrAbort).make[T]

  def makeDecoder[T: Type](using Quotes): Expr[LinkmlYamlDecoder[T]] =
    new LinkmlYamlCodecImpl(false).makeDecoder[T]

  def makeEncoder[T: Type](using Quotes): Expr[LinkmlYamlEncoder[T]] =
    new LinkmlYamlCodecImpl(false).makeEncoder[T]
}

/** @param extraSlotsAllowed
  *   Whether all classes allow extra slots, not only the ones annotated with `@extraSlotsAllowed`.
  */
private class LinkmlYamlCodecImpl(extraSlotsAllowed: Boolean)(using Quotes) extends MacroUtils {
  import quotes.reflect._

  def make[T: Type]: Expr[LinkmlYamlCodec[T]] = {
    val rootTpe = root[T]
    withDefs('{
      new LinkmlYamlCodec[T] {
        def decode(node: Node, id: Option[Any], prefixes: PrefixMap): T =
          ${ genDecode[T](rootTpe, 'node, 'id, 'prefixes) }

        override def write(x: T, out: NodeSink, skipId: Boolean, prefixes: PrefixMap): Unit =
          ${ genWrite[T](rootTpe, 'x, 'out, 'skipId, 'prefixes) }
      }
    })
  }

  def makeDecoder[T: Type]: Expr[LinkmlYamlDecoder[T]] = {
    val rootTpe = root[T]
    withDefs('{
      new LinkmlYamlDecoder[T] {
        def decode(node: Node, id: Option[Any], prefixes: PrefixMap): T =
          ${ genDecode[T](rootTpe, 'node, 'id, 'prefixes) }
      }
    })
  }

  def makeEncoder[T: Type]: Expr[LinkmlYamlEncoder[T]] = {
    val rootTpe = root[T]
    withDefs('{
      new LinkmlYamlEncoder[T] {
        override def write(x: T, out: NodeSink, skipId: Boolean, prefixes: PrefixMap): Unit =
          ${ genWrite[T](rootTpe, 'x, 'out, 'skipId, 'prefixes) }
      }
    })
  }

  /** The type to derive for, which the implicit search must not find, as that would be the value
    * being defined.
    */
  private def root[T: Type]: TypeRepr = {
    val rootTpe = TypeRepr.of[T].dealias
    decoders.put(rootTpe, None)
    encoders.put(rootTpe, None)
    rootTpe
  }

  /** The codec with the methods and values that it calls in front of it. */
  private def withDefs[C](codec: Expr[C]): Expr[C] =
    // report.info(s"Generated Yaml codec:\n${codec.show}", Position.ofMacroExpansion)
    Block(defs.toList, codec.asTerm).asExpr.asInstanceOf[Expr[C]]

  private def genDecode[T: Type](
      tpe: TypeRepr,
      node: Expr[Node],
      id: Expr[Option[Any]],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[T] = {
    val implDecoder = findImplicitDecoder(tpe)
    if (implDecoder.isDefined) {
      '{
        ${ implDecoder.get.asInstanceOf[Expr[LinkmlYamlDecoder[T]]] }.decode($node, $id, $prefixes)
      }
    } else if (isUnion(tpe)) withDecoderFor(tpe, node, id, prefixes) { (node, id, prefixes) =>
      genDecodeUnion[T](tpe, node, id, prefixes)
    }
    else if (tpe =:= stringTpe) withDecoderFor(tpe, node, id, prefixes) { (node, _, _) =>
      '{
        $node match {
          case n: Node.ScalarNode
              if (Tag.str eq n.tag) || (Tag.int eq n.tag) || (Tag.float eq n.tag) || (Tag.boolean eq n.tag) =>
            n.value
          case n => LinkmlYamlCodec.decodeError("string value", n)
        }
      }
    }
    else if (tpe =:= intTpe) withDecoderFor(tpe, node, id, prefixes) { (node, _, _) =>
      '{
        $node match {
          case n: Node.ScalarNode if Tag.int eq n.tag =>
            try java.lang.Integer.parseInt(n.value)
            catch {
              case _: NumberFormatException =>
                LinkmlYamlCodec.decodeError("32-bit signed integer number value", n)
            }
          case n => LinkmlYamlCodec.decodeError("32-bit signed integer number value", n)
        }
      }
    }
    else if (tpe =:= doubleTpe) withDecoderFor(tpe, node, id, prefixes) { (node, _, _) =>
      '{
        $node match {
          case n: Node.ScalarNode if (Tag.int eq n.tag) || (Tag.float eq n.tag) =>
            try {
              val value = java.lang.Double.parseDouble(n.value)
              if (!java.lang.Double.isFinite(value))
                LinkmlYamlCodec.decodeError("finite double number value", n)
              value
            } catch {
              case _: NumberFormatException =>
                LinkmlYamlCodec.decodeError("double number value", n)
            }
          case n => LinkmlYamlCodec.decodeError("double number value", n)
        }
      }
    }
    else if (tpe =:= booleanTpe) withDecoderFor(tpe, node, id, prefixes) { (node, _, _) =>
      '{
        $node match {
          case n: Node.ScalarNode if Tag.boolean eq n.tag =>
            java.lang.Boolean.parseBoolean(n.value)
          case n => LinkmlYamlCodec.decodeError("boolean value", n)
        }
      }
    }
    else if (tpe <:< optionOfWildcardTpe) withDecoderFor(tpe, node, id, prefixes) {
      (node, id, prefixes) =>
        val tpe1 = typeArg1(tpe)
        tpe1.asType match {
          case '[t1] =>
            '{
              if (Tag.nullTag eq $node.tag) None
              else new Some(${ genDecode[t1](tpe1, node, id, prefixes) })
            }
        }
    }
    else if (tpe <:< seqOfWildcardTpe) withDecoderFor(tpe, node, id, prefixes) {
      (node, id, prefixes) =>
        val tpe1 = typeArg1(tpe)
        tpe1.asType match {
          case '[t1] =>
            '{
              $node match {
                case n: Node.SequenceNode =>
                  n.nodes.map(en => ${ genDecode[t1](tpe1, 'en, id, prefixes) })
                case n: Node.ScalarNode =>
                  if (Tag.nullTag eq n.tag) Seq.empty
                  else Seq(${ genDecode[t1](tpe1, node, id, prefixes) })
                case n => LinkmlYamlCodec.decodeError("sequence or null value", n)
              }
            }
        }
    }
    else if (tpe <:< mapOfWildcardsTpe) withDecoderFor(tpe, node, id, prefixes) {
      (node, _, prefixes) =>
        val tpe1 = typeArg1(tpe)
        val tpe2 = typeArg2(tpe)
        tpe1.asType match {
          case '[t1] =>
            tpe2.asType match {
              case '[t2] =>
                '{
                  $node match {
                    case n: Node.MappingNode =>
                      n.mappings.foldLeft(VectorMap.newBuilder[t1, t2]) { (acc, kv) =>
                        val k = kv._1
                        val v = kv._2
                        val vId = ${ genDecode[t1](tpe1, 'k, '{ None }, prefixes) }
                        acc.addOne(
                          (vId, ${ genDecode[t2](tpe2, 'v, '{ new Some(vId) }, prefixes) }),
                        )
                      }.result().asInstanceOf[Map[t1, t2]]
                    case n: Node.ScalarNode if Tag.nullTag eq n.tag => Map.empty
                    case n => LinkmlYamlCodec.decodeError("map or null value", n)
                  }
                }
            }
        }
    }
    else if (isAbstractClassOrTraitOrEnum(tpe)) withDecoderFor(tpe, node, id, prefixes) {
      (node, id, prefixes) =>
        getTypeDesignator(tpe) match {
          case Some(td) => genDecodeTypeDesignator[T](td, node, id, prefixes)
          case _ => genDecodeEnum[T](tpe, node)
        }
    }
    else
      withDecoderFor(tpe, node, id, prefixes) { (node, id, prefixes) =>
        genDecodeNonAbstractClass(tpe, node, id, prefixes)
      }
  }.asInstanceOf[Expr[T]]

  private def genDecodeEnum[T: Type](tpe: TypeRepr, node: Expr[Node])(using Quotes): Expr[T] = {
    val m = withEnumMapFor[T](tpe)
    '{
      $node match {
        case n: Node.ScalarNode if Tag.str eq n.tag =>
          val v = $m.get(n.value)
          if (v != null) v
          else LinkmlYamlCodec.decodeError("enumeration string value", n)
        case n => LinkmlYamlCodec.decodeError("enumeration string value", n)
      }
    }
  }

  private def genWrite[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      out: Expr[NodeSink],
      skipId: Expr[Boolean],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[Unit] = {
    val implEncoder = findImplicitEncoder(tpe)
    if (implEncoder.isDefined) {
      '{
        ${ implEncoder.get.asInstanceOf[Expr[LinkmlYamlEncoder[T]]] }
          .write($x, $out, $skipId, $prefixes)
      }
    } else if (isUnion(tpe)) withEncoderFor(tpe, x, out, skipId, prefixes) {
      (x, out, skipId, prefixes) => genWriteUnion[T](tpe, x, out, skipId, prefixes)
    }
    else if (tpe =:= stringTpe) withEncoderFor(tpe, x, out, skipId, prefixes) { (x, out, _, _) =>
      '{ $out.string(${ x.asInstanceOf[Expr[String]] }) }
    }
    else if (tpe =:= doubleTpe) withEncoderFor(tpe, x, out, skipId, prefixes) { (x, out, _, _) =>
      '{
        val value = ${ x.asInstanceOf[Expr[Double]] }
        require(java.lang.Double.isFinite(value), "Expected finite double number value")
        LinkmlYamlCodec.writePlain($out, value.toString)
      }
    }
    else if (tpe =:= intTpe || tpe =:= booleanTpe) withEncoderFor(tpe, x, out, skipId, prefixes) {
      (x, out, _, _) =>
        '{ LinkmlYamlCodec.writePlain($out, $x.toString) }
    }
    else if (tpe <:< optionOfWildcardTpe) withEncoderFor(tpe, x, out, skipId, prefixes) {
      (x, out, skipId, prefixes) =>
        val tpe1 = typeArg1(tpe)
        tpe1.asType match {
          case '[t1] =>
            val opt = x.asInstanceOf[Expr[Option[t1]]]
            '{
              if ($opt ne None) ${ genWrite[t1](tpe1, '{ $opt.get }, out, skipId, prefixes) }
              else $out.scalar(null, Tag.nullTag)
            }
        }
    }
    else if (tpe <:< seqOfWildcardTpe) withEncoderFor(tpe, x, out, skipId, prefixes) {
      (x, out, skipId, prefixes) =>
        val tpe1 = typeArg1(tpe)
        tpe1.asType match {
          case '[t1] =>
            val seq = x.asInstanceOf[Expr[Seq[t1]]]
            '{
              $out.sequenceStart()
              val it = $seq.iterator
              while (it.hasNext) {
                val e = it.next()
                ${ genWrite[t1](tpe1, 'e, out, skipId, prefixes) }
              }
              $out.sequenceEnd()
            }
        }
    }
    else if (tpe <:< mapOfWildcardsTpe) withEncoderFor(tpe, x, out, skipId, prefixes) {
      (x, out, skipId, prefixes) =>
        val tpe1 = typeArg1(tpe)
        val tpe2 = typeArg2(tpe)
        tpe1.asType match {
          case '[t1] =>
            tpe2.asType match {
              case '[t2] =>
                val map = x.asInstanceOf[Expr[Map[t1, t2]]]
                '{
                  $out.mappingStart()
                  $map.foreachEntry { (k, v) =>
                    ${ genWrite[t1](tpe1, 'k, out, skipId, prefixes) }
                    ${ genWrite[t2](tpe2, 'v, out, skipId, prefixes) }
                  }
                  $out.mappingEnd()
                }
            }
        }
    }
    else if (isAbstractClassOrTraitOrEnum(tpe)) withEncoderFor(tpe, x, out, skipId, prefixes) {
      (x, out, skipId, prefixes) =>
        getTypeDesignator(tpe) match {
          case Some(td) =>
            genWriteFirstMatching[T](tpe, td.members.map(_._1), x, out, skipId, prefixes)
          case _ =>
            val m = withReverseEnumMapFor[T](tpe)
            '{ $out.string($m.get($x)) }
        }
    }
    else
      withEncoderFor(tpe, x, out, skipId, prefixes) { (x, out, skipId, prefixes) =>
        genWriteNonAbstractClass(tpe, x, out, skipId, prefixes)
      }
  }

  private def genGetFields(
      n: Expr[Node.MappingNode],
      tpeName: Expr[String],
      rejectUnknownFields: Boolean,
  )(using Quotes): Expr[java.util.HashMap[String, Node]] =
    if (rejectUnknownFields) '{ LinkmlYamlCodec.getKnownFields($n, $tpeName) }
    else '{ LinkmlYamlCodec.getFields($n) }

  private def isUnion(tpe: TypeRepr): Boolean = tpe.dealias match {
    case _: OrType => true
    case _ => false
  }

  /** Members of a union type (LinkML `union_of`), flattened and in declaration order. */
  private def unionMembers(tpe: TypeRepr): List[TypeRepr] = {
    val members = new mutable.ListBuffer[TypeRepr]
    val seen = new mutable.HashSet[TypeRepr]

    def addMembers(t: TypeRepr): Unit = t.dealias match {
      case OrType(left, right) =>
        addMembers(left)
        addMembers(right)
      case other => if (seen.add(other)) members.addOne(other)
    }

    addMembers(tpe)
    members.toList
  }

  /** Decode the first union member that accepts the node, trying them in declaration order. Unlike
    * a plain `String`, a `String` member only accepts string scalars, so that e.g. `42` decodes to
    * the `Int` member of `String | Int` and `true` is rejected.
    */
  private def genDecodeUnion[T: Type](
      tpe: TypeRepr,
      node: Expr[Node],
      id: Expr[Option[Any]],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[T] = {
    val members = unionMembers(tpe)
    val expected = Expr(s"value of one of the types: ${members.map(_.show).mkString(", ")}")
    members.foldRight('{ LinkmlYamlCodec.decodeError($expected, $node) }: Expr[T]) {
      (mTpe, orElse) =>
        mTpe.asType match {
          case '[m] =>
            if (mTpe =:= stringTpe) '{
              $node match {
                case n: Node.ScalarNode if Tag.str eq n.tag => n.value.asInstanceOf[T]
                case _ => $orElse
              }
            }
            else
              '{
                try ${ genDecode[m](mTpe, node, id, prefixes) }.asInstanceOf[T]
                catch { case _: DecodeError => $orElse }
              }
        }
    }
  }

  /** Write a union value with the codec of the first member its runtime class matches. */
  private def genWriteUnion[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      out: Expr[NodeSink],
      skipId: Expr[Boolean],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[Unit] =
    genWriteFirstMatching[T](tpe, unionMembers(tpe), x, out, skipId, prefixes)

  /** Decode a class with [[eu.neverblink.linkml.runtime.typeDesignator]]. The value of the
    * designator field selects the implementation.
    *
    * The value is first expanded with `prefixes`, and the expansion is matched, so a URI written as
    * a CURIE with any prefix for its namespace selects the implementation of that URI. If the value
    * can't be expanded, or the expansion selects nothing, the value is matched as it is written,
    * such as a class name or a CURIE.
    *
    * The values are matched as string literals. This compiles to a switch on their hash codes, not
    * to a chain of comparisons.
    */
  private def genDecodeTypeDesignator[T: Type](
      td: TypeDesignatorInfo,
      node: Expr[Node],
      id: Expr[Option[Any]],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[T] = {
    val slot = Expr(td.slot)
    // The index of the member that a value selects, or -1 if it selects none
    def genIndexOf(s: Expr[String])(using Quotes): Expr[Int] = {
      var i = -1
      val cases = td.members.map { member =>
        i += 1
        val pattern = member._2.map(v => Literal(StringConstant(v))) match {
          case p :: Nil => p
          case ps => Alternatives(ps)
        }
        CaseDef(pattern, None, Literal(IntConstant(i)))
      }
      Match(s.asTerm, cases :+ CaseDef(Wildcard(), None, Literal(IntConstant(-1))))
        .asExpr.asInstanceOf[Expr[Int]]
    }
    '{
      val v = LinkmlYamlCodec.typeDesignatorValue($node, $slot)
      val expanded = $prefixes.expandOrNull(v.value)
      var index = if (expanded ne null) ${ genIndexOf('expanded) } else -1
      if (index < 0) index = ${ genIndexOf('{ v.value }) }
      ${
        var i = -1
        val cases = td.members.map { member =>
          i += 1
          val mTpe = member._1
          mTpe.asType match {
            case '[m] =>
              CaseDef(
                Literal(IntConstant(i)),
                None,
                genDecode[m](mTpe, node, id, prefixes).asTerm,
              )
          }
        }
        val unknown =
          CaseDef(
            Wildcard(),
            None,
            '{ LinkmlYamlCodec.unknownTypeDesignatorError(v, $slot) }.asTerm,
          )
        Match('index.asTerm, cases :+ unknown).asExpr.asInstanceOf[Expr[T]]
      }
    }
  }

  /** Write a value with the codec of the first given type that the value is an instance of. */
  private def genWriteFirstMatching[T: Type](
      tpe: TypeRepr,
      members: List[TypeRepr],
      x: Expr[T],
      out: Expr[NodeSink],
      skipId: Expr[Boolean],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[Unit] = {
    val tpeName = Expr(tpe.show)
    members.foldRight('{
      throw new IllegalArgumentException(
        s"Value '${$x}' of class '${$x.getClass.getName}' is not a member of '${$tpeName}'",
      )
    }: Expr[Unit]) { (mTpe, orElse) =>
      mTpe.asType match {
        case '[m] =>
          '{
            if ($x.isInstanceOf[m]) ${
              genWrite[m](mTpe, '{ $x.asInstanceOf[m] }, out, skipId, prefixes)
            }
            else $orElse
          }
      }
    }
  }

  /** Make an id of type `tpe`, which is `UriOrCurie` or one of its subtypes, from a key that is a
    * string or a `UriOrCurie`. `'[UriOrCurie]` also matches the subtypes, so they are checked here.
    * Only a `UriOrCurie` id is expanded with `prefixes`. An id of type `Uri` or `Curie` is kept as
    * written, like other fields of these types. A key that is a `UriOrCurie` is already expanded.
    */
  private def genUriOrCurie(tpe: TypeRepr, s: Expr[Any], prefixes: Expr[PrefixMap])(using
      Quotes,
  ): Expr[UriOrCurie] =
    tpe.asType match {
      case '[Uri] =>
        '{
          $s match {
            case u: Uri => u
            case x: UriOrCurie => new Uri(x.original)
            case _ => new Uri($s.toString)
          }
        }
      case '[Curie] =>
        '{
          $s match {
            case c: Curie => c
            case x: UriOrCurie => new Curie(x.original)
            case _ => new Curie($s.toString)
          }
        }
      case _ =>
        '{
          $s match {
            case u: UriOrCurie => u
            case _ => UriOrCurie.expanded($s.toString, $prefixes)
          }
        }
    }

  /** Name of the `@value` field of the objects in a `@compactDict` field, or null if there is none.
    * The codec of such objects reads and writes them as bare values too, which a compact dict
    * doesn't allow.
    */
  private def compactDictValueName(fieldInfo: FieldInfo): String = {
    val tpe = fieldInfo.resolvedTpe
    if (fieldInfo.kind == FieldKind.CompactDict && tpe <:< mapOfWildcardsTpe) {
      val vTpe = typeArg2(tpe)
      if (!isUnion(vTpe) && isNonAbstractClass(vTpe)) {
        getClassInfo(vTpe).fields.find(_.kind == FieldKind.Value).mapFast(_.mappedName).orNullFast
      } else null
    } else null
  }

  private def genDecodeField[T: Type](
      fieldInfo: FieldInfo,
      node: Expr[Node],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[T] = {
    val decoded = genDecode[T](fieldInfo.resolvedTpe, node, '{ None }, prefixes)
    if (compactDictValueName(fieldInfo) eq null) decoded
    else '{ LinkmlYamlCodec.checkCompactDict($node); $decoded }
  }

  private def genWriteField[T: Type](
      fieldInfo: FieldInfo,
      x: Expr[T],
      out: Expr[NodeSink],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[Unit] = {
    val kind = fieldInfo.kind
    // The objects in a dict get their key from the dict, so they don't repeat it
    val skipId = Expr(kind == FieldKind.SimpleDict || kind == FieldKind.CompactDict)
    val valueName = compactDictValueName(fieldInfo)
    if (valueName eq null) genWrite[T](fieldInfo.resolvedTpe, x, out, skipId, prefixes)
    else
      '{
        val bare = new LinkmlYamlCodec.BareValues($out, ${ Expr(valueName) })
        ${ genWrite[T](fieldInfo.resolvedTpe, x, 'bare, skipId, prefixes) }
      }
  }

  /** Write the key of a field, with the tag that scala-yaml reads from it. */
  private def genWriteKey(out: Expr[NodeSink], name: String)(using Quotes): Expr[Unit] =
    if (Tag.resolveTag(name) eq Tag.str) '{ $out.string(${ Expr(name) }) }
    else '{ LinkmlYamlCodec.writePlain($out, ${ Expr(name) }) }

  private def genDecodeNonAbstractClass[T: Type](
      tpe: TypeRepr,
      node: Expr[Node],
      id: Expr[Option[Any]],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[T] = {
    lazy val tpeName = Expr(tpe.show)
    val classInfo = getClassInfo(tpe)
    val fields = classInfo.fields
    val rejectUnknownFields = !(extraSlotsAllowed || classInfo.allowsExtraSlots)

    def genDecodeFields(kvs: Expr[java.util.HashMap[String, Node]])(using Quotes): Expr[T] = {
      val readBlock = new mutable.ListBuffer[Statement]
      val valDefs = new mutable.ArrayBuffer[ValDef](fields.size)
      fields.foreach { fieldInfo =>
        val fTpe = fieldInfo.resolvedTpe
        fTpe.asType match
          case '[ft] =>
            val mappedName = Expr(fieldInfo.mappedName)
            val sym = symbol(s"_${fieldInfo.mappedName}", fTpe, Flags.Mutable)
            val defaultVal = fieldInfo.defaultValue.getOrElseFast('{ null.asInstanceOf[ft] }.asTerm)
            val valVal =
              if (fieldInfo.kind == FieldKind.Id) {
                val ftName = Expr(fTpe.show)
                val kTpe = fieldInfo.resolvedTpe
                (kTpe.asType match {
                  case '[UriOrCurie] =>
                    '{
                      $id match {
                        case Some(s) =>
                          s match {
                            // The key belongs to the enclosing object, so its prefixes are used
                            case _: String | _: UriOrCurie => ${ genUriOrCurie(kTpe, 's, prefixes) }
                            case _ =>
                              LinkmlYamlCodec.decodeError(
                                s"value of type '${$ftName}' for id field '${$mappedName}'",
                                $node,
                              )
                          }
                        case _ => ${ defaultVal.asExpr }
                      }
                    }
                  case _ =>
                    '{
                      $id match {
                        case Some(s: ft) => s
                        case None => ${ defaultVal.asExpr }
                        case _ =>
                          LinkmlYamlCodec.decodeError(
                            s"value of type '${$ftName}' for id field '${$mappedName}'",
                            $node,
                          )
                      }
                    }
                }).asTerm
              } else defaultVal
            val valDef = ValDef(sym, new Some(valVal.changeOwner(sym)))
            valDefs.addOne(valDef)
            readBlock.addOne(valDef)
            readBlock.addOne('{
              (if ($kvs ne null) {
                 // Taking known fields out leaves only unknown ones, to be rejected after the loop
                 ${
                   if (rejectUnknownFields) '{ $kvs.remove($mappedName) }
                   else '{ $kvs.get($mappedName) }
                 }
               } else null) match {
                case null =>
                  ${
                    if (fieldInfo.defaultValue.isEmpty || fieldInfo.required) {
                      if (fieldInfo.kind == FieldKind.Id) {
                        '{
                          if ($id.isEmpty) {
                            LinkmlYamlCodec.decodeError(
                              s"required field '${$mappedName}' of '${$tpeName}'",
                              $node,
                            )
                          }
                        }
                      } else {
                        '{
                          LinkmlYamlCodec.decodeError(
                            s"required field '${$mappedName}' of '${$tpeName}'",
                            $node,
                          )
                        }
                      }
                    } else {
                      '{}
                    }
                  }
                case v =>
                  ${
                    val assign =
                      Assign(
                        Ref(valDef.symbol),
                        genDecodeField[ft](fieldInfo, 'v, prefixes).asTerm,
                      ).asExpr
                    // A class inlined in a dict has its id written twice: as the enclosing key and,
                    // optionally, as a field of its own body. We raise an error if the two disagree.
                    if (fieldInfo.kind == FieldKind.Id) {
                      val fromBody = genDecode[ft](fTpe, 'v, '{ None }, prefixes)
                      val fromKey = Ref(valDef.symbol).asExpr
                      '{
                        if ($id.isDefined && $fromBody != $fromKey) {
                          LinkmlYamlCodec.decodeError(
                            s"field '${$mappedName}' of '${$tpeName}' to match the enclosing key '${$id.get}'",
                            v,
                          )
                        }
                        $assign
                      }
                    } else if (fieldInfo.required) {
                      val decoded = Ref(valDef.symbol).asExpr
                      '{
                        $assign
                        if (LinkmlYamlCodec.isEmptyValue($decoded)) {
                          LinkmlYamlCodec.decodeError(
                            s"required field '${$mappedName}' of '${$tpeName}'",
                            $node,
                          )
                        }
                      }
                    } else assign
                  }
              }
            }.asTerm.changeOwner(Symbol.spliceOwner))
      }

      if (rejectUnknownFields) {
        readBlock.addOne('{
          if (($kvs ne null) && ! $kvs.isEmpty)
            LinkmlYamlCodec.unknownFieldError($node, $kvs, $tpeName)
        }.asTerm.changeOwner(Symbol.spliceOwner))
      }
      var index = -1
      val construct =
        classInfo.genNew(classInfo.paramLists.map(_.foldLeft(new mutable.ListBuffer[Term]) {
          (params, _) =>
            index += 1
            params.addOne(Ref(valDefs(index).symbol))
        }.toList))
      Block(readBlock.result(), construct).asExpr.asInstanceOf[Expr[T]]
    }

    if (classInfo.isFlattened) {
      val fieldInfo = fields.head
      val fTpe = fieldInfo.resolvedTpe
      fTpe.asType match {
        case '[ft] =>
          classInfo.genNew(List(List(genDecodeField[ft](fieldInfo, node, prefixes).asTerm))).asExpr
      }
    } else {
      val valFieldInfoIndex = fields.indexWhere(_.kind == FieldKind.Value)
      val idFieldInfoIndex = fields.indexWhere(_.kind == FieldKind.Id)
      if (
        (valFieldInfoIndex | idFieldInfoIndex) >= 0 &&
        fields.forall(x =>
          x.kind == FieldKind.Value || x.kind == FieldKind.Id || x.defaultValue.isDefined,
        )
      ) {
        val vTpe = fields(valFieldInfoIndex).resolvedTpe
        vTpe.asType match {
          case '[vt] =>
            '{
              $id match {
                case Some(s) =>
                  $node match {
                    case n: Node.MappingNode =>
                      val kvs = ${ genGetFields('n, tpeName, rejectUnknownFields) }
                      ${ genDecodeFields('kvs) }
                    // Anything that is not a map is the SimpleDict form, where the node only has
                    // the '@value' field set. It may be a sequence, since the primary value slot
                    // can be multivalued.
                    case _ =>
                      ${
                        var index = -1
                        classInfo.genNew(
                          classInfo.paramLists.map(_.foldLeft(new mutable.ListBuffer[Term]) {
                            (params, _) =>
                              index += 1
                              params.addOne(
                                if (index == idFieldInfoIndex) {
                                  val field = fields(idFieldInfoIndex)
                                  val mappedName = Expr(field.mappedName)
                                  val kTpe = field.resolvedTpe
                                  (kTpe.asType match {
                                    case '[UriOrCurie] => genUriOrCurie(kTpe, 's, prefixes)
                                    case '[kt] =>
                                      '{
                                        s match {
                                          case value: kt => value
                                          case _ =>
                                            LinkmlYamlCodec.decodeError(
                                              s"value of type '${$tpeName}' for id field '${$mappedName}'",
                                              $node,
                                            )
                                        }
                                      }
                                  }).asTerm
                                } else if (index == valFieldInfoIndex) {
                                  genDecode[vt](vTpe, node, '{ None }, prefixes).asTerm
                                } else fields(index).defaultValue.get,
                              )
                          }.toList),
                        ).asExpr
                      }
                  }
                case _ =>
                  val kvs = $node match {
                    case n: Node.MappingNode => ${ genGetFields('n, tpeName, rejectUnknownFields) }
                    case n: Node.ScalarNode if Tag.nullTag eq n.tag => null
                    case n => LinkmlYamlCodec.decodeError("map or null value", n)
                  }
                  ${ genDecodeFields('kvs) }
              }
            }
        }
      } else {
        '{
          val kvs = $node match {
            case n: Node.MappingNode => ${ genGetFields('n, tpeName, rejectUnknownFields) }
            case n: Node.ScalarNode if Tag.nullTag eq n.tag => null
            case n => LinkmlYamlCodec.decodeError("map or null value", n)
          }
          ${ genDecodeFields('kvs) }
        }
      }
    }
  }.asInstanceOf[Expr[T]]

  private def genWriteNonAbstractClass[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      out: Expr[NodeSink],
      skipId: Expr[Boolean],
      prefixes: Expr[PrefixMap],
  )(using Quotes): Expr[Unit] = {
    val classInfo = getClassInfo(tpe)
    val fields = classInfo.fields

    def genWriteFields(using Quotes): Expr[Unit] = {
      Block(
        fields.map { fieldInfo =>
          val fTpe = fieldInfo.resolvedTpe
          val getter = Select(x.asTerm, fieldInfo.getterOrField).asExpr
          (fTpe.asType match {
            case '[ft] =>
              val key = genWriteKey(out, fieldInfo.mappedName)
              val writeVal =
                genWriteField[ft](fieldInfo, getter.asInstanceOf[Expr[ft]], out, prefixes)
              fieldInfo.defaultValue match {
                // '@serializeDefault' fields carry a meaningful default (e.g. from 'ifabsent'),
                // so they are written out even when they still hold it.
                case Some(d) if !fieldInfo.serializeDefault =>
                  '{
                    if (LinkmlYamlCodec.differs($getter, ${ d.asExpr })) {
                      $key
                      $writeVal
                    }
                  }
                case _ =>
                  if (fieldInfo.kind == FieldKind.Id) '{
                    if (! $skipId) {
                      $key
                      $writeVal
                    }
                  }
                  else '{ $key; $writeVal }
              }
          }).asTerm
        },
        '{}.asTerm,
      ).asExpr.asInstanceOf[Expr[Unit]]
    }

    // Runs 'clear' when a field other than the id and the value doesn't hold its default. The
    // checks are separate statements, not one '&&' chain, so that classes with many fields don't
    // overflow the compiler's stack.
    def genCheckDefaults(holds: Expr[Boolean], clear: Expr[Unit])(using Quotes): Expr[Unit] = {
      val checks = new mutable.ListBuffer[Statement]
      fields.foreach { fieldInfo =>
        if (fieldInfo.kind != FieldKind.Id && fieldInfo.kind != FieldKind.Value) {
          val getter = Select(x.asTerm, fieldInfo.getterOrField).asExpr
          val d = fieldInfo.defaultValue.get.asExpr
          checks.addOne('{ if ($holds && LinkmlYamlCodec.differs($getter, $d)) $clear }.asTerm)
        }
      }
      Block(checks.toList, '{}.asTerm).asExpr.asInstanceOf[Expr[Unit]]
    }

    if (classInfo.isFlattened) {
      val fieldInfo = fields.head
      val fTpe = fieldInfo.resolvedTpe
      val getter = Select(x.asTerm, fieldInfo.getterOrField).asExpr
      fTpe.asType match {
        case '[ft] => genWriteField[ft](fieldInfo, getter.asInstanceOf[Expr[ft]], out, prefixes)
      }
    } else if (
      fields.exists(_.kind == FieldKind.Id) &&
      fields.exists(f =>
        // The LinkML spec allows a multivalued primary value, but LinkML-Py only reads a
        // collapsed sequence since 1.10.0, and its own dumper writes the full form anyway.
        // Keep the full form for clarity.
        f.kind == FieldKind.Value && !isCollectionTpe(f.resolvedTpe),
      ) &&
      // A '@serializeDefault' field must always be written, so the class cannot collapse to the
      // compact (bare value) form. Decoding of that form stays supported either way.
      fields.forall(x =>
        x.kind == FieldKind.Id || x.kind == FieldKind.Value ||
          (x.defaultValue.isDefined && !x.serializeDefault),
      )
    ) {
      val fieldInfo = fields.find(_.kind == FieldKind.Value).get
      val fTpe = fieldInfo.resolvedTpe
      val getter = Select(x.asTerm, fieldInfo.getterOrField).asExpr
      val fSkipId =
        Expr(fieldInfo.kind == FieldKind.SimpleDict || fieldInfo.kind == FieldKind.CompactDict)
      fTpe.asType match {
        case '[ft] =>
          '{
            def fullForm(): Unit = {
              $out.mappingStart()
              ${ genWriteFields }
              $out.mappingEnd()
            }
            // The compact form leaves out the other fields, so it is used only when each of them
            // still holds its default value.
            var holdsDefaults = $skipId
            ${ genCheckDefaults('holdsDefaults, '{ holdsDefaults = false }) }
            if (holdsDefaults) {
              val builder = new NodeBuilder
              ${ genWrite[ft](fTpe, getter.asInstanceOf[Expr[ft]], 'builder, fSkipId, prefixes) }
              val collapsed = builder.result()
              // A map in the collapsed position cannot be distinguished from the full form when
              // decoding (both are an object). So, for this case we always keep the full form.
              if (collapsed.isInstanceOf[Node.MappingNode]) fullForm() else $out.node(collapsed)
            } else fullForm()
          }
      }
    } else {
      '{
        $out.mappingStart()
        ${ genWriteFields }
        $out.mappingEnd()
      }
    }
  }

  private def withDecoderFor[T: Type](
      tpe: TypeRepr,
      node: Expr[Node],
      id: Expr[Option[Any]],
      prefixes: Expr[PrefixMap],
  )(
      f: (Expr[Node], Expr[Option[Any]], Expr[PrefixMap]) => Expr[T],
  ): Expr[T] =
    Apply(
      decodeRefs.getOrElse(
        tpe, {
          val sym = Symbol.newMethod(
            Symbol.spliceOwner,
            s"d${decodeRefs.size}",
            MethodType("node" :: "id" :: "prefixes" :: Nil)(
              _ => nodeTpe :: optionOfAnyTpe :: prefixMapTpe :: Nil,
              _ => tpe,
            ),
          )
          val ref = Ref(sym)
          decodeRefs.update(tpe, ref)
          defs.addOne(
            DefDef(
              sym,
              params => {
                val List(node, id, prefixes) = params.head
                new Some(
                  f(
                    node.asExpr.asInstanceOf[Expr[Node]],
                    id.asExpr.asInstanceOf[Expr[Option[Any]]],
                    prefixes.asExpr.asInstanceOf[Expr[PrefixMap]],
                  ).asTerm.changeOwner(sym),
                )
              },
            ),
          )
          ref
        },
      ),
      node.asTerm :: id.asTerm :: prefixes.asTerm :: Nil,
    ).asExpr.asInstanceOf[Expr[T]]

  private def withEncoderFor[T: Type](
      tpe: TypeRepr,
      x: Expr[T],
      out: Expr[NodeSink],
      skipId: Expr[Boolean],
      prefixes: Expr[PrefixMap],
  )(
      f: (Expr[T], Expr[NodeSink], Expr[Boolean], Expr[PrefixMap]) => Expr[Unit],
  ): Expr[Unit] =
    Apply(
      encodeRefs.getOrElse(
        tpe, {
          val sym = Symbol.newMethod(
            Symbol.spliceOwner,
            s"w${encodeRefs.size}",
            MethodType("x" :: "out" :: "skipId" :: "prefixes" :: Nil)(
              _ => tpe :: nodeSinkTpe :: booleanTpe :: prefixMapTpe :: Nil,
              _ => TypeRepr.of[Unit],
            ),
          )
          val ref = Ref(sym)
          encodeRefs.update(tpe, ref)
          defs.addOne(
            DefDef(
              sym,
              params => {
                val List(x, out, skipId, prefixes) = params.head
                new Some(
                  f(
                    x.asExpr.asInstanceOf[Expr[T]],
                    out.asExpr.asInstanceOf[Expr[NodeSink]],
                    skipId.asExpr.asInstanceOf[Expr[Boolean]],
                    prefixes.asExpr.asInstanceOf[Expr[PrefixMap]],
                  ).asTerm.changeOwner(sym),
                )
              },
            ),
          )
          ref
        },
      ),
      List(x.asTerm, out.asTerm, skipId.asTerm, prefixes.asTerm),
    ).asExpr.asInstanceOf[Expr[Unit]]

  private def withEnumMapFor[T: Type](tpe: TypeRepr)(using
      Quotes,
  ): Expr[java.util.HashMap[String, T]] =
    enumMaps.getOrElse(
      tpe, {
        val leafTpes = adtLeafObjects(tpe)
        val sym =
          symbol(s"em${enumMaps.size}", TypeRepr.of[java.util.HashMap[String, T]], Flags.Lazy)
        val ref = Ref(sym)
        enumMaps.update(tpe, ref)
        defs.addOne(
          ValDef(
            sym,
            new Some('{
              {
                val m = new java.util.HashMap[String, T]
                ${
                  Block(
                    {
                      leafTpes.map { lTpe =>
                        val name = Expr(enumValueName(lTpe))
                        val module = enumOrModuleValueRef(lTpe).asExpr.asInstanceOf[Expr[T]]
                        '{ m.put($name, $module) }.asTerm
                      }.toList
                    },
                    '{}.asTerm,
                  ).asExpr
                }
                m
              }
            }.asTerm.changeOwner(sym)),
          ),
        )
        ref
      },
    ).asExpr.asInstanceOf[Expr[java.util.HashMap[String, T]]]

  private def withReverseEnumMapFor[T: Type](tpe: TypeRepr)(using
      Quotes,
  ): Expr[java.util.HashMap[T, String]] =
    reverseEnumMaps.getOrElse(
      tpe, {
        val leafTpes = adtLeafObjects(tpe)
        val sym = symbol(
          s"rem${reverseEnumMaps.size}",
          TypeRepr.of[java.util.HashMap[T, String]],
          Flags.Lazy,
        )
        val ref = Ref(sym)
        reverseEnumMaps.update(tpe, ref)
        defs.addOne(
          ValDef(
            sym,
            new Some('{
              {
                val m = new java.util.HashMap[T, String]
                ${
                  Block(
                    {
                      leafTpes.map { lTpe =>
                        val name = Expr(enumValueName(lTpe))
                        val module = enumOrModuleValueRef(lTpe).asExpr.asInstanceOf[Expr[T]]
                        '{ m.put($module, $name) }.asTerm
                      }.toList
                    },
                    '{}.asTerm,
                  ).asExpr
                }
                m
              }
            }.asTerm.changeOwner(sym)),
          ),
        )
        ref
      },
    ).asExpr.asInstanceOf[Expr[java.util.HashMap[T, String]]]

  /** A given codec of the type, or else a given decoder. Codecs come first, as the codecs of
    * runtime types, such as `UriOrCurie`, are in the implicit scope of codecs only.
    */
  private def findImplicitDecoder(tpe: TypeRepr): Option[Expr[Any]] =
    decoders.getOrElseUpdate(tpe, findImplicit(tpe, linkmlYamlDecoderTpe))

  /** A given codec of the type, or else a given encoder. */
  private def findImplicitEncoder(tpe: TypeRepr): Option[Expr[Any]] =
    encoders.getOrElseUpdate(tpe, findImplicit(tpe, linkmlYamlEncoderTpe))

  private def findImplicit(tpe: TypeRepr, orElse: TypeRepr): Option[Expr[Any]] =
    Seq(linkmlYamlCodecTpe, orElse).iterator
      .map(typeClass => Implicits.search(typeClass.appliedTo(tpe)))
      .collectFirst { case s: ImplicitSearchSuccess => s.tree.asExpr }

  private val decoders = new mutable.HashMap[TypeRepr, Option[Expr[Any]]]
  private val encoders = new mutable.HashMap[TypeRepr, Option[Expr[Any]]]
  private val decodeRefs = new mutable.HashMap[TypeRepr, Ref]
  private val encodeRefs = new mutable.HashMap[TypeRepr, Ref]
  private val defs = new mutable.ListBuffer[Definition]
  private val enumMaps = new mutable.HashMap[TypeRepr, Ref]
  private val reverseEnumMaps = new mutable.HashMap[TypeRepr, Ref]
  private val doubleTpe = defn.DoubleClass.typeRef
  private val nodeTpe = Symbol.requiredClass("org.virtuslab.yaml.Node").typeRef
  private val nodeSinkTpe = Symbol.requiredClass("eu.neverblink.linkml.yaml.NodeSink").typeRef
  private val prefixMapTpe = Symbol.requiredClass("eu.neverblink.linkml.runtime.PrefixMap").typeRef
  private val linkmlYamlCodecTpe =
    Symbol.requiredClass("eu.neverblink.linkml.yaml.LinkmlYamlCodec").typeRef
  private val linkmlYamlDecoderTpe =
    Symbol.requiredClass("eu.neverblink.linkml.yaml.LinkmlYamlDecoder").typeRef
  private val linkmlYamlEncoderTpe =
    Symbol.requiredClass("eu.neverblink.linkml.yaml.LinkmlYamlEncoder").typeRef
}

/** Failure to decode a YAML node into a metamodel type.
  *
  * @param position
  *   Where in the source the offending node was, when the node carried that information. Callers
  *   use it to report the failure structurally instead of scraping it out of [[msg]].
  * @param expected
  *   What the node should have been, without the offending source that [[msg]] quotes.
  */
class DecodeError(
    msg: String,
    val position: Option[Range] = None,
    val expected: Option[String] = None,
) extends RuntimeException(msg),
      NoStackTrace
