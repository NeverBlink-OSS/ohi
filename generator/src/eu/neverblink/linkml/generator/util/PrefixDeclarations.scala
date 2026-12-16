package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.rdf.{AnyBlankNode, Graph, Iri, Literal, Shacl}

/** The prefix declarations of SHACL-SPARQL, which OWL ontologies and SHACL shapes use to state
  * their prefixes: `<graph> sh:declare [ sh:prefix "ex" ; sh:namespace "https://example.org/" ]`.
  */
object PrefixDeclarations {

  /** `sh:prefix`. [[Shacl]] can't have it, as `prefix` is the namespace of the vocabulary. */
  val shPrefix: Iri = Shacl.get("prefix")

  /** The prefix and namespace of an `sh:declare` node, or `null` if it lacks one of them. Its
    * triples are marked as used, unless it is `null`.
    */
  def read(graph: Graph, node: AnyBlankNode): (String, String) = {
    val indices = graph.about(node)
    var prefix: String = null
    var namespace: String = null
    indices.foreach { i =>
      val t = graph.triples(i)
      t.obj match {
        case l: Literal =>
          if ((prefix eq null) && t.pred == shPrefix) prefix = l.value
          else if ((namespace eq null) && t.pred == Shacl.namespace) namespace = l.value
        case _ =>
      }
    }
    if ((prefix eq null) || (namespace eq null)) null
    else {
      graph.useAll(indices)
      (prefix, namespace)
    }
  }
}
