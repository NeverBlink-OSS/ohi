package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.schemaview.*

/** The classes and enums that a generator of Go or Kotlin code writes types for.
  *
  * @param document
  *   the tree root, if a document is a list or a dict of its objects
  */
private[generator] final case class DataDefinitions(
    classes: Seq[ClassView],
    enums: Seq[EnumView],
    document: Option[ClassView],
)

private[generator] object DataDefinitions {

  def apply(pruning: Pruning)(using sv: SchemaView): DataDefinitions = {
    val query = sv.withTypeDesignatorMembers(pruning.derivedQuery(true, true), true, true)
    val classes = sv.sortedClasses.filter(c => !c.isAny && query.reachable(c))
    val enums = sv.enums.values.filter(ev => query.reachable(ev) && definesEnum(ev))
      .toVector.sortBy(ev => sv.elementOrder(ev._enum))
    val document = pruning.treeRootClass
      .filter(r => classes.exists(_.name == r.name))
      .filter { r =>
        r.treeRootInlineType(None) match {
          case InlineType.list | InlineType.dict(_) => true
          case _ => false
        }
      }
    DataDefinitions(classes, enums, document)
  }

  /** Returns whether the file defines a type for [[ev]]. An enum without permissible values is a
    * string instead.
    */
  def definesEnum(ev: EnumView): Boolean = ev._enum.permissibleValues.nonEmpty
}
