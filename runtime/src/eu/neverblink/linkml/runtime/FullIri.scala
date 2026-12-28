package eu.neverblink.linkml.runtime

import scala.compiletime.constValue
import scala.compiletime.ops.string.Matches
import scala.language.implicitConversions
import scala.reflect.ClassTag

/** An IRI in full, not a CURIE, such as `http://schema.org/Person`. A string at runtime. It can be
  * used as a String, but a String needs an explicit conversion. A string literal can be used as it
  * is, if it has `://` or starts with `urn:`.
  */
opaque type FullIri >: Null <: String = String

object FullIri {

  /** Use only for a text that is an IRI in full. To expand a CURIE, use [[PrefixMap]]. */
  def apply(iri: String): FullIri = iri

  /** For arrays, which are arrays of strings at runtime. */
  given ClassTag[FullIri] = ClassTag(classOf[String])

  implicit inline def fromLiteral[S <: String & Singleton](inline iri: S): FullIri =
    inline if constValue[Matches[S, ".+://.*|urn:.+"]] then FullIri(iri)
    else compiletime.error("Not an IRI in full")
}
