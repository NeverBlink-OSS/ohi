package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{Element, PermissibleValue}
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** File names of documentation pages, without the `.md` extension. Base names work as file names
  * and in links without encoding, on any file system.
  *
  * Different names can give the same base name, like `Person` and `person`. The later ones, in the
  * common order, get a number: `person_2`.
  */
final class DocsRenamer(using SchemaView) extends Renamer {

  /** A name that gives no base name, like `?`, would make a hidden `.md` file. */
  private def fix(baseName: BaseName): TargetName =
    TargetName(if (baseName.isEmpty) "_" else baseName)

  private def pages(elements: Iterable[ElementView[?, ?]]): Map[ElementName, TargetName] = {
    val taken = mutable.HashSet.empty[String]
    elements.toVector.sortBy(el => sv.elementOrder(el.inner.asInstanceOf[Element])).map { el =>
      val base = fix(el.baseName)
      val names = Iterator.single(base) ++ Iterator.from(2).map(n => TargetName(s"${base}_$n"))
      el.name -> names.find(taken.add).get
    }.toMap
  }

  private lazy val classPages = pages(sv.classes.values)
  private lazy val slotPages = pages(sv.slotDefinitions.values)
  private lazy val typePages = pages(sv.types.values)
  private lazy val enumPages = pages(sv.enums.values)
  private lazy val functionPages = pages(sv.functions.values)
  private lazy val subsetPages = pages(sv.subsets.values)

  override def className(el: ClassView): TargetName = classPages(el.name)

  /** An attribute has no page of its own, only a top-level slot does. */
  override def slotName(el: SlotView): TargetName =
    slotPages.getOrElse(el.name, fix(el.baseName))

  override def typeName(el: TypeView): TargetName = typePages(el.name)

  override def enumName(el: EnumView): TargetName = enumPages(el.name)

  override def functionName(el: FunctionView): TargetName = functionPages(el.name)

  override def subsetName(el: SubsetView): TargetName = subsetPages(el.name)

  /** Permissible values have no page of their own, so this name appears nowhere. */
  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    fix(Case.base(pv.text))
}
