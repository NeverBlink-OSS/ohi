package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.options.Neo4jSpecVersion
import eu.neverblink.linkml.generator.util.{Renamer, SourceName, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.*

import java.util.Locale
import scala.collection.mutable

/** Names in the database:
  *   - a class is a label, or a relationship type if its objects become relationships
  *   - a slot is a property, or a relationship type if its range is a class
  *   - types and enums keep their names, which only LinkML's own metadata in the document has
  *
  * An importer had to encode the name of an element if its `alias` is not ASCII, so labels and
  * relationship types get the alias back.
  */
final class Neo4jRenamer(version: Neo4jSpecVersion = Neo4jSpecVersion.V3_0_0)(using SchemaView)
    extends Renamer {
  import Neo4jRenamer.*

  /** The classes whose objects become relationships. */
  lazy val edges: Seq[ClassView] =
    sv.sortedClasses.filter(c => !c.isAny && c.isConcrete && c.isEdge)

  private lazy val edgeNames: Set[ClassName] = edges.map(_.name).toSet

  def isEdge(cv: ClassView): Boolean = edgeNames(cv.name)

  /** The label or relationship type of a class. The relationships of a class can also be named
    * after the values of its predicate, or the slot that holds them.
    */
  override def className(el: ClassView): TargetName =
    TargetName((if isEdge(el) then relationshipType(el) else label(el)).verbatim)

  // Relationship types and labels can share a name
  private lazy val originalLabels: Map[ClassName, SourceName] =
    SourceName.originals(
      sv.sortedClasses.filterNot(c => c.isAny || isEdge(c)).map(c => c.name -> c.cls.alias),
    )

  /** Whether the label is the alias of the class rather than its name. */
  def isRelabelled(cv: ClassView): Boolean = originalLabels.contains(cv.name)

  def label(cv: ClassView): Label =
    Label(originalLabels.get(cv.name).fold(cv.name)(_.verbatim))

  def relationshipType(cv: ClassView): RelType = typeOf(cv.name, cv.cls.alias)
  def relationshipType(slot: SlotView): RelType = typeOf(slot.name, slot.slot.alias)

  /** The type of the relationships with this value of the predicate. */
  def relationshipType(pv: PermissibleValue): RelType = typeOf(pv.text, pv.alias)

  /** The non-ASCII alias, else the name in UPPER_SNAKE case. */
  private def typeOf(name: String, alias: Option[String]): RelType =
    RelType(SourceName.original(alias).fold(upperSnake(name))(_.verbatim))

  /** The slots of a class that become properties. */
  def propertiesOf(cv: ClassView): Seq[AttributeView] =
    cv.relationshipShape.filter(_ => isEdge(cv)).fold(cv.sortedAttributeViews)(shape =>
      shape.properties ++ shape.predicate.filterNot(_.isInstanceOf[EnumAttributeView]),
    ).filter(isScalar)

  /** The name of each property of one node or relationship: its alias, or else its name. In OGS
    * 3.0.0 the names are keys, so an alias that is the name of another property is left out.
    */
  def propertyNames(properties: Seq[AttributeView]): Map[SlotName, TargetName] = {
    val names = properties.map(_.slotView.name: String).toSet
    val taken = mutable.Set.empty[String]
    properties.map { av =>
      val name = av.slotView.name
      val alias = av.slotView.slot.alias.filter(a =>
        version == Neo4jSpecVersion.V1_1_0 || a == name || !names(a) && !taken(a),
      )
      val key = TargetName(alias.getOrElse(name))
      taken += key
      name -> key
    }.toMap
  }

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName = {
    val name = SlotName(attr.name)
    propertyNames(propertiesOf(el)).getOrElse(name, slotName(el.derivedAttributes(name)))
  }

  override def slotName(el: SlotView): TargetName = el.derivedRange.resolve match {
    case Some(cv: ClassView) if !cv.isAny => TargetName(relationshipType(el).verbatim)
    case _ => slotDataName(el)
  }

  override def typeName(el: TypeView): TargetName = TargetName(el.name)
  override def enumName(el: EnumView): TargetName = TargetName(el.name)
  override def functionName(el: FunctionView): TargetName = TargetName(el.baseName)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    TargetName(SourceName.original(pv.alias).fold(pv.text)(_.verbatim))

  override protected def valuesAreData: Boolean = true
}

object Neo4jRenamer {

  def upperSnake(name: String): String = Case.base(name).toUpperCase(Locale.ROOT)

  /** Whether none of the slot's ranges is a class. */
  def isScalar(av: AttributeView): Boolean =
    (if av.rangeAlternatives.isEmpty then Seq(av) else av.rangeAlternatives).forall {
      case _: TypeAttributeView | _: EnumAttributeView | _: AnyView => true
      case _ => false
    }
}
