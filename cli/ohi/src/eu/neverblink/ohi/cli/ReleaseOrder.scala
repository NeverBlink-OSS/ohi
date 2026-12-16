package eu.neverblink.ohi.cli

import eu.neverblink.ohi.model.generated.SearchHit

import scala.collection.mutable

/** The releases of one ontology, newest first, in the order the publisher gives.
  *
  * Each version names the version it follows in `previous`. The chain goes back from the latest.
  * Version labels are never compared. Versions outside the chain come after it as chains of their
  * own, newest published first. These are versions published before `previous` existed, or on a
  * branch of the chain. The revisions of a version stay together, newest published first.
  */
private[cli] object ReleaseOrder {

  /** The version a release is or revises. */
  def original(hit: SearchHit): String = hit.originalVersion.getOrElse(hit.version)

  /** @param latest
    *   the original version of the ontology's latest release. The chain starts there.
    */
  def newestFirst(releases: Seq[SearchHit], latest: Option[String] = None): Seq[SearchHit] = {
    val byPublished = Ordering.by[SearchHit, String](_.publishedAt.value).reverse
    val groups = releases.groupBy(original).view.mapValues(_.sortBy(identity)(using byPublished)).toMap
    val originals = releases.map(original).distinct
    // The version each version follows, from its newest release that gives previous. A revision
    // should have the same previous as the release it revises, but nothing here relies on it.
    val follows = originals
      .flatMap(version => groups(version).flatMap(_.previous).headOption.map(version -> _))
      .toMap
    val newest = originals.map(version => version -> groups(version).head.publishedAt.value).toMap

    val order = mutable.ArrayBuffer.empty[String]
    val left = mutable.LinkedHashSet.from(originals)
    var start = latest.filter(left.contains)
    while left.nonEmpty do {
      // A version that no other version follows starts a chain
      val heads = left.filterNot(version => left.exists(other => follows.get(other).contains(version)))
      val head = start.getOrElse((if heads.nonEmpty then heads else left).maxBy(newest))
      start = None
      var next = Option(head)
      while next.exists(left.contains) do {
        val version = next.get
        left -= version
        order += version
        next = follows.get(version)
      }
    }
    order.toSeq.flatMap(groups)
  }
}
