package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.runtime.{PrefixMap, named, serializeDefault}
import eu.neverblink.linkml.yaml.LinkmlYamlCodec
import org.virtuslab.yaml.Node

/** @param count
  *   How many relationships each node at this end has.
  */
final case class RelationshipEnd(
    node: Option[String] = None,
    label: Option[String] = None,
    count: Option[Int] = None,
    @named("min_count")
    minCount: Option[Int] = None,
    @named("max_count")
    maxCount: Option[Int] = None,
)

final case class Labels(
    identifier: Option[String] = None,
    implied: Seq[String] = Nil,
    optional: Seq[String] = Nil,
)

final case class Extensions(
    custom: Option[Node] = None,
    indexes: Option[Node] = None,
    display: Option[Node] = None,
)

/** @param name
  *   The key of the property in the database, if it isn't the property's id.
  */
final case class Property(
    @named("type")
    propertyType: Option[String] = None,
    dimension: Option[Int] = None,
    @named("must_exist")
    mustExist: Option[Boolean] = None,
    unique: Option[Boolean] = None,
    key: Option[Boolean] = None,
    extensions: Option[Extensions] = None,
    name: Option[String] = None,
    description: Option[String] = None,
    aliases: Seq[String] = Nil,
    reference: Option[String] = None,
    pattern: Option[String] = None,
    @named("one_of")
    oneOf: Seq[String] = Nil,
)

enum ConstraintType:
  case EXISTS, KEY, PROPERTY_TYPE, UNIQUE

final case class Constraint(
    @named("type")
    constraintType: ConstraintType,
    properties: Seq[String],
    extensions: Option[Extensions] = None,
    name: Option[String] = None,
)

/** @param label
  *   Shorthand for `labels.identifier`.
  */
final case class NodeType(
    label: Option[String] = None,
    labels: Option[Labels] = None,
    properties: Map[String, Property] = Map.empty,
    constraints: Map[String, Constraint] = Map.empty,
    extensions: Option[Extensions] = None,
    description: Option[String] = None,
    aliases: Seq[String] = Nil,
    reference: Option[String] = None,
) {

  def identifierLabel: Option[String] = labels.flatMap(_.identifier).orElse(label)
}

final case class RelationshipType(
    @named("type")
    relationshipType: String,
    from: RelationshipEnd,
    to: RelationshipEnd,
    properties: Map[String, Property] = Map.empty,
    constraints: Map[String, Constraint] = Map.empty,
    extensions: Option[Extensions] = None,
    description: Option[String] = None,
    aliases: Seq[String] = Nil,
    reference: Option[String] = None,
)

final case class GraphModelExtensions(
    @named("data_source_tables")
    dataSourceTables: Option[Node] = None,
    @named("data_source_mappings")
    dataSourceMappings: Option[Node] = None,
    custom: Option[Node] = None,
)

/** @param schema
  *   The URL of the specification version.
  * @param version
  *   The model's own version.
  */
final case class Neo4jOntology(
    @serializeDefault
    schema: String = Neo4jOntology.specUrl,
    version: String,
    id: String,
    name: Option[String] = None,
    description: Option[String] = None,
    nodes: Map[String, NodeType] = Map.empty,
    relationships: Map[String, RelationshipType] = Map.empty,
    extensions: Option[GraphModelExtensions] = None,
)

object Neo4jOntology {
  val specVersion = "1.1.0"
  val specUrl = s"https://neo4j.com/docs/ontology-graph-spec/$specVersion/schema.json"

  private given nodeCodec: LinkmlYamlCodec[Node] = new LinkmlYamlCodec[Node] {
    override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): Node = node

    override def encode(x: Node, skipId: Boolean, prefixes: PrefixMap): Node = x
  }

  given codec: LinkmlYamlCodec[Neo4jOntology] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)
}
