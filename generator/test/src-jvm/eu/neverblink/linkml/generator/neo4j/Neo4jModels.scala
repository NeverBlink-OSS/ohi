package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.importwarnings.*
import io.circe.Json
import io.circe.parser.parse
import org.neo4j.spec.graph.GraphSpec
import org.neo4j.spec.graph.validate.Validations

import scala.jdk.CollectionConverters.*

/** Compares Neo4j models before and after a round trip. Parses them with the upstream library and
  * keys nodes and relationships by label and type, as ids can change.
  */
object Neo4jModels {

  /** The model as JSON, with shorthand expanded. */
  def longhand(text: String): Json = {
    val model = GraphSpec.yaml().decodeFromString(text)
    parse(GraphSpec.json().encodeToString(model)).fold(throw _, identity)
  }

  /** Errors from the upstream Core validation. */
  def coreIssues(text: String): Seq[String] =
    GraphSpec.yaml().decodeFromString(text).validate(Validations.core()).asScala.toSeq
      .map(i => s"${i.getCode} at ${i.getPath}: ${i.getMessage}")

  /** A node without its id, constraint names and extensions. */
  final case class Node(
      implied: Set[String],
      optional: Set[String],
      properties: Map[String, Json],
      constraints: Set[(String, Seq[String])],
      about: Json,
  )

  /** A relationship's type and the labels of its ends. */
  final case class Ends(relationshipType: String, from: String, to: String)

  final case class Rel(
      fromCounts: (Option[Int], Option[Int]),
      toCounts: (Option[Int], Option[Int]),
      properties: Map[String, Json],
      constraints: Set[(String, Seq[String])],
      about: Json,
  )

  final case class Model(about: Json, nodes: Map[String, Node], relationships: Map[Ends, Rel])

  private def obj(j: Json, key: String): Map[String, Json] =
    j.hcursor.downField(key).focus.flatMap(_.asObject).map(_.toMap).getOrElse(Map.empty)

  private def str(j: Json, key: String): Option[String] =
    j.hcursor.downField(key).as[String].toOption

  private def strs(j: Json, path: String*): Seq[String] =
    path.foldLeft[io.circe.ACursor](j.hcursor)((c, k) => c.downField(k)).as[Seq[String]].getOrElse(
      Nil,
    )

  private def int(j: Json, key: String): Option[Int] = j.hcursor.downField(key).as[Int].toOption

  private def without(j: Json, keys: String*): Json =
    j.mapObject(o => keys.foldLeft(o)(_.remove(_)))

  /** (type, properties) of each constraint, except `PROPERTY_TYPE` and `EXISTS` covered by a key.
    */
  private def constraints(j: Json): Set[(String, Seq[String])] = {
    val all =
      obj(j, "constraints").values.map(c => (str(c, "type").get, strs(c, "properties"))).toSet
    val keyed = all.collect { case ("KEY", ps) => ps }.flatten
    all.filterNot((t, ps) => t == "EXISTS" && ps.forall(keyed.contains) || t == "PROPERTY_TYPE")
  }

  private def properties(j: Json): Map[String, Json] =
    obj(j, "properties").view.mapValues(p => without(p, "extensions")).toMap

  private def counts(end: Json): (Option[Int], Option[Int]) =
    int(end, "count").fold((int(end, "min_count"), int(end, "max_count")))(c => (Some(c), Some(c)))

  private def label(n: Json): String =
    n.hcursor.downField("labels").downField("identifier").as[String].toOption
      .orElse(str(n, "label")).getOrElse("")

  /** The model, keyed by labels and types instead of ids. */
  def model(text: String): Model = {
    val j = longhand(text)
    val nodes = obj(j, "nodes")
    def endLabel(end: Json) =
      str(end, "node").flatMap(nodes.get).map(label).orElse(str(end, "label")).getOrElse("")
    Model(
      about = without(j, "nodes", "relationships", "extensions", "id", "schema"),
      nodes = nodes.map { (id, n) =>
        Some(label(n)).filter(_.nonEmpty).getOrElse(s"#$id") -> Node(
          implied = strs(n, "labels", "implied").toSet,
          optional = strs(n, "labels", "optional").toSet,
          properties = properties(n),
          constraints = constraints(n),
          about = without(n, "labels", "properties", "constraints", "extensions"),
        )
      }.toMap,
      relationships = obj(j, "relationships").values.map { r =>
        val from = r.hcursor.downField("from").focus.get
        val to = r.hcursor.downField("to").focus.get
        Ends(str(r, "type").get, endLabel(from), endLabel(to)) -> Rel(
          fromCounts = counts(from),
          toCounts = counts(to),
          properties = properties(r),
          constraints = constraints(r),
          about = without(r, "type", "from", "to", "properties", "constraints", "extensions"),
        )
      }.toMap,
    )
  }

  /** Removes from `m` what the warnings say the importer drops or changes. The warnings use the ids
    * in `original`.
    */
  def withoutWarned(m: Model, original: String, warnings: Seq[ImportWarning]): Model = {
    val j = longhand(original)
    val nodes = obj(j, "nodes")
    val named = warnings.collect { case u: UnlabelledNode => u.graphElement -> u.classLabel }.toMap
    def labelOf(id: String) = nodes.get(id).map(label).filter(_.nonEmpty).orElse(named.get(id))
    def endsOf(id: String): Option[Ends] =
      obj(j, "relationships").get(id).map { r =>
        def end(key: String) = r.hcursor.downField(key).focus.get
        def endLabel(e: Json) =
          str(e, "node").flatMap(labelOf).orElse(str(e, "label")).getOrElse("")
        Ends(str(r, "type").get, endLabel(end("from")), endLabel(end("to")))
      }
    def withoutType(props: Map[String, Json], id: String) =
      props.updatedWith(id)(_.map(without(_, "type", "dimension")))
    def withoutValues(props: Map[String, Json], id: String) =
      props.updatedWith(id)(_.map(without(_, "one_of")))
    // The importer reads a key it can't make an identifier as required slots and a unique key
    def keysAsUnique(cs: Set[(String, Seq[String])]) = cs.flatMap {
      case ("KEY", ps) => ("UNIQUE", ps) +: ps.map(p => ("EXISTS", Seq(p)))
      case c => Seq(c)
    }
    def property(acc: Model, element: String, change: Map[String, Json] => Map[String, Json]) =
      labelOf(element) match {
        case Some(l) =>
          acc.copy(nodes =
            acc.nodes.updatedWith(l)(_.map(n => n.copy(properties = change(n.properties)))),
          )
        case None =>
          endsOf(element).fold(acc)(e =>
            acc.copy(relationships =
              acc.relationships.updatedWith(e)(
                _.map(r => r.copy(properties = change(r.properties))),
              ),
            ),
          )
      }
    def split(graphElement: String) = {
      val i = graphElement.lastIndexOf('.')
      (graphElement.take(i), graphElement.drop(i + 1))
    }
    // The other warnings use the labels that unlabelled nodes get
    val (unlabelled, others) = warnings.partition(_.isInstanceOf[UnlabelledNode])
    (unlabelled ++ others).foldLeft(m) { (acc, w) =>
      w match {
        case o: OptionalLabel =>
          labelOf(o.graphElement).fold(acc)(l =>
            acc.copy(nodes = acc.nodes.updatedWith(l)(_.map(_.copy(optional = Set.empty)))),
          )
        case c: CountWithoutSlot =>
          endsOf(c.graphElement).fold(acc)(e =>
            acc.copy(relationships =
              acc.relationships.updatedWith(e)(
                _.map(r =>
                  if c.end == "from" then r.copy(fromCounts = (None, None))
                  else r.copy(toCounts = (None, None)),
                ),
              ),
            ),
          )
        case g: MergedRelationships =>
          // The importer keeps only the ends of merged relationships
          val ends = g.relationships.flatMap(endsOf).toSet
          acc.copy(relationships =
            acc.relationships.map((e, r) =>
              if ends(e) then e -> Rel((None, None), (None, None), Map.empty, Set.empty, Json.obj())
              else e -> r,
            ),
          )
        case a: AnyNodeEnd =>
          endsOf(a.graphElement).fold(acc)(e => acc.copy(relationships = acc.relationships - e))
        case u: UnderivableRelationshipType =>
          endsOf(u.graphElement).fold(acc)(e => acc.copy(relationships = acc.relationships - e))
        case p: InexactPropertyType =>
          val (element, id) = split(p.graphElement)
          property(acc, element, withoutType(_, id))
        case v: NonStringValues =>
          val (element, id) = split(v.graphElement)
          property(acc, element, withoutValues(_, id))
        case u: UnlabelledNode =>
          acc.nodes.get(s"#${u.graphElement}").fold(acc)(n =>
            acc.copy(nodes = acc.nodes - s"#${u.graphElement}" + (u.classLabel -> n)),
          )
        case c: InexpressibleConstraint =>
          labelOf(c.graphElement) match {
            case Some(l) =>
              acc.copy(nodes =
                acc.nodes.updatedWith(l)(
                  _.map(n => n.copy(constraints = keysAsUnique(n.constraints))),
                ),
              )
            case None =>
              endsOf(c.graphElement).fold(acc)(e =>
                acc.copy(relationships =
                  acc.relationships.updatedWith(e)(
                    _.map(r => r.copy(constraints = keysAsUnique(r.constraints))),
                  ),
                ),
              )
          }
        case _ => acc
      }
    }
  }

  /** `original` and its round trip `back`, both without what the importer warned about. */
  def compared(original: String, back: String, warnings: Seq[ImportWarning]): (Model, Model) = {
    val before = withoutWarned(model(original), original, warnings)
    val after = withoutWarned(model(back), original, warnings)
    // A relationship type between only some pairs of nodes comes back allowing all pairs
    if warnings.exists(_.isInstanceOf[SomeEndPairs]) then
      (
        before,
        after.copy(relationships =
          after.relationships.filter((k, _) => before.relationships.contains(k)),
        ),
      )
    else (before, after)
  }
}
