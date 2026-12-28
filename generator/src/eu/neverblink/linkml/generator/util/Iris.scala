package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.rdf.Iri
import eu.neverblink.linkml.runtime.FullIri

/** The `rdf` module has no dependencies, so its IRIs hold a String. RDF has no CURIEs. */
extension (iri: Iri) def full: FullIri = FullIri(iri.value)

/** Matches an RDF node that is an IRI. */
object IriNode {
  def unapply(iri: Iri): Some[FullIri] = Some(iri.full)
}
