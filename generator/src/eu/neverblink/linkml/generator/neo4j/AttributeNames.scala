package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.schemaview.{BaseName, Case, ClassName, SlotName}

import scala.collection.mutable

/** Attribute names for all classes. Different attributes of a class and its ancestors get different
  * names. The same attribute gets one name in all of them, so that it can override itself.
  */
private[neo4j] object AttributeNames {

  enum Kind:
    case Property, Relationship, Holder, Inverse

  /** An attribute in the source. */
  final case class Source(kind: Kind, name: SourceName)

  /** @param element
    *   The ID of the element, for warnings.
    * @param wanted
    *   The name if nothing else has it.
    * @param fixed
    *   Whether the name comes from the generator's custom data, so it can't change.
    * @param generated
    *   Whether the generator wrote this attribute. Such a property and relationship with one name
    *   in different classes are the same slot, with another range.
    */
  final case class Use(
      element: String,
      cls: ClassName,
      source: Source,
      wanted: SlotName,
      fixed: Boolean,
      generated: Boolean,
  )

  /** Finds classes that inherit from each other.
    *
    * @param parents
    *   Parents of each class. Can leave out classes without parents.
    */
  final class Hierarchy(parents: collection.Map[ClassName, Set[ClassName]]) {

    /** The class and its descendants, by class. */
    private lazy val descendants: mutable.HashMap[ClassName, mutable.HashSet[ClassName]] = {
      val out = mutable.HashMap.empty[ClassName, mutable.HashSet[ClassName]]
      parents.keysIterator.foreach { cls =>
        def add(ancestor: ClassName): Unit =
          if out.getOrElseUpdate(ancestor, mutable.HashSet(ancestor)).add(cls) || ancestor == cls
          then parents.get(ancestor).foreach(_.foreach(p => if p != cls then add(p)))
        add(cls)
      }
      out
    }

    /** Splits the group into parts whose classes have a common descendant, directly or through
      * other classes of the part.
      */
    def related[T](group: Iterable[T])(cls: T => ClassName): Iterable[Iterable[T]] = {
      val parent = mutable.HashMap.empty[ClassName, ClassName]
      def root(c: ClassName): ClassName = {
        val p = parent.getOrElseUpdate(c, c)
        if p == c then c
        else {
          val r = root(p)
          parent(c) = r
          r
        }
      }
      group.iterator.map(cls).distinct.foreach { c =>
        descendants.get(c).foreach(_.foreach(d => parent(root(d)) = root(c)))
      }
      group.groupBy(u => root(cls(u))).values
    }
  }

  /** The names that differ from the wanted ones. */
  def renames(uses: Seq[Use], hierarchy: Hierarchy): Map[(ClassName, Source), SlotName] = {
    // Many classes repeat a name, so get the base once for each
    val byBase = uses.groupBy(_.wanted).toSeq.groupMap((w, _) => Case.base(w))(_._2)
    val out = Map.newBuilder[(ClassName, Source), SlotName]
    byBase.valuesIterator.foreach { parts =>
      val first = parts.head.head
      val clash = parts.sizeIs > 1 || parts.head.exists(_.source != first.source)
      if clash then
        hierarchy.related(parts.flatten)(_.cls)
          .foreach(assign(_, byBase.contains, (u, name) => out += (u.cls, u.source) -> name))
    }
    out.result()
  }

  /** The `types` that a property of a related class has as its name. Both are class and name. */
  def sharedWithProperty(
      types: Seq[(ClassName, SourceName)],
      properties: => Seq[(ClassName, SourceName)],
      hierarchy: Hierarchy,
  ): Set[(ClassName, SourceName)] =
    if types.isEmpty then Set.empty
    else {
      val propertiesByName = properties.groupBy(_._2)
      types.distinct.groupBy(_._2).iterator.flatMap { (name, own) =>
        val classes = propertiesByName.getOrElse(name, Nil).map(_._1).toSet
        hierarchy.related(own.map(_._1) ++ classes)(identity)
          .filter(_.exists(classes)).flatten.map(_ -> name)
      }.toSet
    }

  private def assign(
      uses: Iterable[Use],
      wantedBase: BaseName => Boolean,
      rename: (Use, SlotName) => Unit,
  ): Unit = {
    val taken = mutable.HashMap.empty[BaseName, Vector[Use]].withDefaultValue(Vector.empty)
    uses.groupBy(_.source).toSeq
      .map((source, own) => (source, own.toVector.sortBy(!_.fixed)))
      .sortBy((source, own) => (!own.head.fixed, source.kind.ordinal, source.name))
      .foreach { (_, own) =>
        val classes = own.iterator.map(_.cls).toSet
        val written = own.forall(_.generated)
        def free(name: SlotName) =
          taken(Case.base(name)).forall(u => u.generated && written && !classes(u.cls))
        val wanted = own.head.wanted
        val name =
          if own.head.fixed || free(wanted) then wanted
          else
            Iterator.from(2).map(n => SlotName(s"${wanted}_$n"))
              .find(n => !wantedBase(Case.base(n)) && free(n)).get
        taken(Case.base(name)) ++= own
        own.foreach(u => if !u.fixed && u.wanted != name then rename(u, name))
      }
  }
}
