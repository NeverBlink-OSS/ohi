package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** The classes and enums that a generator of classes for JSON data writes.
  *
  * @param query
  *   what is left of the schema after pruning
  * @param document
  *   the tree root and the name of the type of a whole document, if that is a list or a dict
  */
private[generator] final class GeneratedTypes private (
    val query: SchemaReachabilityQuery,
    val classes: Seq[ClassView],
    val enums: Seq[EnumView],
    val document: Option[(ClassView, TargetName)],
) {
  private val names: Set[ClassName] = classes.map(_.name).toSet
  private val interfaces: mutable.HashMap[ClassName, Boolean] = mutable.HashMap.empty

  def contains(cls: ClassView): Boolean = names(cls.name)

  /** Returns the generated classes that have this class in `is_a` or `mixins`. */
  def subclassesOf(cls: ClassView): Seq[ClassView] = cls.children.filter(contains).toSeq

  /** Returns whether the class has subclasses, and is a mixin or picks them by its type designator.
    * Without a designator, loading could only give the class itself.
    */
  def isInterface(cls: ClassView): Boolean =
    interfaces.getOrElseUpdate(
      cls.name, {
        val children = subclassesOf(cls)
        children.nonEmpty && (cls.cls.mixin || GeneratedTypes.isDesignatedUnion(cls) ||
          children.exists(_.cls.mixins.exists(_.value == cls.name)))
      },
    )

  /** Returns the generated parents that are interfaces. */
  def interfacesOf(cls: ClassView): Seq[ClassView] =
    cls.parents.filter(p => contains(p) && isInterface(p))
}

private[generator] object GeneratedTypes {

  def apply(pruning: Pruning, documentName: => TargetName)(using sv: SchemaView): GeneratedTypes = {
    val query = sv.withTypeDesignatorMembers(pruning.derivedQuery(true, true), true, true)
    val classes = sv.sortedClasses.filter(c => !c.isAny && query.reachable(c))
    val enums = sv.enums.values
      .filter(ev => query.reachable(ev) && ev._enum.permissibleValues.nonEmpty)
      .toVector.sortBy(ev => sv.elementOrder(ev._enum))
    val document = pruning.treeRootClass
      .filter(r => classes.exists(_.name == r.name))
      .filter { r =>
        r.treeRootInlineType(None) match {
          case InlineType.list | InlineType.dict(_) => true
          case _ => false
        }
      }
    new GeneratedTypes(query, classes, enums, document.map(r => (r, documentName)))
  }

  /** Returns whether a JSON library can pick the class of a value by its type designator. */
  def isDesignatedUnion(cls: ClassView): Boolean =
    cls.isTypeDesignatorUnion && cls.typeDesignatorMembers.nonEmpty &&
      cls.typeDesignatorMembers.forall(_.typeDesignatorValues.nonEmpty) &&
      cls.typeDesignatorView.exists(isString)

  /** Returns whether the attribute has a single value of a string type. */
  def isString(attribute: AttributeView): Boolean = attribute match {
    case tav: TypeAttributeView =>
      !tav.slotView.slot.multivalued && !tav.typeView.isUnion &&
      (tav.typeView.runtimeType match {
        case StringType | UriOrCurieType | UriType | CurieType | NcNameType => true
        case _ => false
      })
    case _ => false
  }
}
