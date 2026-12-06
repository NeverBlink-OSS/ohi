package eu.neverblink.linkml.generator.jsonldcontext

import com.github.plokhotnyuk.jsoniter_scala.core.{
  JsonReader,
  JsonValueCodec,
  JsonWriter,
  WriterConfig,
  writeToArrayReentrant,
}

/** A JSON-LD context.
  *
  * @param reset
  *   Whether the context starts with `null`
  */
final case class Context(
    entries: Seq[(String, Entry)],
    reset: Boolean = false,
    vocab: Option[String] = None,
)

/** A term or prefix definition. */
enum Entry {

  /** An IRI or keyword, such as `"id": "@id"`. */
  case Simple(id: String)

  /** An expanded term definition.
    *
    * @param index
    *   Key slot of an `@index` container
    */
  case Term(
      id: String,
      `type`: Option[String] = None,
      container: Option[String] = None,
      index: Option[String] = None,
      context: Option[Context] = None,
      prefix: Boolean = false,
  )
}

/** A generated context.
  *
  * @param warnings
  *   What the context can't express, one line per kind
  */
final case class JsonLdContextDocument(context: Context, warnings: Seq[String])

object JsonLdContextDocument {

  /** Nested scoped contexts go on one line, as they can be very deep. */
  given codec: JsonValueCodec[JsonLdContextDocument] = new JsonValueCodec[JsonLdContextDocument] {
    def encodeValue(x: JsonLdContextDocument, out: JsonWriter): Unit = {
      out.writeObjectStart()
      out.writeKey("@context")
      writeContext(x.context, out, depth = 0, version = true)
      out.writeObjectEnd()
    }

    def decodeValue(in: JsonReader, default: JsonLdContextDocument): JsonLdContextDocument =
      in.decodeError("reading JSON-LD contexts is not supported")

    def nullValue: JsonLdContextDocument = null
  }

  private val CompactDepth = 2

  private val compactCodec: JsonValueCodec[Context] = new JsonValueCodec[Context] {
    def encodeValue(x: Context, out: JsonWriter): Unit = writeContext(x, out, depth = -1)

    def decodeValue(in: JsonReader, default: Context): Context =
      in.decodeError("reading JSON-LD contexts is not supported")

    def nullValue: Context = null
  }

  // Negative depth: already on one line
  private def writeContext(
      context: Context,
      out: JsonWriter,
      depth: Int,
      version: Boolean = false,
  ): Unit = {
    if context.reset then {
      out.writeArrayStart()
      out.writeNull()
    }
    out.writeObjectStart()
    if version then {
      out.writeKey("@version")
      out.writeVal(BigDecimal("1.1"))
    }
    context.vocab.foreach { vocab =>
      out.writeKey("@vocab")
      out.writeVal(vocab)
    }
    context.entries.foreach { (key, entry) =>
      out.writeKey(key)
      entry match {
        case Entry.Simple(id) => out.writeVal(id)
        case Entry.Term(id, None, None, None, None, false) => out.writeVal(id)
        case term: Entry.Term => writeTerm(term, out, depth)
      }
    }
    out.writeObjectEnd()
    if context.reset then out.writeArrayEnd()
  }

  private def writeTerm(term: Entry.Term, out: JsonWriter, depth: Int): Unit = {
    def field(key: String, value: Option[String]): Unit = value.foreach { v =>
      out.writeKey(key)
      out.writeVal(v)
    }
    out.writeObjectStart()
    field("@id", Some(term.id))
    field("@type", term.`type`)
    field("@container", term.container)
    field("@index", term.index)
    if term.prefix then {
      out.writeKey("@prefix")
      out.writeVal(true)
    }
    term.context.foreach { context =>
      out.writeKey("@context")
      if depth + 1 == CompactDepth then
        out.writeRawVal(writeToArrayReentrant(context, WriterConfig)(using compactCodec))
      else writeContext(context, out, if depth < 0 then depth else depth + 1)
    }
    out.writeObjectEnd()
  }
}
