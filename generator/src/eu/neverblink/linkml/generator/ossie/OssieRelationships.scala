package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.schemaview.*

/** Which relationship classes of a schema can become Ossie relationships, rather than concepts. */
private[generator] final class OssieRelationships(using sv: SchemaView) {

  /** The classes that become relationships of the concepts that hold them. */
  lazy val held: Set[ClassName] =
    sv.sortedClasses.iterator.flatMap(_.sortedAttributeViews)
      .flatMap(av => heldRelationship(av).map(_.cls.name)).toSet

  /** The shape of the class that `av` inlines, if the class becomes an n-ary relationship: it has
    * an object, and other roles or properties that can be roles.
    */
  def heldRelationship(av: AttributeView): Option[RelationshipShape] = av match {
    case held: ClassInlineAttributeView =>
      held.classView.relationshipShape.filter(s =>
        s.subject.isEmpty && s.obj.isDefined && s.nodes.isEmpty && s.predicate.isEmpty &&
          (if s.properties.isEmpty then s.others.nonEmpty else propertiesAsRoles(s)),
      )
    case _ => None
  }

  /** Whether the properties can be roles: they are single-valued, their ranges are not relationship
    * classes, and no slot refers to the class.
    */
  private def propertiesAsRoles(s: RelationshipShape): Boolean =
    s.properties.forall {
      case c: (AttributeView & ClassAttributeView) if c.classView.representsRelationship => false
      case av => !av.slotView.slot.multivalued
    } && !sv.referencedRelationships.contains(s.cls.name)

  /** The shape of `cv`, if it becomes a relationship of its subject's concept. The Neo4j importer
    * makes such classes for relationships with properties.
    */
  def subjectEdge(cv: ClassView): Option[RelationshipShape] =
    cv.relationshipShape.filter(s =>
      cv.isEdge && cv.isConcrete && cv.parents.isEmpty && !cv.hasDescendants &&
        cv.identifier.isEmpty && cv.cls.uniqueKeys.isEmpty && !sv.slotsWithRange.contains(
          cv.name,
        ) &&
        subjectClass(s).exists(c => !c.isAny && !c.representsRelationship) &&
        s.predicate.isEmpty && propertiesAsRoles(s),
    )

  /** The class of the subject, if its range is one class. */
  def subjectClass(s: RelationshipShape): Option[ClassView] = s.subject.collect {
    case c: (AttributeView & ClassAttributeView) if c.rangeAlternatives.isEmpty => c.classView
  }
}
