package eu.neverblink.linkml.jsbridge

import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, NodeJson}
import org.virtuslab.yaml.parseYaml

import scala.scalajs.js

/** Converts values of the Scala type `A` to and from the values that JS code works with. */
trait Convert[A] {

  /** Returns the JS form of `value`. */
  def toJs(value: A): Any

  /** Returns the Scala value for `value`, which comes from JS code.
    *
    * @param where
    *   the field or function that the value is for, for the error message
    * @param json
    *   whether `value` is LinkML data in its JSON form, where objects have the keys of the schema.
    *   Otherwise, objects have the property names of the JS classes.
    * @throws js.JavaScriptException
    *   with a JS `TypeError`, if `value` is not of this type
    */
  def fromJs(value: Any, where: String, json: Boolean): A

  /** Returns the JSON form of `value`, as a plain JS value. */
  def toJson(value: A): Any = toJs(value)

  /** Returns the Scala value for the key of an entry in a dict. */
  def fromKey(key: String, where: String): A = fromJs(key, where, json = true)
}

object Convert {

  /** A type whose values are the same in Scala and JS. */
  private final class Same[A](expected: String, accepts: Any => Boolean) extends Convert[A] {
    def toJs(value: A): Any = value
    def fromJs(value: Any, where: String, json: Boolean): A =
      if accepts(value) then value.asInstanceOf[A] else Errors.expected(where, expected, value)
  }

  /** A type that is a string in JS. */
  private final class Text[A](write: A => String, read: String => A) extends Convert[A] {
    def toJs(value: A): Any = write(value)
    def fromJs(value: Any, where: String, json: Boolean): A = value match {
      case s: String => read(s)
      case _ => Errors.expected(where, "a string", value)
    }
  }

  private def isNumber(value: Any): Boolean = js.typeOf(value) == "number"

  val string: Convert[String] = Same("a string", _.isInstanceOf[String])

  val boolean: Convert[Boolean] = Same("a boolean", _.isInstanceOf[Boolean])

  val double: Convert[Double] = Same("a number", isNumber)

  val int: Convert[Int] = new Convert[Int] {
    def toJs(value: Int): Any = value
    def fromJs(value: Any, where: String, json: Boolean): Int = value match {
      case i: Int => i
      // Scala.js doesn't count -0 as an Int
      case zero if isNumber(zero) && zero.asInstanceOf[Double] == 0 => 0
      case _ => Errors.expected(where, "a 32-bit integer", value)
    }
    override def fromKey(key: String, where: String): Int =
      key.toIntOption.getOrElse(Errors.expected(where, "a 32-bit integer", key))
  }

  val float: Convert[Float] = new Convert[Float] {

    /** Returns a short decimal number that is this float, such as 1.2, not 1.2000000476837158.
      */
    def toJs(value: Float): Any = {
      val number = value.toDouble
      var digits = 6
      var short = number
      while {
        short = js.Dynamic.global.Number((number: js.JSNumberOps).toPrecision(digits)).asInstanceOf[
          Double,
        ]
        digits += 1
        short.toFloat != value && digits <= 9
      } do ()
      if short.toFloat == value then short else number
    }
    def fromJs(value: Any, where: String, json: Boolean): Float =
      if isNumber(value) then value.asInstanceOf[Double].toFloat
      else Errors.expected(where, "a number", value)
  }

  /** Decimals are strings in JS, so that no digits are lost, and numbers in JSON. */
  val decimal: Convert[BigDecimal] = new Convert[BigDecimal] {
    def toJs(value: BigDecimal): Any = value.toString
    def fromJs(value: Any, where: String, json: Boolean): BigDecimal =
      try BigDecimal(if isNumber(value) then value.toString else string.fromJs(value, where, json))
      catch {
        case _: NumberFormatException => Errors.expected(where, "a decimal number", value)
      }
    override def toJson(value: BigDecimal): Any = value.toDouble
  }

  val uri: Convert[Uri] = Text(_.original, Uri(_))
  val curie: Convert[Curie] = Text(_.original, Curie(_))

  /** There are no prefixes to expand a CURIE with, so it stays one. */
  val uriOrCurie: Convert[UriOrCurie] = Text(
    _.original,
    s => if UriOrCurie.isCurie(s) then Curie(s) else UriOrCurie.expanded(s, PrefixMap.empty),
  )
  val date: Convert[LinkmlDate] = Text(_.value, LinkmlDate(_))
  val time: Convert[LinkmlTime] = Text(_.value, LinkmlTime(_))
  val dateTime: Convert[LinkmlDateTime] = Text(_.value, LinkmlDateTime(_))

  /** A reference to an object that has a string identifier. */
  val reference: Convert[Reference[Nothing]] = Text(_.value, Reference(_))

  /** A reference to an object that has an integer identifier. */
  val intReference: Convert[Reference[Nothing]] = new Convert[Reference[Nothing]] {
    def toJs(value: Reference[Nothing]): Any = value.value.toDouble
    def fromJs(value: Any, where: String, json: Boolean): Reference[Nothing] =
      Reference(int.fromJs(value, where, json).toString)
  }

  /** Text that may be in several languages: a string, or an object from language tag to text. */
  val localizedText: Convert[LocalizedText] = new Convert[LocalizedText] {
    def toJs(value: LocalizedText): Any = value match {
      case PlainText(text) => text
      case MultilingualText(mapping) =>
        Cached(value)(Plain.freeze(Plain.fromEntries(mapping.iterator)))
    }
    def fromJs(value: Any, where: String, json: Boolean): LocalizedText = value match {
      case text: String => PlainText(text)
      case _ if Plain.isObject(value) =>
        val texts = Plain.entries(value).map((tag, text) => (tag, string.fromJs(text, where, json)))
        if texts.isEmpty then Errors.expected(where, "a text in at least one language", value)
        MultilingualText(texts.toMap)
      case _ => Errors.expected(where, "a string or an object from language to text", value)
    }
  }

  /** `linkml:Any`: a plain JS value, as in JSON. */
  val any: Convert[LinkmlAny] = new Convert[LinkmlAny] {
    def toJs(value: LinkmlAny): Any = Cached(value)(Plain.deepFreeze(toJson(value)))
    def fromJs(value: Any, where: String, json: Boolean): LinkmlAny = {
      val text = js.JSON.stringify(value.asInstanceOf[js.Any])
      if js.isUndefined(text) then Errors.expected(where, "a JSON value", value)
      // JSON is also YAML
      parseYaml(text) match {
        case Right(node) => LinkmlYamlCodec.anythingCodec.decode(node)
        case Left(error) => Errors.typeError(s"$where: ${error.msg}")
      }
    }
    override def toJson(value: LinkmlAny): Any =
      js.JSON.parse(NodeJson.write(LinkmlYamlCodec.anythingCodec.encode(value)))
  }

  /** A union of scalar types. A value from JS becomes the first member that accepts it. */
  final class Union[A](expected: String, members: Seq[Convert[?]]) extends Convert[A] {

    /** At runtime, a Float and a Double are both a JS number, so only the members tell them apart.
      */
    private val number: Convert[?] =
      if members.contains(float) && !members.contains(double) then float else same

    private def convertOf(value: Any): Convert[Any] = {
      val convert: Convert[?] = value match {
        case _: BigDecimal => decimal
        case _: Uri | _: Curie => uriOrCurie
        case _: LinkmlDate => date
        case _: LinkmlTime => time
        case _: LinkmlDateTime => dateTime
        case _: LocalizedText => localizedText
        case _: LinkmlAny => any
        case _ => if isNumber(value) then number else same
      }
      convert.asInstanceOf[Convert[Any]]
    }

    def toJs(value: A): Any = convertOf(value).toJs(value)
    override def toJson(value: A): Any = convertOf(value).toJson(value)

    def fromJs(value: Any, where: String, json: Boolean): A = {
      val it = members.iterator
      while it.hasNext do
        try return it.next().fromJs(value, where, json).asInstanceOf[A]
        catch { case _: js.JavaScriptException => }
      Errors.expected(where, expected, value)
    }
  }

  private val same: Convert[Any] = Same("a value", _ => true)

  /** An enum. Its values are the texts of the permissible values. */
  final class Enumeration[A](name: String, cases: Seq[(A, String)]) extends Convert[A] {
    private val texts = NativeMap()
    private val values = NativeMap()
    cases.foreach { (value, text) =>
      texts.set(value, text)
      values.set(text, value)
    }

    /** The JS object with a constant for each value, such as `Genre.fiction`, which is `"fiction"`.
      */
    val constants: js.Object = Plain.freeze(Plain.fromEntries(cases.iterator.map((_, t) => (t, t))))

    def toJs(value: A): Any = texts.get(value)
    def fromJs(value: Any, where: String, json: Boolean): A = {
      val found = values.get(value)
      if js.isUndefined(found) then
        Errors.expected(where, s"a value of $name (${Errors.listed(cases.map(_._2))})", value)
      found.asInstanceOf[A]
    }
  }

  // The shapes of a field

  /** An `Option` field. `null` stands for no value, as in JSON. */
  private[jsbridge] final class Optional[A](element: Convert[A]) extends Convert[Option[A]] {
    def toJs(value: Option[A]): Any =
      if value.isEmpty then js.undefined else element.toJs(value.get)
    def fromJs(value: Any, where: String, json: Boolean): Option[A] =
      if value == null then None else Some(element.fromJs(value, where, json))
    override def toJson(value: Option[A]): Any =
      if value.isEmpty then null else element.toJson(value.get)
  }

  /** A `Seq` field: a frozen array. */
  private[jsbridge] final class Many[A](element: Convert[A]) extends Convert[Seq[A]] {
    def toJs(value: Seq[A]): Any = Collections.array(value, element)
    def fromJs(value: Any, where: String, json: Boolean): Seq[A] =
      if value == null then Nil else Collections.seq(value, element, where, json)
    override def toJson(value: Seq[A]): Any = {
      val array = js.Array[Any]()
      value.foreach(v => array.push(element.toJson(v)))
      array
    }
  }

  /** A `Map` field: a read-only JS `Map`, keyed by the identifiers of the values. */
  private[jsbridge] final class Dict[A](element: ObjectConvert[A], simple: Boolean)
      extends Convert[Map[String, A]] {
    def toJs(value: Map[String, A]): Any = Collections.dict(value, element)
    def fromJs(value: Any, where: String, json: Boolean): Map[String, A] =
      if value == null then Map.empty else Collections.map(value, element, where, json)
    override def toJson(value: Map[String, A]): Any =
      Plain.fromEntries(value.iterator.map((k, v) => (k, element.toJsonEntry(v, simple))))
  }
}
