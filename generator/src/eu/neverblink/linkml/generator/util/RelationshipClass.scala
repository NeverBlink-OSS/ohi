package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.metamodel.{ClassDefinition, RelationalRoleEnum, SlotDefinition}
import eu.neverblink.linkml.runtime.{PlainText, Reference, Stringify}
import eu.neverblink.linkml.schemaview.{Case, ClassName, ElementName}

import scala.collection.immutable.VectorMap

/** Helpers for classes with `represents_relationship`: importers build such classes with them, and
  * generators and importers convert `relational_role` values to and from text.
  */
object RelationshipClass {

  /** A slot for one end of a relationship class.
    *
    * @param name
    *   The slot name, such as `employee`.
    * @param range
    *   The class of the node at this end.
    * @param role
    *   The `relational_role`, such as `SUBJECT` for the start of the relationship.
    * @param required
    *   Whether each relationship must have this end.
    */
  def end(
      name: String,
      range: String,
      role: RelationalRoleEnum,
      required: Boolean = true,
  ): SlotDefinition =
    SlotDefinition(
      name = name,
      range = Some(Reference(range)),
      relationalRole = Some(role),
      required = required,
    )

  /** A class with `represents_relationship`, with the slots of `ends` and then of `properties` as
    * attributes.
    *
    * @param ends
    *   The slots with a `relational_role`, usually made with [[end]].
    * @param properties
    *   The other slots: the properties of the relationship.
    * @param ranked
    *   Whether to rank the slots, for sources where their order matters.
    */
  def apply(
      name: String,
      ends: Seq[SlotDefinition],
      properties: Seq[SlotDefinition] = Nil,
      description: Option[String] = None,
      ranked: Boolean = false,
  ): ClassDefinition =
    ClassDefinition(
      name = name,
      description = description.map(PlainText.apply),
      representsRelationship = true,
      attributes = VectorMap.from((ends ++ properties).zipWithIndex.map { (s, i) =>
        s.name -> (if ranked then s.copy(rank = s.rank.orElse(Some(i + 1))) else s)
      }),
    )

  /** A slot that holds the relationships of the class `cls` inlined. It goes on the class of the
    * start node, so `cls` needs no `SUBJECT` slot.
    *
    * @param multivalued
    *   Whether a node can have several of these relationships.
    * @param asList
    *   For a multivalued slot: whether to inline the relationships as a list, rather than as a
    *   dictionary by key.
    */
  def held(
      name: String,
      cls: String,
      multivalued: Boolean,
      asList: Boolean = true,
  ): SlotDefinition =
    SlotDefinition(
      name = name,
      range = Some(Reference(cls)),
      multivalued = multivalued,
      inlined = !multivalued || !asList,
      inlinedAsList = multivalued && asList,
    )

  /** The text of `role` in a schema, such as `OTHER_ROLE`. */
  def roleText(role: RelationalRoleEnum): String =
    summon[Stringify[RelationalRoleEnum]].stringify(role)

  private val roles: Map[String, RelationalRoleEnum] = Seq(
    RelationalRoleEnum.Subject,
    RelationalRoleEnum.Object,
    RelationalRoleEnum.Predicate,
    RelationalRoleEnum.Node,
    RelationalRoleEnum.OtherRole,
  ).map(r => roleText(r) -> r).toMap

  /** The role that `text` names, such as `OTHER_ROLE`. None if it names no role. */
  def role(text: String): Option[RelationalRoleEnum] = roles.get(text)

  /** A class name made of `parts`, such as `FlightRegistersLongitudeSeries` for `Flight` and
    * `registers_longitude_series`.
    */
  def nameOf(parts: ElementName*): ClassName =
    ClassName(parts.map(p => Case.baseToPascal(Case.base(p))).mkString)
}
