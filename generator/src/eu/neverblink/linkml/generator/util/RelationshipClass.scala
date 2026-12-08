package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.metamodel.{ClassDefinition, RelationalRoleEnum, SlotDefinition}
import eu.neverblink.linkml.runtime.{PlainText, Reference, Stringify}
import eu.neverblink.linkml.schemaview.Case

import scala.collection.immutable.VectorMap

/** Builds `represents_relationship` classes for importers. */
object RelationshipClass {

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

  /** @param ranked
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

  /** An inlined slot on the subject class that holds its `cls` relationships. */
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

  /** Such as `OTHER_ROLE`. */
  def roleText(role: RelationalRoleEnum): String =
    summon[Stringify[RelationalRoleEnum]].stringify(role)

  private val roles: Map[String, RelationalRoleEnum] = Seq(
    RelationalRoleEnum.Subject,
    RelationalRoleEnum.Object,
    RelationalRoleEnum.Predicate,
    RelationalRoleEnum.Node,
    RelationalRoleEnum.OtherRole,
  ).map(r => roleText(r) -> r).toMap

  def role(text: String): Option[RelationalRoleEnum] = roles.get(text)

  /** A class name made of `parts`, such as `FlightRegistersLongitudeSeries` for `Flight` and
    * `registers_longitude_series`.
    */
  def nameOf(parts: String*): String = parts.map(p => Case.baseToPascal(Case.base(p))).mkString
}
