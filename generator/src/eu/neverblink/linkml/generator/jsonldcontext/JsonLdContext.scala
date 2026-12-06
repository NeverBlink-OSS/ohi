package eu.neverblink.linkml.generator.jsonldcontext

import com.github.plokhotnyuk.jsoniter_scala.core.{
  JsonReader,
  JsonValueCodec,
  JsonWriter,
  WriterConfig,
  writeToArrayReentrant,
}
import eu.neverblink.linkml.generator.options.GeneratorWarning

/** A JSON-LD context.
  *
  * @param reset
  *   Whether the context starts with `null`
  */
final case class Context(
    entries: Seq[(String, Entry)],
    reset: Boolean = false,
    vocab: Option[String] = None,
) {
  // Contexts are nested deep and used as map keys
  override val hashCode: Int = scala.util.hashing.MurmurHash3.caseClassHash(this)
}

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

/** A frame, which embeds the objects of `properties` and leaves the others as references.
  *
  * @param types
  *   Classes of the matched objects, only at the top
  * @param anyType
  *   Match every object with a type. Without it, a frame with properties drops the objects that
  *   have none of them.
  */
final case class Frame(
    types: Seq[String] = Nil,
    anyType: Boolean = false,
    embed: Option[String] = None,
    omitDefault: Boolean = false,
    properties: Seq[(String, Frame)] = Nil,
)

/** A generated context, or a frame with it.
  *
  * @param warnings
  *   What the context can't express
  * @param contextUrl
  *   URL of the context, written in the frame instead of the context
  * @param omitGraph
  *   Whether a frame that matches one object gives the object, not a list
  */
final case class JsonLdContextDocument(
    context: Context,
    warnings: Seq[GeneratorWarning],
    frame: Option[Frame] = None,
    contextUrl: Option[String] = None,
    omitGraph: Boolean = true,
)

object JsonLdContextDocument {

  /** Nested scoped contexts go on one line, as they can be very deep. */
  given codec: JsonValueCodec[JsonLdContextDocument] = new JsonValueCodec[JsonLdContextDocument] {
    def encodeValue(x: JsonLdContextDocument, out: JsonWriter): Unit = {
      out.writeObjectStart()
      out.writeKey("@context")
      x.contextUrl match {
        case Some(url) if x.frame.isDefined => out.writeVal(url)
        case _ => writeContext(x.context, out, depth = 0, version = true)
      }
      x.frame.foreach { frame =>
        out.writeKey("@omitGraph")
        out.writeVal(x.omitGraph)
        writeFrameFields(frame, out)
      }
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

  private def writeFrameFields(frame: Frame, out: JsonWriter): Unit = {
    frame.types match {
      case Seq() if frame.anyType =>
        out.writeKey("@type")
        out.writeObjectStart()
        out.writeObjectEnd()
      case Seq() =>
      case Seq(only) =>
        out.writeKey("@type")
        out.writeVal(only)
      case types =>
        out.writeKey("@type")
        out.writeArrayStart()
        types.foreach(out.writeVal)
        out.writeArrayEnd()
    }
    frame.embed.foreach { embed =>
      out.writeKey("@embed")
      out.writeVal(embed)
    }
    if frame.omitDefault then {
      out.writeKey("@omitDefault")
      out.writeVal(true)
    }
    frame.properties.foreach { (key, nested) =>
      out.writeKey(key)
      out.writeObjectStart()
      writeFrameFields(nested, out)
      out.writeObjectEnd()
    }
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
