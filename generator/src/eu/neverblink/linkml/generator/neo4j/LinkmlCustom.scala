package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.runtime.named
import eu.neverblink.linkml.yaml.LinkmlYamlCodec
import org.virtuslab.yaml.Node

/** Reads and writes `extensions.custom.linkml`. */
private[neo4j] object LinkmlCustom {
  val key = "linkml"

  /** None if `value` encodes to an empty mapping. */
  def extensions[T](value: T)(using codec: LinkmlYamlCodec[T]): Option[Extensions] =
    codec.encode(value) match {
      case Node.MappingNode(entries, _) if entries.isEmpty => None
      case node =>
        Some(Extensions(custom = Some(Node.MappingNode(Node.ScalarNode(key) -> node))))
    }

  def read[T](custom: Option[Node])(using codec: LinkmlYamlCodec[T]): Option[T] =
    custom.collect { case Node.MappingNode(entries, _) => entries }.flatMap(
      _.collectFirst { case (Node.ScalarNode(`key`, _), value) => codec.decode(value) },
    )

  def readFrom[T](extensions: Option[Extensions])(using LinkmlYamlCodec[T]): Option[T] =
    read(extensions.flatMap(_.custom))
}

/** @param name
  *   Class name, if it differs from the node's label.
  * @param alias
  *   Label, if it differs from the class name. Only for classes without a node.
  */
final case class ClassCustom(
    name: Option[OriginalClass] = None,
    alias: Option[Label] = None,
    @named("is_a")
    isA: Option[OriginalClass] = None,
    mixins: Seq[OriginalClass] = Nil,
    @named("abstract")
    isAbstract: Boolean = false,
    mixin: Boolean = false,
    @named("represents_relationship")
    representsRelationship: Boolean = false,
    @named("tree_root")
    treeRoot: Boolean = false,
    description: Option[String] = None,
    title: Option[String] = None,
)

object ClassCustom {
  given LinkmlYamlCodec[ClassCustom] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)
}

final case class TypeCustom(
    typeof: Option[String] = None,
    base: Option[String] = None,
    uri: Option[String] = None,
    pattern: Option[String] = None,
    @named("minimum_value")
    minimumValue: Option[String] = None,
    @named("maximum_value")
    maximumValue: Option[String] = None,
)

object TypeCustom {
  given LinkmlYamlCodec[TypeCustom] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)
}

/** @param slot
  *   The slot name, if the property's name in the database is different.
  * @param range
  *   Unless the importer derives it from the property type.
  * @param multivalued
  *   Of an `ANY` slot. OGS 3.0.0 has no `LIST<ANY>`.
  * @param pattern
  *   Of an enum slot, as a property can't have both `one_of` and `pattern`.
  */
final case class PropertyCustom(
    slot: Option[String] = None,
    range: Option[String] = None,
    multivalued: Boolean = false,
    key: Boolean = false,
    pattern: Option[String] = None,
    @named("minimum_value")
    minimumValue: Option[String] = None,
    @named("maximum_value")
    maximumValue: Option[String] = None,
    @named("minimum_cardinality")
    minimumCardinality: Option[Int] = None,
    @named("maximum_cardinality")
    maximumCardinality: Option[Int] = None,
    @named("relational_role")
    relationalRole: Option[String] = None,
    title: Option[String] = None,
)

object PropertyCustom {
  given LinkmlYamlCodec[PropertyCustom] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)
}

/** @param slot
  *   The slot on the `from` class, or the slot that holds a relationship class.
  * @param required
  *   The required end slots of the class.
  * @param reversed
  *   Whether the slot is on the `to` class, as for the subject slot of a class that stays a node.
  * @param value
  *   The predicate value of this relationship type.
  * @param title
  *   The title of the slot or the relationship class.
  * @param slotTitle
  *   The title of the slot that inlines the relationship class.
  * @param inverseAlias
  *   The alias of the `inverse` slot, if it isn't ASCII.
  */
final case class RelationshipCustom(
    slot: Option[String] = None,
    @named("class")
    className: Option[String] = None,
    subject: Option[String] = None,
    @named("object")
    obj: Option[String] = None,
    predicate: Option[String] = None,
    @named("predicate_range")
    predicateRange: Option[String] = None,
    value: Option[String] = None,
    nodes: Option[String] = None,
    required: Seq[String] = Nil,
    inverse: Option[String] = None,
    @named("relational_role")
    relationalRole: Option[String] = None,
    reversed: Boolean = false,
    inlined: Boolean = false,
    @named("inlined_as_list")
    inlinedAsList: Boolean = false,
    @named("slot_description")
    slotDescription: Option[String] = None,
    title: Option[String] = None,
    @named("slot_title")
    slotTitle: Option[String] = None,
    @named("inverse_alias")
    inverseAlias: Option[SourceName] = None,
)

object RelationshipCustom {
  given LinkmlYamlCodec[RelationshipCustom] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)
}

/** @param enums
  *   Enums without values, as an empty `one_of` looks the same as none.
  */
final case class ModelCustom(
    id: Option[String] = None,
    classes: Map[String, ClassCustom] = Map.empty,
    types: Map[String, TypeCustom] = Map.empty,
    enums: Seq[String] = Nil,
)

object ModelCustom {
  given LinkmlYamlCodec[ModelCustom] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)
}

/** Maps Neo4j property types to LinkML types. */
private[neo4j] object Neo4jTypes {

  val linkmlTypes: Map[String, String] = Map(
    "STRING" -> "string",
    "INTEGER" -> "integer",
    "FLOAT" -> "float",
    "BOOLEAN" -> "boolean",
    "DATE" -> "date",
    "ZONED DATETIME" -> "datetime",
    "LOCAL TIME" -> "time",
    "ANY" -> "Any",
  )

  /** The closest LinkML type, and whether it is exact. */
  def linkmlType(neo4j: String): (String, Boolean) =
    linkmlTypes.get(neo4j).map(_ -> true).getOrElse {
      val closest = neo4j match {
        case t if t.startsWith("INTEGER") => "integer"
        case t if t.startsWith("FLOAT") => "float"
        case t if t.startsWith("VECTOR<INTEGER") => "integer"
        case t if t.startsWith("VECTOR") => "float"
        case "LOCAL DATETIME" => "datetime"
        case "ZONED TIME" => "time"
        case _ => "string"
      }
      closest -> false
    }

  def list(neo4j: String): String = s"LIST<$neo4j>"

  /** `T` of a `LIST<T>`. */
  def element(neo4j: String): Option[String] =
    Option.when(neo4j.startsWith("LIST<") && neo4j.endsWith(">"))(neo4j.drop(5).dropRight(1))
}
