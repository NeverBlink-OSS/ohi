package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.util.{Renamer, SourceName, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.runtime.FullIri
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Ossie naming.
  *
  * Classes, enums, and named types become concepts in PascalCase. An importer had to encode the
  * name of an element if its `alias` is not ASCII, so the concept gets the alias back, unless
  * several concepts have it. Relationships have the name of the slot in the data. A class that
  * becomes a relationship has a name in snake_case or its non-ASCII alias.
  */
final class OssieRenamer(using SchemaView) extends Renamer {
  private val shapes = OssieRelationships()

  /** The name of a class: as a relationship if it becomes one when nothing is pruned, and as a
    * concept otherwise.
    */
  override def className(el: ClassView): TargetName =
    TargetName((if edges(el.name) then edgeName(el) else conceptName(el)).verbatim)

  override def typeName(el: TypeView): TargetName = TargetName(conceptName(el).verbatim)

  override def enumName(el: EnumView): TargetName = TargetName(conceptName(el).verbatim)

  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)

  override def slotName(el: SlotView): TargetName = slotDataName(el)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    permissibleValueDataName(el, pv)

  override protected def valuesAreData: Boolean = true

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName =
    TargetName(relationshipName(el, el.derivedAttributes(SlotName(attr.name))).verbatim)

  /** The name of the relationship for the derived slot of the class. */
  def relationshipName(cv: ClassView, slot: SlotView): SourceName =
    SourceName(
      if slot.slot.alias.isDefined then slotDataName(slot)
      else memberOf(slot.uriStr, cv).fold(slotDataName(slot))(_._2),
    )

  /** The class and relationship name in a slot IRI of the form `<default IRI of the class>.<name>`,
    * for the class or an ancestor. The Ossie importer gives relationships without an `iri` such
    * IRIs.
    */
  def memberOf(iri: FullIri, cv: ClassView): Option[(ClassView, String)] =
    // Only an IRI with a `.` after its last `/` and `#` can have that form.
    if iri.lastIndexOf('.') < math.max(iri.lastIndexOf('/'), iri.lastIndexOf('#')) then None
    else
      cv.ancestorsWithSelf.iterator.map(a => (a, ownerIri(a))).collectFirst {
        case (a, owner)
            if iri.startsWith(owner) && iri.length > owner.length &&
              !iri.substring(owner.length).exists(c => c == '/' || c == '#') =>
          (a, iri.substring(owner.length))
      }

  /** The start of the relationship IRIs of a class. */
  private def ownerIri(cv: ClassView): String =
    ownerIris.getOrElseUpdate(cv.name, cv.modelUri.original + ".")

  // Cached for speed: [[memberOf]] reads them for every slot
  private val ownerIris = mutable.HashMap.empty[ClassName, String]

  /** The relationship name for a class that becomes a relationship of its subject's concept. */
  def edgeName(cv: ClassView): SourceName =
    SourceName.original(cv.cls.alias).getOrElse(SourceName(Case.base(cv.name)))

  /** The classes of `candidates` that become relationships of their subject's concept, with their
    * shape and the class of the subject. A class whose name clashes with another relationship of
    * the subject stays a concept.
    */
  def edgesAmong(candidates: Seq[ClassView]): Seq[(ClassView, RelationshipShape, ClassView)] = {
    val names = candidates.map(_.name).toSet
    val found = candidates.flatMap(cv =>
      shapes.subjectEdge(cv).flatMap(s =>
        shapes.subjectClass(s).filter(c => names(c.name)).map((cv, s, _)),
      ),
    )
    val counts =
      found.groupMapReduce((cv, _, subject) => (subject.name, edgeName(cv)))(_ => 1)(_ + _)
    found.filter { (cv, _, subject) =>
      val name = edgeName(cv)
      counts((subject.name, name)) == 1 &&
      !subject.derivedAttributes.contains(SlotName.from(Case.base(cv.name))) &&
      !subject.sortedAttributeViews.exists(a => relationshipName(subject, a.slotView) == name)
    }
  }

  private lazy val edges: Set[ClassName] =
    edgesAmong(sv.sortedClasses.filter(cv => !cv.isAny && !shapes.held(cv.name)))
      .map(_._1.name).toSet

  /** The elements that become concepts with each non-ASCII alias. */
  private lazy val aliases: Map[SourceName, Set[ElementName]] = {
    val classes = sv.classes.values.filterNot(c => c.isAny || shapes.held(c.name) || edges(c.name))
    (classes ++ sv.enums.values ++ sv.types.values.filterNot(_.isPrimitive))
      .flatMap(el => originalOf(el).map(_ -> el.name)).groupMap(_._1)(_._2).view
      .mapValues(_.toSet).toMap
  }

  private def originalOf(el: ElementView[?, ?]): Option[SourceName] =
    SourceName.original(el match {
      case cv: ClassView => cv.cls.alias
      case ev: EnumView => ev._enum.alias
      case tv: TypeView => tv._type.alias
      case _ => None
    })

  /** The name of a class, enum or type as a concept. */
  def conceptName(el: ElementView[?, ?]): ConceptName =
    ConceptName(
      originalOf(el).filter(a => aliases.getOrElse(a, Set.empty).forall(_ == el.name))
        .fold(Case.baseToPascal(el.baseName))(_.verbatim),
    )

  /** The name of the class for the slots that no class has: `Thing`, or with a number if that is
    * `taken`.
    */
  def thingName(taken: ConceptName => Boolean): ClassName =
    ("Thing" +: LazyList.from(2).map(i => s"Thing$i")).find(n => !taken(ConceptName(n)))
      .map(n => ClassName(n)).get
}
