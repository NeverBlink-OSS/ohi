package eu.neverblink.linkml.rdf.codec

import eu.neverblink.linkml.rdf.{BaseIri, RdfSyntax}

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

/** Turns identifiers that are strings or numbers into IRIs, by resolving them against the base IRI,
  * and back.
  *
  * An identifier that starts with a scheme, such as `urn:isbn:123`, is the IRI itself. In any other
  * one, characters that can't be in an IRI, and `%`, are percent-encoded.
  */
private[codec] final class Identifiers(context: RdfContext) {
  import Identifiers.*

  private lazy val base: Option[BaseIri] = context.base.map(BaseIri(_))

  /** What the IRI of a relative identifier starts with: the base up to its last `/`. */
  private lazy val folder: Option[String] = base.map(_.resolve("."))

  def resolve(id: String): String =
    if (RdfSyntax.hasScheme(id)) {
      if (id != escapeIllegal(id, percent = false))
        throw new RdfEncodeError(s"The identifier '$id' isn't a valid IRI")
      checked(id, id)
    } else
      base match {
        case Some(b) => checked(id, b.resolve(escape(id)))
        case None =>
          throw new RdfEncodeError(s"The identifier '$id' needs a base IRI to become an IRI")
      }

  /** Fails if `iri` reads back as another identifier, as then two objects could get one IRI. */
  private def checked(id: String, iri: String): String = {
    val back = relative(iri)
    if (back != id)
      throw new RdfEncodeError(
        s"The identifier '$id' can't be written, as its IRI <$iri> stands for the identifier '$back'",
      )
    iri
  }

  /** The identifier whose IRI is `iri`. */
  def relative(iri: String): String = folder match {
    case Some(f) if iri.startsWith(f) => unescape(iri.substring(f.length))
    case _ => iri
  }
}

private[codec] object Identifiers {
  private val Hex = "0123456789ABCDEF"

  /** Percent-encodes the characters that can't be in an IRI, and `%`. */
  def escape(s: String): String = escapeIllegal(s, percent = true)

  private def illegal(c: Char, percent: Boolean): Boolean =
    c <= ' ' || (c >= 0x7f && c < 0xa0) || "<>\"{}|^`\\".indexOf(c) >= 0 || (percent && c == '%')

  private def escapeIllegal(s: String, percent: Boolean): String =
    if (!s.exists(illegal(_, percent))) s
    else {
      val sb = java.lang.StringBuilder(s.length + 8)
      s.foreach { c =>
        if (illegal(c, percent))
          c.toString.getBytes(UTF_8).foreach { b =>
            sb.append('%').append(Hex.charAt((b >> 4) & 0xf)).append(Hex.charAt(b & 0xf))
          }
        else sb.append(c)
      }
      sb.toString
    }

  /** Decodes every percent-encoded byte. Leaves a `%` without two hex digits as it is. */
  def unescape(s: String): String =
    if (s.indexOf('%') < 0) s
    else {
      val out = ByteArrayOutputStream(s.length)
      var i = 0
      while (i < s.length) {
        val high = if (s.charAt(i) == '%' && i + 2 < s.length) digit(s.charAt(i + 1)) else -1
        val low = if (high >= 0) digit(s.charAt(i + 2)) else -1
        if (low >= 0) {
          out.write(high * 16 + low)
          i += 3
        } else {
          // A whole run up to the next `%`, so that surrogate pairs aren't split
          val next = s.indexOf('%', i + 1)
          val end = if (next < 0) s.length else next
          val bytes = s.substring(i, end).getBytes(UTF_8)
          out.write(bytes, 0, bytes.length)
          i = end
        }
      }
      new String(out.toByteArray, UTF_8)
    }

  private def digit(c: Char): Int = Character.digit(c, 16)
}
