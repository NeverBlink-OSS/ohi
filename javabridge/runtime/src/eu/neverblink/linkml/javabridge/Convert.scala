package eu.neverblink.linkml.javabridge

import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, NodeJson}
import org.virtuslab.yaml.{Node, StringNode, Tag}

import java.lang.{Boolean as JBoolean, Double as JDouble, Long as JLong}
import java.math.{BigDecimal as JBigDecimal, BigInteger}
import java.time.{LocalDate, OffsetDateTime, OffsetTime}
import java.util
import scala.collection.immutable.{ArraySeq, SeqMap}
import scala.jdk.CollectionConverters.*

/** Converts the values of a field between Scala and the types that the Java generator uses.
  * Experimental.
  *
  * @tparam S
  *   the Scala type
  */
sealed abstract class Convert[-S] {

  /** Whether Java code can change the converted value, as it can a list. */
  def isMutable: Boolean

  /** Whether the converted value has objects of generated classes. */
  def hasObjects: Boolean = false

  /** The Scala value for null, if there is one. */
  def whenNull: Option[Any] = None

  /** Returns the Java value for `value`, or null if it is an empty `Option` or collection. */
  def toJava(value: Any): Any

  /** Returns the Scala value for `value`, which is not null.
    *
    * @throws IllegalArgumentException
    *   if there is none
    */
  def toScala(value: Any): Any
}

object Convert {

  // --- Scalars ---

  /** Converts single values. [[from]] converts Scala values to Java and [[to]] converts Java values
    * to Scala, with a case for each class they take.
    *
    * @param expected
    *   what a Java value must be, for error messages
    * @param accepts
    *   whether a member of a union with this type takes the Java value
    */
  final class Scalar[-S] private[Convert] (
      private[Convert] val expected: String,
      override val isMutable: Boolean = false,
      private[Convert] val accepts: Any => Boolean = _ => true,
  )(
      private[Convert] val from: PartialFunction[Any, Any],
      private[Convert] val to: PartialFunction[Any, Any],
  ) extends Convert[S] {
    override def toJava(value: Any): Any = from(value)

    override def toScala(value: Any): Any =
      to.applyOrElse(value, v => throw unexpected(expected, v))
  }

  val string: Scalar[String] = Scalar("a String")({ case s: String => s }, { case s: String => s })

  val integer: Scalar[Int] = Scalar("a Long in the range of an int")(
    { case i: Int => JLong.valueOf(i.toLong) },
    { case n: (JLong | Integer) if n.longValue.isValidInt => n.intValue },
  )

  val float: Scalar[Float] = Scalar("a Double")(
    // By way of text, as 1.1f is 1.10000002384185791015625 as a double
    { case f: Float => JDouble.valueOf(f.toString) },
    { case n: Number => n.floatValue },
  )

  val double: Scalar[Double] =
    Scalar("a Double")({ case d: Double => d }, { case n: Number => n.doubleValue })

  val boolean: Scalar[Boolean] =
    Scalar("a Boolean")({ case b: Boolean => b }, { case b: JBoolean => b })

  val decimal: Scalar[BigDecimal] = Scalar("a BigDecimal")(
    { case d: BigDecimal => d.bigDecimal },
    { case d: JBigDecimal => BigDecimal(d) },
  )

  val date: Scalar[LinkmlDate] = Scalar("a LocalDate")(
    { case LinkmlDate(text) => LocalDate.parse(text) },
    { case d: LocalDate => JavaBridge.date(d) },
  )

  val time: Scalar[LinkmlTime] = Scalar("an OffsetTime")(
    { case LinkmlTime(text) => OffsetTime.parse(text) },
    { case t: OffsetTime => JavaBridge.time(t) },
  )

  val dateTime: Scalar[LinkmlDateTime] = Scalar("an OffsetDateTime")(
    { case LinkmlDateTime(text) => OffsetDateTime.parse(text) },
    { case t: OffsetDateTime =>
      JavaBridge.dateTime(t)
    },
  )

  val uri: Scalar[Uri] =
    Scalar("a String with a full URI", accepts = isFullUri)(
      { case Uri(text) => text },
      { case s: String => Uri(s) },
    )

  val curie: Scalar[Curie] = Scalar(
    "a String with a CURIE",
    accepts = v => !isFullUri(v) && String.valueOf(v).contains(':'),
  )({ case Curie(text) => text }, { case s: String => Curie(s) })

  /** A full URI, such as `https://example.org/a`, becomes a [[Uri]], and other text a [[Curie]]. */
  val uriOrCurie: Scalar[UriOrCurie] = Scalar(
    "a String with a URI or CURIE",
    accepts = v => String.valueOf(v).contains(':'),
  )(
    { case u: UriOrCurie => u.original },
    { case s: String => JavaBridge.uriOrCurie(s) },
  )

  /** A `String`, or a `Map<String, String>` from language tag to text. */
  val text: Scalar[LocalizedText] = Scalar(
    "a String, or a Map from language tags to Strings that is not empty",
    isMutable = true,
  )(
    {
      case PlainText(text) => text
      case MultilingualText(texts) => javaMap(texts)(identity)
    },
    {
      case s: String => PlainText(s)
      case m: util.Map[?, ?]
          if !m.isEmpty && m.asScala.forall((k, v) =>
            k.isInstanceOf[String] && v.isInstanceOf[String],
          ) =>
        MultilingualText(SeqMap.from(m.asInstanceOf[util.Map[String, String]].asScala))
    },
  )

  /** YAML text as the objects that a JSON library makes of it: `String`, `Boolean`, `Long`,
    * `Double`, `List` and `Map`.
    */
  val any: Scalar[LinkmlAny] = Scalar("a value that JSON can hold", isMutable = true)(
    { case value: LinkmlAny =>
      nodeToJava(LinkmlYamlCodec.anythingCodec.encode(value, false, PrefixMap.empty))
    },
    {
      case text: String => LinkmlAny.text(text)
      // JSON, as YamlWriter writes nothing for an empty list or map
      case value => LinkmlAny(NodeJson.write(javaToNode(value)).concat("\n"))
    },
  )

  /** The identifier of an object, as a `String`. */
  val reference: Scalar[Reference[Any]] =
    Scalar("a String")({ case Reference(id) => id }, { case s: String => Reference(s) })

  /** The identifier of an object whose class has an integer identifier. */
  val integerReference: Scalar[Reference[Any]] = Scalar("a Long")(
    { case Reference(id) => JLong.valueOf(id) },
    { case n: (JLong | Integer) => Reference(n.toString) },
  )

  /** A type that LinkML doesn't know, left as it is. */
  val unknown: Scalar[Any] = Scalar("a value")({ case value => value }, { case value => value })

  /** A value of one of several types. A Java value becomes the first one that it fits. */
  def union(members: Scalar[Nothing]*): Union = Union(members)

  final class Union private[Convert] (members: Seq[Scalar[Nothing]]) extends Convert[Any] {
    override val isMutable: Boolean = members.exists(_.isMutable)

    override def toJava(value: Any): Any = members.find(_.from.isDefinedAt(value)).get.from(value)

    override def toScala(value: Any): Any =
      members.find(m => m.to.isDefinedAt(value) && m.accepts(value))
        .getOrElse(throw unexpected(members.map(_.expected).distinct.mkString(" or "), value))
        .to(value)

    /** Like [[toScala]], but also takes a value of the Scala type that Java has no class for, such
      * as a [[Uri]], and returns it as it is.
      */
    def convert[T](value: Any): T = {
      val isScala = !value.getClass.getName.startsWith("java.") &&
        members.exists(_.from.isDefinedAt(value))
      (if (isScala) value else toScala(value)).asInstanceOf[T]
    }
  }

  // --- Generated types ---

  /** An enum.
    *
    * @param wrap
    *   returns the Java constant for a Scala value
    */
  def constant[S, J](wrap: S => J)(unwrap: J => Any): Convert[S] = new Convert[S] {
    override def isMutable: Boolean = false

    override def toJava(value: Any): Any = wrap(value.asInstanceOf[S])

    override def toScala(value: Any): Any = unwrap(value.asInstanceOf[J])
  }

  /** An object of a generated class.
    *
    * @param wrap
    *   returns the Java object for a Scala value
    * @param target
    *   the type of the Scala field. It can be a case class although the Java class has subclasses,
    *   which the field doesn't take.
    */
  def nested[S, J](wrap: S => J)(unwrap: J => Any, target: Class[?]): Nested[S, J] =
    new Nested(wrap, unwrap, target)

  final class Nested[-S, J] private[Convert] (wrap: S => J, unwrap: J => Any, target: Class[?])
      extends Convert[S] {
    override def isMutable: Boolean = true

    override def hasObjects: Boolean = true

    override def toJava(value: Any): Any = wrap(value.asInstanceOf[S])

    override def toScala(value: Any): Any = {
      val result = unwrap(value.asInstanceOf[J])
      if (!target.isInstance(result))
        throw IllegalArgumentException(
          s"takes a ${target.getSimpleName}, not a ${result.getClass.getSimpleName}",
        )
      result
    }
  }

  // --- Options and collections ---

  /** Converts a field that can be empty, which is null in Java. */
  sealed abstract class CanBeEmpty[S] extends Convert[S] {

    /** The same for a field that needs a value. A null is an error, and an empty list or map is not
      * null in Java.
      */
    def required: Convert[S]
  }

  def optional[S](item: Convert[S]): CanBeEmpty[Option[S]] = new OptionOf(item, false)

  private final class OptionOf[S](item: Convert[S], isRequired: Boolean)
      extends CanBeEmpty[Option[S]] {
    override def required: Convert[Option[S]] = new OptionOf(item, true)

    override def isMutable: Boolean = item.isMutable

    override def hasObjects: Boolean = item.hasObjects

    override def whenNull: Option[Any] = Option.when(!isRequired)(None)

    override def toJava(value: Any): Any = value match {
      case Some(v) => item.toJava(v)
      case _ => null
    }

    override def toScala(value: Any): Any = Some(item.toScala(value))
  }

  def list[S](item: Convert[S]): CanBeEmpty[Seq[S]] = new ListOf(item, false)

  private final class ListOf[S](item: Convert[S], isRequired: Boolean) extends CanBeEmpty[Seq[S]] {
    override def required: Convert[Seq[S]] = new ListOf(item, true)

    override def isMutable: Boolean = true

    override def hasObjects: Boolean = item.hasObjects

    override def whenNull: Option[Any] = Option.when(!isRequired)(Nil)

    override def toJava(value: Any): Any = {
      val values = value.asInstanceOf[Seq[Any]]
      if (values.isEmpty && !isRequired) null
      else {
        val result = util.ArrayList[Any](values.size)
        values.foreach(v => result.add(item.toJava(v)))
        result
      }
    }

    override def toScala(value: Any): Any = {
      val values = value.asInstanceOf[util.List[Any]]
      ArraySeq.unsafeWrapArray(values.toArray.map[Any](v => item.toScala(nonNull(v))))
    }
  }

  def dict[S](item: Convert[S]): CanBeEmpty[Map[String, S]] =
    new DictOf(item, false, (_, value) => item.toScala(value))

  /** A map of objects by key. An object without a key is converted with the one it has in the map.
    *
    * @param key
    *   returns the key of an object
    * @param parse
    *   returns the key of an object for one in the map
    */
  def dictByKey[S, J, K](item: Nested[S, J])(key: J => K)(
      setKey: (J, K) => Unit,
      parse: String => K,
  ): CanBeEmpty[Map[String, S]] = new DictOf(
    item,
    false,
    (k, value) => {
      val entry = value.asInstanceOf[J]
      if (key(entry) != null) item.toScala(value)
      else {
        // Only for the conversion, as the object can be in the map more than once
        setKey(entry, parse(k))
        try item.toScala(value)
        finally setKey(entry, null.asInstanceOf[K])
      }
    },
  )

  private final class DictOf[S](
      item: Convert[S],
      isRequired: Boolean,
      convertEntry: (String, Any) => Any,
  ) extends CanBeEmpty[Map[String, S]] {
    override def required: Convert[Map[String, S]] = new DictOf(item, true, convertEntry)

    override def isMutable: Boolean = true

    override def hasObjects: Boolean = item.hasObjects

    override def whenNull: Option[Any] = Option.when(!isRequired)(Map.empty)

    override def toJava(value: Any): Any = {
      val values = value.asInstanceOf[Map[String, Any]]
      if (values.isEmpty && !isRequired) null else javaMap(values)(item.toJava)
    }

    override def toScala(value: Any): Any = {
      val result = util.LinkedHashMap[String, Any]()
      value.asInstanceOf[util.Map[String, Any]].forEach { (k, v) =>
        result.put(k, convertEntry(k, nonNull(v)))
      }
      new LinkedMap(result)
    }
  }

  // --- Helpers ---

  private def isFullUri(value: Any): Boolean = UriOrCurie.isFullUri(String.valueOf(value))

  private def nonNull(value: Any): Any =
    if (value == null) throw IllegalArgumentException("contains null") else value

  private def unexpected(expected: String, value: Any): IllegalArgumentException =
    IllegalArgumentException(s"expected $expected, not ${value.getClass.getSimpleName} $value")

  private def javaMap(values: Map[String, Any])(convert: Any => Any): util.Map[String, Any] = {
    val result = util.LinkedHashMap[String, Any]()
    values.foreachEntry((k, v) => result.put(k, convert(v)))
    result
  }

  private def nodeToJava(node: Node): Any = node match {
    case s: Node.ScalarNode =>
      if (s.tag == Tag.nullTag) null
      else if (s.tag == Tag.boolean) JBoolean.valueOf(s.value.trim)
      else if (s.tag == Tag.int) number(s.value, integerOf)
      else if (s.tag == Tag.float) number(s.value, JDouble.valueOf)
      else s.value
    case s: Node.SequenceNode =>
      val result = util.ArrayList[Any](s.nodes.size)
      s.nodes.foreach(n => result.add(nodeToJava(n)))
      result
    case m: Node.MappingNode =>
      val result = util.LinkedHashMap[String, Any]()
      m.mappings.foreachEntry((k, v) => result.put(String.valueOf(nodeToJava(k)), nodeToJava(v)))
      result
  }

  private def integerOf(text: String): Any = {
    val value = BigInteger(text)
    if (value.bitLength < 64) JLong.valueOf(value.longValue) else value
  }

  /** Reads a number, or returns the text if JSON has no such number, such as `0x1F` or `.inf`. */
  private def number(text: String, read: String => Any): Any =
    try read(text.trim)
    catch { case _: NumberFormatException => text }

  private def javaToNode(value: Any): Node = value match {
    case null => Node.ScalarNode(null)
    case s: String => StringNode(s)
    case v: (JBoolean | Number) => Node.ScalarNode(v.toString)
    case values: util.Collection[?] => Node.SequenceNode(values.asScala.map(javaToNode).toSeq*)
    case values: util.Map[?, ?] =>
      Node.MappingNode(
        SeqMap.from(
          values.asScala.iterator.map((k, v) => StringNode(String.valueOf(k)) -> javaToNode(v)),
        ),
      )
    case other => throw unexpected("a value that JSON can hold", other)
  }
}
