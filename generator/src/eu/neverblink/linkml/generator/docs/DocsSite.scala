package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.DocsLinkStyle
import eu.neverblink.linkml.generator.util.Pruning
import eu.neverblink.linkml.metamodel.{Element, SlotDefinition}
import eu.neverblink.linkml.rdf.io.CharSink
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.Reference
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Which elements the documentation covers, what their pages are called, and how they are used.
  *
  * @param pruning
  *   Which classes to document. The enums and types they use are documented with them, and so are
  *   the slots they have.
  * @param singleFile
  *   Whether all pages are sections of one document, which changes how they link to each other
  * @param linkStyle
  *   How pages that are files of their own link to each other
  * @param pageKinds
  *   The kinds of element that get pages. The others are named without a link.
  * @param indexLimit
  *   The most elements of each kind that the index lists. A kind with more is listed in full on
  *   pages of its own, see [[listPagesOf]]. `None` for no limit.
  * @param listPageSize
  *   How many elements each page of a full list has
  */
final class DocsSite private[docs] (
    pruning: Pruning,
    singleFile: Boolean,
    linkStyle: DocsLinkStyle,
    pageKinds: Set[DocsSite.PageKind] = DocsSite.PageKind.elementKinds.toSet,
    val indexLimit: Option[Int] = None,
    val listPageSize: Int = 1000,
)(using
    sv: SchemaView,
) {
  import DocsSite.*

  private val query = pruning.derivedQuery(false, true)

  /** The documented classes, in the common order. `linkml:Any` is left out, as it is not a class
    * that a user defines.
    */
  val classes: Seq[ClassView] = sv.sortedClasses.filter(cv => query.reachable(cv) && !cv.isAny)

  val enums: Seq[EnumView] = sorted(sv.enums.values.filter(query.reachable))

  val types: Seq[TypeView] = sorted(sv.types.values.filter(query.reachable))

  val functions: Seq[FunctionView] = sorted(sv.functions.values.filter(query.reachable))

  /** The class each class is a direct `is_a` child of, and the classes that use it as a mixin. */
  private val children = mutable.HashMap.empty[String, mutable.ListBuffer[ClassView]]
  private val mixinUsers = mutable.HashMap.empty[String, mutable.ListBuffer[ClassView]]

  /** Usages of classes, enums and types as a range, keyed by the range's name. */
  private val classUsages = mutable.HashMap.empty[String, mutable.ListBuffer[Usage]]
  private val enumUsages = mutable.HashMap.empty[String, mutable.ListBuffer[Usage]]
  private val typeUsages = mutable.HashMap.empty[String, mutable.ListBuffer[Usage]]

  /** Usages of top-level slots, keyed by the slot's name. */
  private val slotUsages = mutable.HashMap.empty[String, mutable.ListBuffer[Usage]]

  /** Names of the top-level slots that a documented class has, either its own or inherited. */
  private val usedSlots = mutable.HashSet.empty[String]

  /** Functions that name a class, an enum or a type, keyed by that element's name. */
  private val functionUsages = mutable.HashMap.empty[String, mutable.ListBuffer[FunctionUsage]]

  functions.foreach { fv =>
    fv.function.parameters.foreachFast(r =>
      add(functionUsages, r.value, FunctionUsage(fv, FunctionRole.parameters)),
    )
    fv.function.returns.foreachFast(r =>
      add(functionUsages, r.value, FunctionUsage(fv, FunctionRole.returns)),
    )
    fv.function.errors.foreach(r =>
      add(functionUsages, r.value, FunctionUsage(fv, FunctionRole.errors)),
    )
  }

  /** The rows of the slot table of each documented class, keyed by the class name. */
  private val slotRows = mutable.HashMap.empty[String, Seq[SlotRow]]

  classes.foreach { cv =>
    cv.cls.isA.foreachFast(parent => add(children, parent.value, cv))
    cv.cls.mixins.foreach(mixin => add(mixinUsers, mixin.value, cv))
    val declarers = declarersOf(cv)
    val rows = Vector.newBuilder[SlotRow]
    cv.sortedAttributeViews.foreach { av =>
      val name = av.slotView.name
      val topLevel = isTopLevelSlot(cv, name)
      if (topLevel) usedSlots.add(name)
      val declarer = declarers.getOrElse(name, null)
      if ((declarer eq cv) || cv.cls.slotUsage.contains(name)) {
        val usage = Usage(cv, av)
        if (topLevel) add(slotUsages, name, usage)
        addRangeUsage(av.slotView, usage)
      }
      rows.addOne(
        SlotRow(av, topLevel, if ((declarer eq null) || (declarer eq cv)) None else Some(declarer)),
      )
    }
    slotRows.update(cv.name, rows.result())
  }

  /** The documented top-level slots: all of them if nothing is pruned, otherwise the ones that a
    * documented class has.
    */
  val slots: Seq[SlotView] = sorted(
    sv.slotDefinitions.values.filter(s => pruning == Pruning.skip || usedSlots(s.name)),
  )

  /** The documented subsets: the ones of the root schema, and the ones a documented element is in.
    * All of them if nothing is pruned.
    */
  val subsets: Seq[SubsetView] = {
    val used = (classes ++ slots ++ enums ++ types ++ functions).iterator
      .flatMap(el => el.inner.asInstanceOf[Element].inSubset.map(_.value))
      .toSet
    sorted(
      sv.subsets.values.filter(s =>
        pruning == Pruning.skip || (s.definingSchema eq sv.root) || used(s.name),
      ),
    )
  }

  /** The documented elements in each subset, keyed by the subset's name, in the order of the index.
    */
  private lazy val subsetMembers: Map[String, Seq[ElementView[?, ?]]] =
    (classes ++ slots ++ enums ++ types ++ functions)
      .flatMap(el => el.inner.asInstanceOf[Element].inSubset.map(r => (r.value, el)))
      .groupMap(_._1)(_._2)

  /** The documented elements in [[s]], classes first, then slots, enums, types and functions. */
  def membersOf(s: SubsetView): Seq[ElementView[?, ?]] = subsetMembers.getOrElse(s.name, Nil)

  /** The documented classes that data can have, so neither abstract nor mixins, that have the slot
    * [[s]], their own or inherited.
    */
  def classesWith(s: SlotView): Seq[ClassView] =
    classes.filter(cv =>
      cv.isConcrete && slotRowsOf(cv).exists(r => r.topLevel && r.attribute.slotView.name == s.name),
    )

  private val places = mutable.HashMap.empty[String, Seq[Place]]

  /** Where data can have an instance of [[cv]]: in the slots of documented classes, not abstract
    * nor mixins, whose range is [[cv]] or one of its ancestors and that have it inlined. Classes
    * that have it in the same slots are together.
    */
  def placesOf(cv: ClassView): Seq[Place] = places.getOrElseUpdate(
    cv.name, {
      val ancestors = cv.ancestorsWithSelf.map(_.name).toSet
      val slotsByOwner = classes.filter(_.isConcrete).flatMap { owner =>
        val slots = slotRowsOf(owner).map(_.attribute).filter {
          case a: ClassInlineAttributeView => ancestors(a.classView.name)
          case _ => false
        }
        if (slots.isEmpty) None else Some((owner, slots))
      }
      val byNames = slotsByOwner.groupBy(_._2.map(_.slotView.name))
      slotsByOwner.map(_._2.map(_.slotView.name)).distinct.map { names =>
        val group = byNames(names)
        Place(group.map(_._1), group.head._2)
      }
    },
  )

  private val classPages = pagesOf(PageKind.classes, classes, DocsRenamer.className)
  private val slotPages = pagesOf(PageKind.slots, slots, DocsRenamer.slotName)
  private val enumPages = pagesOf(PageKind.enums, enums, DocsRenamer.enumName)
  private val typePages = pagesOf(PageKind.types, types, DocsRenamer.typeName)
  private val functionPages = pagesOf(PageKind.functions, functions, DocsRenamer.functionName)
  private val subsetPages = pagesOf(PageKind.subsets, subsets, DocsRenamer.subsetName)

  /** The page about [[el]], if it is documented. */
  def pageOf(el: ElementView[?, ?]): Option[Page] = el match {
    case cv: ClassView => classPages.get(cv.name)
    case s: SlotView => slotPages.get(s.name)
    case ev: EnumView => enumPages.get(ev.name)
    case tv: TypeView => typePages.get(tv.name)
    case fv: FunctionView => functionPages.get(fv.name)
    case s: SubsetView => subsetPages.get(s.name)
    case _ => None
  }

  /** The documented element whose page has the path [[path]], as in [[Page.path]]. */
  def elementAt(path: String): Option[ElementView[?, ?]] = elementsByPath.get(path)

  private lazy val elementsByPath: Map[String, ElementView[?, ?]] = {
    val elements = Map.newBuilder[String, ElementView[?, ?]]
    def addAll(views: Seq[ElementView[?, ?]]): Unit =
      views.foreach(el => pageOf(el).foreachFast(page => elements.addOne((page.path, el))))
    addAll(classes)
    addAll(slots)
    addAll(enums)
    addAll(types)
    addAll(functions)
    addAll(subsets)
    elements.result()
  }

  /** The documented elements of [[kind]], in the order of the index. None for [[PageKind.lists]].
    */
  def elementsOf(kind: PageKind): Seq[ElementView[?, ?]] = kind match {
    case PageKind.classes => classes
    case PageKind.slots => slots
    case PageKind.enums => enums
    case PageKind.types => types
    case PageKind.functions => functions
    case PageKind.subsets => subsets
    case PageKind.lists => Nil
  }

  /** The pages that list all elements of [[kind]], [[listPageSize]] on each, in order. None when
    * the index lists them all, as there are no more than [[indexLimit]] or there is no limit.
    */
  def listPagesOf(kind: PageKind): Seq[Page] = listPages.getOrElse(kind, Nil)

  private lazy val listPages: Map[PageKind, Seq[Page]] =
    if (singleFile) Map.empty
    else
      indexLimit.foldFast(Map.empty[PageKind, Seq[Page]]) { limit =>
        PageKind.elementKinds.iterator.flatMap { kind =>
          val count = if (pageKinds(kind)) elementsOf(kind).size else 0
          if (count <= limit) None
          else {
            val pages = (count + listPageSize - 1) / listPageSize
            Some((kind, (1 to pages).map(n => Page(PageKind.lists, s"${kind.dir}-$n"))))
          }
        }.toMap
      }

  /** The kind of element that the list page at [[path]] lists, and the number of the page, from 1,
    * as in [[listPagesOf]].
    */
  def listAt(path: String): Option[(kind: PageKind, number: Int)] =
    listsByPath.get(path)

  private lazy val listsByPath: Map[String, (kind: PageKind, number: Int)] =
    listPages.iterator.flatMap { (kind, pages) =>
      pages.iterator.zipWithIndex.map((page, i) => (page.path, (kind = kind, number = i + 1)))
    }.toMap

  /** The page about the documented element whose URI is [[uri]], in full. */
  private[generator] def pageAtUri(uri: String): Option[Page] = pagesByUri.get(uri)

  private lazy val pagesByUri: Map[String, Page] = {
    val pages = Map.newBuilder[String, Page]
    // An element is known by its URI, and also by its name in the default prefix, which is its URI
    // without a `class_uri`, `slot_uri` and so on. Schemas often link to that, and subsets have no
    // URI of their own. The URIs come last, so that they win over a name like that.
    val documented = classes ++ slots ++ enums ++ types ++ functions ++ subsets
    documented.foreach(el =>
      pageOf(el).foreachFast(page =>
        pages.addOne((sv.getDefaultPrefix(el.definingSchema) + el.name, page)),
      ),
    )
    documented.foreach(el => pageOf(el).foreachFast(page => pages.addOne((el.uri.original, page))))
    pages.result()
  }

  /** The page about the top-level slot named [[name]], if it is documented. */
  private[docs] def slotPage(name: String): Option[Page] = slotPages.get(name)

  /** The rows of the slot table of [[cv]], a documented class, in the common order. */
  def slotRowsOf(cv: ClassView): Seq[SlotRow] = slotRows.getOrElse(cv.name, Nil)

  /** Write the link from the page [[from]] to [[to]], the target of a Markdown link. `None` stands
    * for the index page.
    */
  def appendHref(out: CharSink, from: Option[Page], to: Page): Unit =
    if (singleFile) {
      out.append('#')
      to.appendAnchor(out)
    } else {
      val folders = linkStyle == DocsLinkStyle.Folder
      from match {
        case Some(page) =>
          // With folders, every page is a folder below the one of its kind
          if (folders) out.append("../")
          if (page.kind == to.kind) to.appendFileName(out, folders)
          else {
            out.append("../")
            to.appendPath(out, folders)
          }
        case _ => to.appendPath(out, folders)
      }
    }

  /** Write the link from a page of a full list to the index, the target of a Markdown link. The
    * pages of the full lists are all in one folder below the index.
    */
  def appendListIndexHref(out: CharSink): Unit =
    if (linkStyle == DocsLinkStyle.Folder) out.append("../../")
    else out.append("../index.md")

  /** The documented classes whose `is_a` is [[cv]]. */
  def childrenOf(cv: ClassView): Seq[ClassView] = children.get(cv.name).foldFast(Nil)(_.toList)

  /** The documented classes that list [[cv]] in their `mixins`. */
  def mixinUsersOf(cv: ClassView): Seq[ClassView] =
    mixinUsers.get(cv.name).foldFast(Nil)(_.toList)

  /** The slots of documented classes whose range is [[el]]. Only the classes that declare a slot,
    * or change it with `slot_usage`, are listed, and not their subclasses that inherit it.
    */
  def usagesOf(el: ElementView[?, ?]): Seq[Usage] = {
    val usages = el match {
      case cv: ClassView => classUsages.get(cv.name)
      case s: SlotView => slotUsages.get(s.name)
      case ev: EnumView => enumUsages.get(ev.name)
      case tv: TypeView => typeUsages.get(tv.name)
      case _ => None
    }
    usages.foldFast(Nil)(_.toList)
  }

  /** The documented functions that use [[el]] as their parameters, their return value or one of
    * their errors.
    */
  def functionUsagesOf(el: ElementView[?, ?]): Seq[FunctionUsage] =
    functionUsages.get(el.name).foldFast(Nil)(_.toList)

  /** For each slot that [[cv]] or its ancestors list in `slots` or `attributes`, the first class in
    * [[ClassView.ancestorsWithSelf]] that lists it.
    */
  private def declarersOf(cv: ClassView): mutable.HashMap[String, ClassView] = {
    val declarers = mutable.HashMap.empty[String, ClassView]
    cv.ancestorsWithSelf.foreach { anc =>
      anc.cls.attributes.keysIterator.foreach(name => declarers.getOrElseUpdate(name, anc))
      anc.cls.slots.foreach(ref => declarers.getOrElseUpdate(ref.value, anc))
    }
    declarers
  }

  /** Whether the slot [[name]] of [[cv]] is a top-level slot, rather than an attribute. */
  private[docs] def isTopLevelSlot(cv: ClassView, name: String): Boolean =
    sv.slotDefinitions.contains(name) && !cv.isSlotFromAttributes(
      new Reference[SlotDefinition](name),
    )

  /** Record [[usage]] for the range of [[slot]], and for each range in its `any_of`,
    * `exactly_one_of` and `all_of`.
    */
  private def addRangeUsage(slot: SlotView, usage: Usage): Unit = {
    val seen = mutable.HashSet.empty[String]
    def addRange(name: String): Unit =
      if (seen.add(name)) {
        sv.elements.get(name).foreachFast {
          case cv: ClassView => if (!cv.isAny) add(classUsages, name, usage)
          case _: EnumView => add(enumUsages, name, usage)
          case _: TypeView => add(typeUsages, name, usage)
          case _ =>
        }
      }
    addRange(slot.derivedRange.value)
    slot.slot.anyOf.foreach(expr => expr.range.foreachFast(r => addRange(r.value)))
    slot.slot.exactlyOneOf.foreach(expr => expr.range.foreachFast(r => addRange(r.value)))
    slot.slot.allOf.foreach(expr => expr.range.foreachFast(r => addRange(r.value)))
  }

  private def add[V](map: mutable.HashMap[String, mutable.ListBuffer[V]], key: String, v: V): Unit =
    map.getOrElseUpdate(key, mutable.ListBuffer.empty).addOne(v)

  private def sorted[V <: ElementView[?, ?]](elements: Iterable[V]): Seq[V] =
    elements.toVector.sortBy(el => sv.elementOrder(el.inner.asInstanceOf[Element]))

  /** Pick a file name for each element, keyed by the element's name.
    *
    * @param stemOf
    *   The file name of an element, without `.md`, from [[DocsRenamer]]
    */
  private def pagesOf[V <: ElementView[?, ?]](
      kind: PageKind,
      elements: Seq[V],
      stemOf: V => String,
  ): Map[String, Page] = {
    val taken = mutable.HashSet.empty[String]
    val pages = Map.newBuilder[String, Page]
    if (pageKinds(kind)) elements.foreach { el =>
      val base = stemOf(el)
      var stem = base
      var n = 2
      // Different names can give the same base name, like `Person` and `person`
      while (!taken.add(stem)) {
        stem = base + "_" + n
        n += 1
      }
      pages.addOne((el.name, Page(kind, stem)))
    }
    pages.result()
  }
}

object DocsSite {

  /** The kinds of page other than the index, with the folder their pages go in, the label of their
    * headings, and the start of their anchors. Each is about one element, except [[lists]].
    */
  enum PageKind(val dir: String, val label: String, val anchorPrefix: String):
    case classes extends PageKind("classes", "Class", "class-")
    case slots extends PageKind("slots", "Slot", "slot-")
    case enums extends PageKind("enums", "Enum", "enum-")
    case types extends PageKind("types", "Type", "type-")
    case functions extends PageKind("functions", "Function", "function-")
    case subsets extends PageKind("subsets", "Subset", "subset-")

    /** A page of the full list of one kind of element, such as `all/classes-2.md`, when the index
      * lists only the first ones. See [[DocsSite.listPagesOf]].
      */
    case lists extends PageKind("all", "List", "list-")

  object PageKind {

    /** The kinds of page that are each about one element, in the order of the index. */
    val elementKinds: Seq[PageKind] = values.toSeq.filter(_ != lists)
  }

  /** A page other than the index: about one element, or of a full list.
    *
    * @param kind
    *   What kind of element the page is about, or [[PageKind.lists]]
    * @param stem
    *   The file name without `.md`, unique within [[kind]]. It is in lower case, so it is unique
    *   even on file systems that ignore case
    */
  final case class Page(kind: PageKind, stem: String):
    /** The page's file, relative to the folder that holds `index.md`. */
    def path: String = kind.dir + "/" + stem + ".md"

    /** Write the page's file, relative to the folder that holds `index.md`, or with [[folder]] its
      * folder, ending in `/`.
      */
    private[docs] def appendPath(out: CharSink, folder: Boolean): Unit = {
      out.append(kind.dir)
      out.append('/')
      appendFileName(out, folder)
    }

    /** Write the page's file name, or with [[folder]] its folder name ending in `/`. */
    private[docs] def appendFileName(out: CharSink, folder: Boolean): Unit = {
      out.append(stem)
      out.append(if folder then "/" else ".md")
    }

    /** Write the page's HTML anchor, for when all pages are sections of one document. */
    private[docs] def appendAnchor(out: CharSink): Unit = {
      out.append(kind.anchorPrefix)
      out.append(stem)
    }

  /** A row of the slot table of a class.
    *
    * @param attribute
    *   The slot as it is in the class
    * @param topLevel
    *   Whether it is a top-level slot, rather than an attribute
    * @param inheritedFrom
    *   The nearest ancestor that lists the slot in its `slots` or `attributes`, or `None` if the
    *   class lists it itself
    */
  final case class SlotRow(
      attribute: AttributeView,
      topLevel: Boolean,
      inheritedFrom: Option[ClassView],
  )

  /** A class that declares a slot or changes it with `slot_usage`.
    *
    * @param classView
    *   The class
    * @param attribute
    *   The slot as it is in [[classView]], with the class' `slot_usage` applied
    */
  final case class Usage(classView: ClassView, attribute: AttributeView)

  /** What a function uses an element for. */
  enum FunctionRole(val label: String):
    case parameters extends FunctionRole("Parameters")
    case returns extends FunctionRole("Return value")
    case errors extends FunctionRole("Error")

  /** A function that uses an element, and what it uses it for.
    *
    * @param functionView
    *   The function
    * @param role
    *   Whether it is the function's parameters, its return value or one of its errors
    */
  final case class FunctionUsage(functionView: FunctionView, role: FunctionRole)

  /** Slots that data can have an instance of a class in, as in [[DocsSite.placesOf]].
    *
    * @param classes
    *   The classes that have the slots
    * @param slots
    *   The slots, as they are in the first of [[classes]]
    */
  final case class Place(classes: Seq[ClassView], slots: Seq[AttributeView])
}
