package eu.neverblink.linkml.schemaview

import eu.neverblink.linkml.metamodel.RelationalRoleEnum

import scala.collection.mutable

/** The slots of a class with `represents_relationship`, by role.
  *
  * Without an explicit `SUBJECT`, `OBJECT` or `PREDICATE`, the first slot with URI `rdf:subject`
  * etc., or else with that name, gets the role. Later slots with one of these roles count as
  * `OTHER_ROLE`.
  *
  * @param properties
  *   The slots without a role.
  */
final case class RelationshipShape(
    cls: ClassView,
    subject: Option[AttributeView],
    obj: Option[AttributeView],
    predicate: Option[AttributeView],
    nodes: Seq[AttributeView],
    others: Seq[AttributeView],
    properties: Seq[AttributeView],
) {

  /** Whether the relationship joins exactly two nodes, like a property graph edge. */
  def isBinary: Boolean =
    others.isEmpty && (nodes match {
      case Seq() => obj.isDefined
      case Seq(node) => subject.isEmpty && obj.isEmpty && RelationshipShape.holdsTwo(node)
      case _ => false
    })

  def isSymmetric: Boolean = nodes.nonEmpty
}

object RelationshipShape {
  private val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"

  private val implicitRoles: Seq[(RelationalRoleEnum, String)] = Seq(
    RelationalRoleEnum.Subject -> "subject",
    RelationalRoleEnum.Object -> "object",
    RelationalRoleEnum.Predicate -> "predicate",
  )

  private[schemaview] def of(cls: ClassView): RelationshipShape = {
    val slots = cls.sortedAttributeViews
    val roles = mutable.LinkedHashMap.empty[String, RelationalRoleEnum]
    def name(av: AttributeView) = av.slotView.name
    slots.foreach(av => av.slotView.slot.relationalRole.foreach(roles(name(av)) = _))
    def claimed(role: RelationalRoleEnum) = roles.valuesIterator.contains(role)
    for (role, roleName) <- implicitRoles if !claimed(role) do {
      def free(rule: AttributeView => Boolean) =
        slots.find(av => !roles.contains(name(av)) && rule(av))
      free(_.slotView.uriStr == rdf + roleName).orElse(free(_.slotView.name == roleName))
        .foreach(av => roles(name(av)) = role)
    }

    val first = mutable.Map.empty[RelationalRoleEnum, AttributeView]
    val nodes, others, properties = Vector.newBuilder[AttributeView]
    slots.foreach { av =>
      roles.get(name(av)) match {
        case None => properties += av
        case Some(RelationalRoleEnum.Node) => nodes += av
        case Some(RelationalRoleEnum.OtherRole) => others += av
        case Some(role) => if first.contains(role) then others += av else first(role) = av
      }
    }
    RelationshipShape(
      cls,
      first.get(RelationalRoleEnum.Subject),
      first.get(RelationalRoleEnum.Object),
      first.get(RelationalRoleEnum.Predicate),
      nodes.result(),
      others.result(),
      properties.result(),
    )
  }

  private def holdsTwo(node: AttributeView): Boolean = {
    val slot = node.slotView.slot
    slot.multivalued && (slot.exactCardinality.contains(2) ||
      slot.maximumCardinality.contains(2) && slot.minimumCardinality.contains(2))
  }
}
