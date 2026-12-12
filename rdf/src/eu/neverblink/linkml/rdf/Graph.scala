package eu.neverblink.linkml.rdf

import scala.collection.mutable

/** An in-memory RDF graph for importers that read a model from triples. Build one by pushing
  * triples into a [[Graph.Builder]], or from a sequence with [[Graph.apply]].
  *
  * Triples are indexed by subject and referred to by their index in [[triples]]. The graph tracks
  * which triples the reader has used, so the rest can be reported as not imported.
  *
  * @param triples
  *   The triples, in input order. A graph is a set, so a repeated triple counts once: only its
  *   first one is in the index of its subject, and the others are marked as used from the start.
  */
final class Graph private (
    val triples: IndexedSeq[Triple],
    bySubject: mutable.HashMap[Resource, Graph.Indices],
    subjects: mutable.ArrayBuffer[Graph.Indices],
    objects: mutable.HashSet[AnyBlankNode],
    used: java.util.BitSet,
) {
  import Graph.*

  /** The number of subjects. */
  def subjectCount: Int = subjects.length

  /** The `k`-th subject and its triples. Subjects are in order of first appearance. */
  def subjectAt(k: Int): Indices = subjects(k)

  /** The triples about the subject. */
  def about(subject: Resource): Indices = bySubject.getOrElse(subject, Indices.empty)

  def isObject(node: AnyBlankNode): Boolean = objects.contains(node)

  def use(i: Int): Unit = used.set(i)

  def useAll(indices: Indices): Unit = indices.foreach(used.set)

  def useAll(indices: IntBuffer): Unit = indices.foreach(used.set)

  def isUsed(i: Int): Boolean = used.get(i)

  def unused: Seq[Triple] = {
    val out = Vector.newBuilder[Triple]
    var i = used.nextClearBit(0)
    while (i < triples.size) {
      out.addOne(triples(i))
      i = used.nextClearBit(i + 1)
    }
    out.result()
  }

  /** The members of the RDF list at `node`, or `None` if the list is malformed: a cell is missing
    * `rdf:first` or `rdf:rest`, is not a blank node, or the list loops. Adds the indices of the
    * list's triples to `touched`, unless it is `null`, so the caller can mark them as used once it
    * is done.
    */
  def list(node: Node, touched: IntBuffer): Option[Seq[Node]] = {
    val out = Vector.newBuilder[Node]
    var current = node
    val seen = mutable.HashSet.empty[Node]
    while (current != Rdf.nil) {
      if (!seen.add(current)) return None
      val cell = current match {
        case b: AnyBlankNode => about(b)
        case _ => return None
      }
      var first: Node = null
      var rest: Node = null
      var j = 0
      while (j < cell.length) {
        val i = cell(j)
        val t = triples(i)
        if (t.pred == Rdf.first) {
          first = t.obj
          if (touched ne null) touched.add(i)
        } else if (t.pred == Rdf.rest) {
          rest = t.obj
          if (touched ne null) touched.add(i)
        }
        j += 1
      }
      if ((first eq null) || (rest eq null)) return None
      out.addOne(first)
      current = rest
    }
    Some(out.result())
  }
}

object Graph {

  def apply(triples: IndexedSeq[Triple]): Graph = {
    val builder = new Builder
    triples.foreach(builder.add)
    builder.result()
  }

  /** Indexes the triples pushed into it by subject as they come, for [[result]]. */
  final class Builder extends RdfSink {
    private var ns = Vector.newBuilder[Namespace]
    private var triples = Vector.newBuilder[Triple]
    private var size = 0
    private var bySubject = mutable.HashMap.empty[Resource, Indices]

    /** The subjects, in order of first appearance. */
    private var subjects = mutable.ArrayBuffer.empty[Indices]

    /** Blank nodes used as an object, so they belong to something else. */
    private var objects = mutable.HashSet.empty[AnyBlankNode]

    def namespace(prefix: String, name: String): Unit = ns.addOne(Namespace(prefix, name))

    def triple(subj: Resource, pred: Iri, obj: Node): Unit = add(Triple(subj, pred, obj))

    private[Graph] def add(t: Triple): Unit = {
      triples.addOne(t)
      size += 1
      var indices = bySubject.getOrElse(t.subj, null)
      if (indices eq null) {
        indices = new Indices(t.subj)
        bySubject.update(t.subj, indices)
        subjects.addOne(indices)
      }
      indices.count += 1
      t.obj match {
        case b: AnyBlankNode => objects.addOne(b)
        case _ =>
      }
    }

    /** The namespaces pushed so far. */
    def namespaces: Seq[Namespace] = ns.result()

    /** The graph of the triples pushed so far. The builder starts over empty, so it holds on to
      * nothing of the graph.
      */
    def result(): Graph = {
      val all = triples.result()
      // Put the indices of each subject's triples in one array, grouped by subject.
      val grouped = new Array[Int](size)
      var start = 0
      subjects.foreach { indices =>
        indices.all = grouped
        indices.start = start
        start += indices.count
        indices.count = 0
      }
      var i = 0
      while (i < size) {
        val indices = bySubject(all(i).subj)
        grouped(indices.start + indices.count) = i
        indices.count += 1
        i += 1
      }
      val used = new java.util.BitSet(size)
      subjects.foreach(dropRepeats(_, all, used))
      val graph = new Graph(all, bySubject, subjects, objects, used)
      ns = Vector.newBuilder
      triples = Vector.newBuilder
      size = 0
      bySubject = mutable.HashMap.empty
      subjects = mutable.ArrayBuffer.empty
      objects = mutable.HashSet.empty
      graph
    }
  }

  /** Leaves only the first of each repeated triple in `indices`, marking the others as used. */
  private def dropRepeats(
      indices: Indices,
      triples: IndexedSeq[Triple],
      used: java.util.BitSet,
  ): Unit = {
    val all = indices.all
    val start = indices.start
    val end = start + indices.count
    // A few triples are quicker to compare with each other than to hash.
    val seen = if (indices.count > 16) new mutable.HashSet[Triple] else null
    var kept = start
    var k = start
    while (k < end) {
      val i = all(k)
      val t = triples(i)
      val repeat =
        if (seen ne null) !seen.add(t)
        else {
          var j = start
          while (j < kept && triples(all(j)) != t) j += 1
          j < kept
        }
      if (repeat) used.set(i)
      else {
        all(kept) = i
        kept += 1
      }
      k += 1
    }
    indices.count = kept - start
  }

  /** The indices in [[Graph.triples]] of the triples about one subject, in input order. */
  final class Indices private[Graph] (val subject: Resource) {
    private[Graph] var all: Array[Int] = Array.emptyIntArray
    private[Graph] var start = 0
    private[Graph] var count = 0

    def length: Int = count

    def isEmpty: Boolean = count == 0

    def apply(k: Int): Int = all(start + k)

    def foreach(f: Int => Unit): Unit = {
      var k = start
      val end = start + count
      while (k < end) {
        f(all(k))
        k += 1
      }
    }

    def exists(p: Int => Boolean): Boolean = {
      var k = start
      val end = start + count
      while (k < end && !p(all(k))) k += 1
      k < end
    }
  }

  object Indices {
    val empty: Indices = new Indices(null)
  }
}
