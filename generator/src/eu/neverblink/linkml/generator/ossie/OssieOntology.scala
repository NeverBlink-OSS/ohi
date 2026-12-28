package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.options.OssieVersion
import eu.neverblink.linkml.generator.util.SourceName
import eu.neverblink.linkml.runtime.{PrefixMap, named, serializeDefault}
import eu.neverblink.linkml.yaml.{DecodeError, LinkmlYamlCodec}
import org.virtuslab.yaml.{Node, StringNode}

/** The name of a concept. */
opaque type ConceptName <: SourceName = SourceName

object ConceptName {
  def apply(name: String): ConceptName = SourceName(name)
  given LinkmlYamlCodec[ConceptName] = SourceName.codec
}

object BuiltInConcept {
  val any = ConceptName("Any")
  val boolean = ConceptName("Boolean")
  val date = ConceptName("Date")
  val dateTime = ConceptName("DateTime")
  val decimal = ConceptName("Decimal")
  val float = ConceptName("Float")
  val integer = ConceptName("Integer")
  val string = ConceptName("String")

  val all: Set[ConceptName] = Set(any, boolean, date, dateTime, decimal, float, integer, string)
  val valueTypes: Set[ConceptName] = all - any
}

enum ConceptType:
  case EntityType, ValueType

enum Multiplicity:
  case ManyToOne, OneToOne

final case class Role(concept: ConceptName, name: Option[SourceName] = None) {

  /** How an expression refers to this role: its name, or the player's name when it has none. */
  def ref: SourceName = name.getOrElse(concept)
}

/** A relationship, declared under the concept that plays its first role.
  *
  * @param name
  *   Unique only within the containing concept - the full identifier is `Concept.name`.
  * @param iri
  *   Global identifier: a full IRI, or a QName over the ontology's `prefixes`.
  * @param roles
  *   The roles after the first. Empty for a unary relationship.
  * @param verbalizes
  *   How to say a link out loud, e.g. `{Person} earns {Salary}`. Ossie requires at least one.
  * @param derivedBy
  *   Not imported, only read to warn about it.
  */
final case class Relationship(
    name: SourceName,
    iri: Option[String] = None,
    description: Option[String] = None,
    roles: Seq[Role] = Nil,
    multiplicity: Option[Multiplicity] = None,
    requires: Seq[String] = Nil,
    verbalizes: Seq[String],
    @named("derived_by")
    derivedBy: Seq[String] = Nil,
) {

  /** What this relationship says, ignoring how it is worded.
    *
    * Two relationships with the same shape say the same thing, which is how an inherited
    * relationship is recognized. Role names are ignored, as they only matter for self-references.
    */
  private[ossie] def shape: Relationship =
    copy(description = None, verbalizes = Nil, roles = roles.map(_.copy(name = None)))
}

/** One component of an ontology: a concept plus the relationships that play their first role in it.
  *
  * @param iri
  *   Global identifier: a full IRI, or a QName over the ontology's `prefixes`.
  * @param extendsConcepts
  *   Supertypes.
  * @param identifyBy
  *   Names of the relationships forming this concept's preferred identifier.
  * @param derivedBy
  *   Not imported, only read to warn about it.
  */
final case class Concept(
    concept: ConceptName,
    @named("type")
    conceptType: ConceptType,
    iri: Option[String] = None,
    description: Option[String] = None,
    @named("extends")
    extendsConcepts: Seq[ConceptName] = Nil,
    @named("identify_by")
    identifyBy: Seq[SourceName] = Nil,
    requires: Seq[String] = Nil,
    relationships: Seq[Relationship] = Nil,
    @named("derived_by")
    derivedBy: Seq[String] = Nil,
)

/** A whole Ossie ontology document.
  *
  * @param version
  *   The spec pins this to one value, so it defaults to it and nothing sets it. `@serializeDefault`
  *   because it has to be written even though it never differs from the default.
  * @param aiContext
  *   Passed through as a node rather than a string, because Ossie accepts either a string or an
  *   object.
  * @param prefixes
  *   Namespaces that the `iri` QNames of concepts and relationships expand against.
  * @param requires
  *   Not imported, only read to warn about it.
  * @param ontologyMappings
  *   Not imported, only read to warn about it.
  */
final case class OssieOntology(
    @serializeDefault
    version: String = OssieOntology.specVersion,
    name: String,
    description: Option[String] = None,
    @named("ai_context")
    aiContext: Option[Node] = None,
    prefixes: Map[String, String] = Map.empty,
    ontology: Seq[Concept],
    requires: Seq[String] = Nil,
    @named("ontology_mappings")
    ontologyMappings: Seq[Node] = Nil,
)

object OssieOntology {
  val specVersion = "0.3.0.dev0"

  private given nodeCodec: LinkmlYamlCodec[Node] = new LinkmlYamlCodec[Node] {
    override def decode(node: Node, id: Option[Any], prefixes: PrefixMap): Node = node

    override def encode(x: Node, skipId: Boolean, prefixes: PrefixMap): Node = x
  }

  // Ossie documents may carry fields that this model does not cover yet, which are then ignored.
  // The keys are those of `v0_3_0_dev0`: `decode` and `encode` rename them for `v0_3_0_dev0_2`.
  given codec: LinkmlYamlCodec[OssieOntology] = LinkmlYamlCodec.derived(extraSlotsAllowed = true)

  /** Read an ontology of either [[OssieVersion]], told apart by the key of the concept list.
    *
    * @throws DecodeError
    *   if `node` isn't an ontology
    */
  def decode(node: Node): OssieOntology = codec.decode(node match {
    case Node.MappingNode(entries, _) if entries.keysIterator.exists(isKey(_, "concepts")) =>
      if entries.keysIterator.exists(isKey(_, "ontology")) then
        throw DecodeError("An ontology has either `ontology` or `concepts`, not both", node.pos)
      renamed(node, "concepts" -> "ontology", "name" -> "concept")
    case _ => node
  })

  /** Write an ontology with the keys of `version`. */
  def encode(ontology: OssieOntology, version: OssieVersion): Node = {
    val node = codec.encode(ontology)
    version match {
      case OssieVersion.V0_3_0Dev0 => node
      case OssieVersion.V0_3_0Dev0_2 => renamed(node, "ontology" -> "concepts", "concept" -> "name")
    }
  }

  /** `root` with the key of its concept list renamed, and the key naming each concept in it. */
  private def renamed(root: Node, list: (String, String), name: (String, String)): Node =
    renameKey(
      root,
      list,
      {
        case s: Node.SequenceNode => Node.SequenceNode(s.nodes.map(renameKey(_, name))*)
        case other => other
      },
    )

  /** `node` with the key `key._1` renamed to `key._2`, and its value changed by `value`.
    *
    * The new nodes have no source position, as scala-yaml only lets its own package set one.
    */
  private def renameKey(node: Node, key: (String, String), value: Node => Node = identity): Node =
    node match {
      case m: Node.MappingNode =>
        Node.MappingNode(m.mappings.map {
          case (k, v) if isKey(k, key._1) => StringNode(key._2) -> value(v)
          case kv => kv
        })
      case _ => node
    }

  private def isKey(node: Node, key: String): Boolean = node match {
    case Node.ScalarNode(`key`, _) => true
    case _ => false
  }
}
