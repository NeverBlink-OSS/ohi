package eu.neverblink.linkml.generator.protobuf

import eu.neverblink.linkml.generator.protobuf.ProtoModel.*
import eu.neverblink.linkml.generator.scala.ScalaModel.{Role, Wrapper}
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.{JsonNodeFactory, ObjectNode}
import tools.jackson.databind.{DeserializationFeature, JsonNode}

import _root_.scala.jdk.CollectionConverters.*

/** LinkML JSON as protobuf JSON of the generated messages: the same JSON, but for the few things
  * that protobuf holds in another way. These are the workarounds for the gaps between the two, and
  * each is a fixed rule:
  *
  *   - A document that is a list or dict is `{"entries": ...}`, and one that may be null is
  *     `{"value": ...}` or `{}`.
  *   - A `decimal` number is a string, so that no digit is lost.
  *   - In a simple dict, a short entry `"key": value` becomes `"key": {"<value slot>": value}` when
  *     the class's message has slots other than the key and the value. When it has only those two,
  *     the map holds bare values, so an entry `"key": {"<value slot>": value}` becomes
  *     `"key": value`.
  *   - An id that repeats the dict key is dropped, as the key is the id.
  *   - A single value where a list is expected is a list of it, as LinkML reads it.
  *   - `null`, empty lists and empty dicts are left out, as protobuf JSON has no difference between
  *     them and no value. So is `false` for a boolean that is `false` when it has no value.
  *
  * The specs list the documents that protobuf JSON still can't hold.
  */
object ProtoJson {
  private val mapper =
    JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()

  private val nodes = JsonNodeFactory.instance

  /** The protobuf JSON of the document `json`, for the root message of `pm`. */
  def fromLinkml(pm: ProtoModel, json: String): String =
    mapper.writeValueAsString(
      message(pm, pm.messageByName(pm.root.get), mapper.readTree(json), null),
    )

  private def message(pm: ProtoModel, m: Message, json: JsonNode, id: String): JsonNode =
    m.kind match {
      case Kind.Doc(d) =>
        val f = m.fields.head
        val o = nodes.objectNode()
        if !json.isNull then
          d.wrapper match {
            case Wrapper.Optional => o.set(f.key, value(pm, f.enc, json))
            // A list document must be a list
            case Wrapper.Many if !json.isArray => o.set(f.key, json)
            case _ => fieldValue(pm, f, json).foreach(o.set(f.key, _))
          }
        o
      case _ if !json.isObject => json
      case _ =>
        val o = nodes.objectNode()
        json.properties.asScala.foreach { e =>
          val key = e.getKey
          m.fields.find(_.key == key) match {
            case None => o.set(key, e.getValue)
            case Some(f) =>
              val isId = f.scala.exists(_.role == Role.Id)
              val repeatsKey = isId && (id ne null) && e.getValue.isString &&
                e.getValue.asString == id
              if !repeatsKey then fieldValue(pm, f, e.getValue).foreach(o.set(key, _))
          }
        }
        o
    }

  /** The value of a field, or None to leave it out. */
  private def fieldValue(pm: ProtoModel, f: Field, json: JsonNode): Option[JsonNode] =
    if json.isNull then None
    else
      f.label match {
        case Label.Single =>
          if json.isBoolean && !json.asBoolean &&
            f.scala.exists(_.wrapper == Wrapper.FalseByDefault)
          then None
          else Some(value(pm, f.enc, json))
        case Label.Repeated =>
          val items = if json.isArray then json.values.asScala.toSeq else Seq(json)
          Option.when(items.nonEmpty) {
            val a = nodes.arrayNode()
            items.foreach(i => a.add(value(pm, f.enc, i)))
            a
          }
        case Label.MapOf(simple) if json.isObject =>
          val o = nodes.objectNode()
          json.properties.asScala.foreach { e =>
            o.set(e.getKey, entry(pm, f, simple, e.getKey, e.getValue))
          }
          Option.when(!o.isEmpty)(o)
        case Label.MapOf(_) => Some(json)
      }

  private def entry(
      pm: ProtoModel,
      f: Field,
      simple: Option[SimpleDict],
      key: String,
      json: JsonNode,
  ): JsonNode = simple match {
    case Some(SimpleDict(_, c)) =>
      val valueKey = c.fields.find(_.role == Role.Value).get.key
      if json.isObject && json.has(valueKey) then value(pm, f.enc, json.get(valueKey))
      else value(pm, f.enc, json)
    case None =>
      f.enc match {
        case Enc.Msg(msg, _) =>
          val m = pm.messageByName(msg)
          val valueKey = m.fields.find(_.scala.exists(_.role == Role.Value)).map(_.key)
          val obj =
            if !json.isObject && !json.isNull && valueKey.isDefined then {
              val o: ObjectNode = nodes.objectNode()
              o.set(valueKey.get, json)
              o
            } else json
          message(pm, m, obj, key)
        case e => value(pm, e, json)
      }
  }

  private def value(pm: ProtoModel, e: Enc, json: JsonNode): JsonNode = e match {
    case Enc.Prim(_, Conv.Decimal) if json.isNumber =>
      nodes.stringNode(json.decimalValue.toString)
    case Enc.Msg(msg, _) => message(pm, pm.messageByName(msg), json, null)
    case _ => json
  }
}
