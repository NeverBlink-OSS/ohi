package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{
  DocsGeneratorOptions,
  DocsLinkStyle,
  DocsPageTitle,
  DocsSlotLayout,
  PydanticGeneratorOptions,
}
import eu.neverblink.linkml.generator.CharDocumentGenerator
import eu.neverblink.linkml.generator.graphql.GraphQlRenamer
import eu.neverblink.linkml.generator.kotlin.{KotlinGenerator, KotlinRenamer}
import eu.neverblink.linkml.generator.pydantic.{PydanticGenerator, PydanticRenamer}
import eu.neverblink.linkml.generator.javagen.{JavaGenerator, JavaRenamer}
import eu.neverblink.linkml.generator.rust.{RustGenerator, RustRenamer}
import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaRenamer}
import eu.neverblink.linkml.generator.typescript.TypeScriptRenamer
import eu.neverblink.linkml.generator.util.{GeneratedHeader, Renamer}
import eu.neverblink.linkml.generator.util.Pruning.pruning
import eu.neverblink.linkml.metamodel.{
  AnonymousEnumExpression,
  AnonymousSlotExpression,
  CommonMetadata,
  Element,
  ReachabilityQuery,
  SlotDefinition,
}
import eu.neverblink.linkml.rdf.io.{CharSink, StringSink}
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.LocalizedText.*
import eu.neverblink.linkml.runtime.{MetadataLanguage, PrefixMap, UriOrCurie}
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable
import scala.util.matching.Regex

/** Generator for Markdown documentation of a LinkML schema.
  *
  * The documentation has an index page plus one page for each class, slot, enum, type and function.
  * Pages link to each other with relative links, so they work on GitHub and in static site tools
  * like Docusaurus, MkDocs or VitePress without any changes.
  *
  * This generator has two entrypoints:
  *   - [[generateFiles]] writes `index.md` plus `classes/<name>.md`, `slots/<name>.md`,
  *     `enums/<name>.md`, `types/<name>.md` and `functions/<name>.md`.
  *   - [[writeTo]] and [[serialize]] write the same pages as sections of one document, which link
  *     to each other with anchors.
  *
  * With [[DocsGeneratorOptions.onlyFile]], [[generateFiles]] writes only that one file, which for a
  * large schema is much faster than writing all of them. With [[DocsGeneratorOptions.indexLimit]],
  * the index lists only the first elements of each kind, and pages such as `all/classes-1.md` list
  * them all.
  *
  * Descriptions are Markdown and are copied to the pages as they are.
  *
  * To add sections to the pages, such as diagrams, extend this class and override [[indexSections]]
  * or [[elementSections]].
  */
class DocsGenerator(using sv: SchemaView) extends CharDocumentGenerator[DocsGeneratorOptions] {
  import DocsGenerator.*
  import DocsSite.{Page, SlotRow}

  override protected def defaultOptions: DocsGeneratorOptions = DocsGeneratorOptions()

  /** Write sections at the end of the index page. Does nothing here, and can be overridden to add
    * sections such as a diagram of the schema.
    *
    * @param md
    *   Where to write. Its methods escape text from the schema, and its headings get the right
    *   level whether the page is a file of its own or a section of one document.
    * @param site
    *   The documented elements and their pages
    */
  protected def indexSections(md: Markdown, site: DocsSite): Unit = ()

  /** Write sections at the end of the page about [[el]], a class, slot, enum or type. Does nothing
    * here, and can be overridden to add sections such as a diagram of a class.
    *
    * @param md
    *   Where to write. See [[indexSections]].
    * @param site
    *   The documented elements and their pages
    */
  protected def elementSections(md: Markdown, el: ElementView[?, ?], site: DocsSite): Unit = ()

  /** What to call data of the class [[cv]] in the "Where you can use it" section of slot pages,
    * such as "a person". `None` here, for its name, as in every other link to its page.
    */
  protected def classLabel(cv: ClassView): Option[String] = None

  /** Write sections near the top of the page about [[el]], after the list of its URI, parent and
    * other facts, and before its tables. Does nothing here.
    *
    * @param md
    *   Where to write. See [[indexSections]].
    * @param site
    *   The documented elements and their pages
    */
  protected def elementTopSections(md: Markdown, el: ElementView[?, ?], site: DocsSite): Unit =
    ()

  /** The documentation as `index.md` plus one file for each documented element, and the pages of
    * the full lists with [[DocsGeneratorOptions.indexLimit]], as pairs of file path and content.
    * Paths are relative to the output folder and use `/`. With [[DocsGeneratorOptions.singleFile]],
    * it is only `docs.md`, with what [[serialize]] gives. With [[DocsGeneratorOptions.onlyFile]],
    * it is only that file, or nothing if there is no such file.
    *
    * @param options
    *   What to document. See [[DocsGeneratorOptions]].
    */
  def generateFiles(
      options: DocsGeneratorOptions = DocsGeneratorOptions(),
  ): Seq[(path: String, content: String)] =
    if (options.singleFile) {
      if (options.onlyFile.forall(_ == "docs.md"))
        Seq((path = "docs.md", content = serialize(options)))
      else Nil
    } else options.onlyFile.foldFast(pageFiles(options))(pageFile(options, _))

  /** The site and the writer of the last options that [[pageFile]] was called with, other than
    * [[DocsGeneratorOptions.onlyFile]]. Making them takes a pass over the whole schema, and writing
    * one page takes much less, so a caller that writes one page at a time, such as the playground,
    * keeps one generator and gets them made only once. Two threads that share a generator may both
    * make them, but never get the ones of other options.
    */
  @volatile private var prepared: (DocsGeneratorOptions, DocsSite, PageWriter) = null

  /** The file at [[path]] alone, if there is one. */
  private def pageFile(
      options: DocsGeneratorOptions,
      path: String,
  ): Seq[(path: String, content: String)] = {
    val key = options.copy(onlyFile = None)
    val last = prepared
    val (site, writer) =
      if ((last ne null) && last._1 == key) (last._2, last._3)
      else {
        val site = pageSite(key)
        val writer = PageWriter(site, key)
        prepared = (key, site, writer)
        (site, writer)
      }
    if (path == "index.md") Seq((path = path, content = writer.indexPage))
    else
      site.elementAt(path) match {
        case Some(el) => Seq((path = path, content = writer.elementPage(el, site.pageOf(el).get)))
        case _ =>
          site.listAt(path).foldFast(Nil) { list =>
            Seq((path = path, content = writer.listPage(list.kind, list.number)))
          }
      }
  }

  /** The site of the pages that are files of their own. */
  private def pageSite(options: DocsGeneratorOptions): DocsSite =
    new DocsSite(
      options.pruning,
      singleFile = false,
      options.linkStyle,
      indexLimit = options.indexLimit,
      listPageSize = options.listPageSize,
    )

  private def pageFiles(options: DocsGeneratorOptions): Seq[(path: String, content: String)] = {
    val site = pageSite(options)
    val writer = PageWriter(site, options)
    val files = Seq.newBuilder[(path: String, content: String)]
    files.addOne((path = "index.md", content = writer.indexPage))
    DocsSite.PageKind.elementKinds.foreach { kind =>
      site.listPagesOf(kind).iterator.zipWithIndex.foreach { (page, i) =>
        files.addOne((path = page.path, content = writer.listPage(kind, i + 1)))
      }
    }
    def addPages(elements: Seq[ElementView[?, ?]]): Unit =
      elements.foreach { el =>
        val page = site.pageOf(el).get
        files.addOne((path = page.path, content = writer.elementPage(el, page)))
      }
    addPages(site.classes)
    addPages(site.slots)
    addPages(site.enums)
    addPages(site.types)
    addPages(site.functions)
    addPages(site.subsets)
    files.result()
  }

  /** The documentation as one Markdown document: the index, then a section for each documented
    * element.
    *
    * @param options
    *   What to document. See [[DocsGeneratorOptions]].
    */
  override protected def writeChars(sink: CharSink, options: DocsGeneratorOptions): Unit = {
    val site = new DocsSite(options.pruning, singleFile = true, options.linkStyle)
    // One document has a heading for each page, and no front matter
    val writer = PageWriter(site, options.copy(pageTitle = DocsPageTitle.Heading))
    sink.append(GeneratedHeader.html)
    writer.index(new Markdown(sink, 0))
    val md = new Markdown(sink, 1)
    def addSections(elements: Seq[ElementView[?, ?]]): Unit =
      elements.foreach { el =>
        val page = site.pageOf(el).get
        md.startAnchor()
        page.appendAnchor(md)
        md.endAnchor()
        writer.element(md, el, page)
      }
    addSections(site.classes)
    addSections(site.slots)
    addSections(site.enums)
    addSections(site.types)
    addSections(site.functions)
    addSections(site.subsets)
  }

  /** The index and the pages of the classes and enums, as concepts of an OKF bundle, without the
    * generated header. Slots have no pages, so class pages show the URI, constraints and metadata
    * of each slot. The index lists the pages and the prefixes of the CURIEs on them. Names in code
    * and rules are left out.
    *
    * @param options
    *   What to document. The link style and `single_file` don't count.
    */
  private[generator] def conceptPages(
      options: DocsGeneratorOptions,
  ): (
      site: DocsSite,
      index: String,
      pages: Seq[(el: ElementView[?, ?], page: Page, body: String)],
  ) = {
    val site = new DocsSite(
      options.pruning,
      singleFile = false,
      DocsLinkStyle.File,
      Set(DocsSite.PageKind.classes, DocsSite.PageKind.enums),
    )
    val writer = PageWriter(site, options, concepts = true)
    val pages = (site.classes ++ site.enums).map { el =>
      val page = site.pageOf(el).get
      (el = el, page = page, body = writer.elementPage(el, page))
    }
    (site = site, index = writer.indexPage, pages = pages)
  }

  /** Writes the pages of one [[DocsSite]].
    *
    * @param concepts
    *   Whether the pages are concepts of an OKF bundle, as in [[conceptPages]]
    */
  private final class PageWriter(
      site: DocsSite,
      options: DocsGeneratorOptions,
      concepts: Boolean = false,
  ) {
    private given MetadataLanguage = MetadataLanguage(options.metadataLanguage)

    private val treeRoot: Option[ClassView] = sv.treeRoot

    /** Whether the title of each page is in its front matter, rather than its heading. */
    private val frontMatter = options.pageTitle == DocsPageTitle.FrontMatter

    private def indexTitle: String = sv.root.title.localized.getOrElseFast(sv.root.name)

    private def elementTitle(el: ElementView[?, ?], page: Page): String =
      s"${page.kind.label}: ${el.name}"

    /** The index page as a file of its own. */
    def indexPage: String = render(indexTitle)(index)

    /** The page about [[el]] as a file of its own. */
    def elementPage(el: ElementView[?, ?], page: Page): String =
      render(elementTitle(el, page))(element(_, el, page))

    /** Page [[number]], from 1, of the full list of the elements of [[kind]], as a file of its own.
      */
    def listPage(kind: DocsSite.PageKind, number: Int): String = {
      val (title, column, suffix) = tableOf(kind)
      render(title)(list(_, kind, number, title, column, suffix))
    }

    /** Page [[number]] of the full list of [[kind]]: where it is in the list, links to the index
      * and the pages around it, and a table of its elements.
      */
    private def list(
        md: Markdown,
        kind: DocsSite.PageKind,
        number: Int,
        title: String,
        column: String,
        suffix: ElementView[?, ?] => String,
    ): Unit = {
      val pages = site.listPagesOf(kind)
      val page = pages(number - 1)
      val elements = site.elementsOf(kind)
      val first = (number - 1) * site.listPageSize
      val shown = elements.slice(first, first + site.listPageSize)
      if (!frontMatter) md.heading(1, title)
      md.append(groupedNumber(first + 1))
      md.append(" to ")
      md.append(groupedNumber(first + shown.size))
      md.append(" of ")
      md.append(groupedNumber(elements.size))
      md.append(". [Index](")
      site.appendListIndexHref(md)
      md.append(')')
      if (number > 1) {
        md.append(" · ")
        pageLink(md, "Previous", Some(page), pages(number - 2))
      }
      if (number < pages.size) {
        md.append(" · ")
        pageLink(md, "Next", Some(page), pages(number))
      }
      md.endBlock()
      elementRows(md, column, shown, Some(page))(suffix)
    }

    /** The heading, the name of the first column and the suffix of each name of the table of
      * [[kind]] in the index.
      */
    private def tableOf(
        kind: DocsSite.PageKind,
    ): (title: String, column: String, suffix: ElementView[?, ?] => String) = kind match {
      case DocsSite.PageKind.classes =>
        (
          title = "Classes",
          column = "Class",
          suffix = {
            case cv: ClassView => classSuffix(cv)
            case _ => ""
          },
        )
      case DocsSite.PageKind.slots => (title = "Slots", column = "Slot", suffix = _ => "")
      case DocsSite.PageKind.enums => (title = "Enums", column = "Enum", suffix = _ => "")
      case DocsSite.PageKind.types => (title = "Types", column = "Type", suffix = _ => "")
      case DocsSite.PageKind.functions =>
        (title = "Functions", column = "Function", suffix = _ => "")
      case DocsSite.PageKind.subsets => (title = "Subsets", column = "Subset", suffix = _ => "")
      case DocsSite.PageKind.lists => (title = "Lists", column = "List", suffix = _ => "")
    }

    /** One page as a string: the front matter, if there is one, then the generated header, unless
      * the page is a concept, then what [[write]] writes.
      */
    private def render(title: String)(write: Markdown => Unit): String = {
      val sink = new StringSink
      if (frontMatter) {
        sink.append("---\ntitle: ")
        yamlString(sink, title)
        sink.append("\n---\n\n")
      }
      if (!concepts) sink.append(GeneratedHeader.html)
      write(new Markdown(sink, 0))
      sink.result
    }

    /** The index page: what the schema is, and a table of each kind of element. */
    def index(md: Markdown): Unit = {
      val schema = sv.root
      if (!frontMatter) {
        md.startHeading(1)
        md.text(indexTitle)
        md.endBlock()
      }
      deprecation(md, schema)
      schema.description.localized.foreachFast(d => md.paragraph(localLinks(d, None)))
      md.startItem("ID")
      uri(md, schema.id, sv.rootPrefixes)
      md.endItem()
      if (schema.title.isDefined) {
        md.startItem("Name")
        md.code(schema.name)
        md.endItem()
      }
      schema.version.foreachFast { v =>
        md.startItem("Version")
        md.text(v)
        md.endItem()
      }
      schema.metamodelVersion.foreachFast { v =>
        md.startItem("Metamodel version")
        md.text(v)
        md.endItem()
      }
      schema.license.foreachFast { l =>
        md.startItem("License")
        // Often the address of the license, which is then linked
        if (isLinkable(l)) {
          md.append('[')
          md.text(l)
          md.append("](")
          md.append(l)
          md.append(')')
        } else md.text(l)
        md.endItem()
      }
      treeRoot.foreachFast { cv =>
        md.startItem("Tree root")
        link(md, cv, None)
        md.endItem()
      }
      md.endList()

      if (concepts) {
        // The entries of an OKF index are list items
        elementList(md, "Classes", site.classes)
        elementList(md, "Enums", site.enums)
        prefixTable(md)
      } else {
        DocsSite.PageKind.elementKinds.foreach(indexTable(md, _))
        indexSections(md, site)
      }
    }

    private def classSuffix(cv: ClassView): String =
      if (cv.cls.`abstract`) " (abstract)" else if (cv.cls.mixin) " (mixin)" else ""

    /** The table of the elements of [[kind]] in the index, with their descriptions, under its own
      * heading. When the elements have pages of a full list, only the first [[DocsSite.indexLimit]]
      * of them, and a link to the first of those pages.
      */
    private def indexTable(md: Markdown, kind: DocsSite.PageKind): Unit = {
      val elements = site.elementsOf(kind)
      if (elements.nonEmpty) {
        val (title, column, suffix) = tableOf(kind)
        val lists = site.listPagesOf(kind)
        md.heading(2, title)
        if (lists.isEmpty) elementRows(md, column, elements, None)(suffix)
        else {
          val limit = site.indexLimit.get
          elementRows(md, column, elements.take(limit), None)(suffix)
          md.append("The first ")
          md.append(groupedNumber(limit))
          md.append(" of ")
          md.append(groupedNumber(elements.size))
          md.append(' ')
          md.append(title.toLowerCase(java.util.Locale.ROOT))
          md.append(". ")
          pageLink(md, s"All ${title.toLowerCase(java.util.Locale.ROOT)}", None, lists.head)
          md.endBlock()
        }
      }
    }

    /** A table of [[elements]] with their descriptions, under its own heading. */
    private def elementTable[V <: ElementView[?, ?]](
        md: Markdown,
        title: String,
        column: String,
        elements: Seq[V],
        from: Option[Page],
    )(suffix: V => String): Unit =
      if (elements.nonEmpty) {
        md.heading(2, title)
        elementRows(md, column, elements, from)(suffix)
      }

    /** A table of [[elements]] with their descriptions, on the page [[from]]. */
    private def elementRows[V <: ElementView[?, ?]](
        md: Markdown,
        column: String,
        elements: Seq[V],
        from: Option[Page],
    )(suffix: V => String): Unit = {
      md.tableHeader(column, "Description")
      elements.foreach { el =>
        md.startRow()
        link(md, el, from)
        md.append(suffix(el))
        md.nextCell()
        summary(md, meta(el), from)
        md.endRow()
      }
      md.endList()
    }

    /** A table of the prefixes of the CURIEs on the pages written so far, and on this one. */
    private def prefixTable(md: Markdown): Unit =
      if (usedPrefixes.nonEmpty) {
        md.heading(2, "Prefixes")
        md.paragraph("The CURIEs on these pages, like `prefix:name`, use these prefixes.")
        md.tableHeader("Prefix", "Namespace")
        usedPrefixes.foreach { (prefix, namespace) =>
          md.startRow()
          md.code(prefix)
          md.nextCell()
          md.code(namespace)
          md.endRow()
        }
        md.endList()
      }

    /** A list of links to the pages of [[elements]], each with its summary, under its own heading.
      */
    private def elementList(md: Markdown, title: String, elements: Seq[ElementView[?, ?]]): Unit =
      if (elements.nonEmpty) {
        md.heading(2, title)
        elements.foreach { el =>
          md.startNestedItem(0)
          link(md, el, None)
          el match {
            case cv: ClassView => md.append(classSuffix(cv))
            case _ =>
          }
          if (meta(el).description.localized.isDefined) md.append(" - ")
          summary(md, meta(el), None)
          md.endItem()
        }
        md.endList()
      }

    /** The page about [[el]], whose own page is [[page]]. */
    def element(md: Markdown, el: ElementView[?, ?], page: Page): Unit = {
      val from = Some(page)
      if (!frontMatter) {
        md.startHeading(1)
        md.text(elementTitle(el, page))
        md.endBlock()
      }
      deprecation(md, meta(el))
      meta(el).description.localized.foreachFast(d => md.paragraph(localLinks(d, from)))
      nameItems(md, el)
      el match {
        case cv: ClassView => classPage(md, cv, from)
        case s: SlotView => slotPage(md, s, from)
        case ev: EnumView => enumPage(md, ev, from)
        case tv: TypeView => typePage(md, tv, from)
        case fv: FunctionView => functionPage(md, fv, from)
        case s: SubsetView => subsetPage(md, s, from)
        case _ =>
      }
      elementSections(md, el, site)
    }

    private def classPage(md: Markdown, cv: ClassView, from: Option[Page]): Unit = {
      val cls = cv.cls
      uriItem(md, cv)
      if (cls.`abstract`)
        md.item("Abstract", "yes, so data can only have instances of its subclasses")
      if (cls.mixin) md.item("Mixin", "yes, so other classes can add its slots with `mixins`")
      if (treeRoot.exists(_ eq cv)) md.item("Tree root", "yes")
      // Rules are conditions on several slots at once, which need more than a line each
      if (cls.rules.nonEmpty && !concepts) {
        md.startItem("Rules")
        md.number(cls.rules.size)
        md.append(", not shown here. See the schema.")
        md.endItem()
      }
      cls.isA.foreachFast { parent =>
        md.startItem("Parent")
        classLinkByName(md, parent.value, from)
        md.endItem()
      }
      if (cls.mixins.nonEmpty) {
        md.startItem("Mixins")
        joined(md, cls.mixins)(m => classLinkByName(md, m.value, from))
        md.endItem()
      }
      val children = site.childrenOf(cv)
      if (children.nonEmpty) {
        md.startItem("Children")
        joined(md, children)(c => link(md, c, from))
        md.endItem()
      }
      val mixinUsers = site.mixinUsersOf(cv)
      if (mixinUsers.nonEmpty) {
        md.startItem("Mixed into")
        joined(md, mixinUsers)(c => link(md, c, from))
        md.endItem()
      }
      metadataItems(md, cv, from)
      md.endList()
      elementTopSections(md, cv, site)

      inheritance(md, cv, children, from)

      val rows = site.slotRowsOf(cv)
      if (rows.nonEmpty) {
        md.heading(2, "Slots")
        def items(rows: Seq[SlotRow], showInheritance: Boolean): Unit =
          rows.zipWithIndex.foreach { (row, i) =>
            val av = row.attribute
            val page = if (row.topLevel) site.slotPage(av.slotView.slot.name) else None
            val inheritedFrom = if (showInheritance) row.inheritedFrom else None
            slotItem(md, i == 0, av, page, None, inheritedFrom, from)
          }
        if (options.slotLayout == DocsSlotLayout.List) items(rows, showInheritance = true)
        else if (options.slotLayout == DocsSlotLayout.Grouped) {
          // The class's own slots first, then the ones of each class it inherits from, nearest
          // first, in LinkML's order of ancestors
          val groups = rows.groupBy(_.inheritedFrom.mapFast(_.name))
          val ancestors = cv.ancestorsWithSelf.map(c => if (c eq cv) None else Some(c.name)).toSeq
          val order =
            ancestors ++ rows.map(_.inheritedFrom.mapFast(_.name)).distinct.diff(ancestors)
          // With only one group, a heading would say less than the list
          val headings = groups.size > 1
          order.flatMap(groups.get).zipWithIndex.foreach { (group, i) =>
            if (headings) {
              if (i > 0) md.endList()
              group.head.inheritedFrom.foldFast(md.heading(3, "Own slots")) { anc =>
                md.startHeading(3)
                md.append("From ")
                link(md, anc, from)
                md.endBlock()
              }
            }
            items(group, showInheritance = !headings)
          }
        } else {
          md.tableHeader("Name", "Range", "Cardinality", "Description", "Inherited from")
          rows.foreach { row =>
            md.startRow()
            slotCells(md, row, from)
            md.nextCell()
            row.inheritedFrom.foreachFast(anc => link(md, anc, from))
            md.endRow()
          }
        }
        md.endList()
      }

      uniqueKeys(md, cv, from)
      usages(md, cv, from)
      functionUsages(md, cv, from)
    }

    /** A table of the `unique_keys` of [[cv]], with the slots of each. */
    private def uniqueKeys(md: Markdown, cv: ClassView, from: Option[Page]): Unit =
      if (cv.cls.uniqueKeys.nonEmpty) {
        md.heading(2, "Unique keys")
        md.tableHeader("Name", "Slots", "Description")
        cv.cls.uniqueKeys.foreach { (name, key) =>
          md.startRow()
          md.text(name)
          md.nextCell()
          joined(md, key.uniqueKeySlots) { slot =>
            val page = if (site.isTopLevelSlot(cv, slot.value)) site.slotPage(slot.value) else None
            page.foldFast(md.text(slot.value))(p => pageLink(md, slot.value, from, p))
          }
          md.nextCell()
          val description = key.description.localized
          description.foreachFast(md.oneLine)
          if (key.considerNullsInequal) {
            if (description.isDefined) md.append(' ')
            md.append("Missing values never match.")
          }
          md.endRow()
        }
        md.endList()
      }

    /** The `is_a` ancestors of [[cv]] and its direct children, as a nested list. Left out if [[cv]]
      * has neither.
      */
    private def inheritance(
        md: Markdown,
        cv: ClassView,
        children: Seq[ClassView],
        from: Option[Page],
    ): Unit = {
      val ancestors = mutable.ListBuffer.empty[String]
      val seen = mutable.HashSet(cv.name)
      var parent = cv.cls.isA.mapFast(_.value)
      while (parent.isDefined && seen.add(parent.get)) {
        ancestors.prepend(parent.get)
        parent = sv.classes.get(parent.get).flatMapFast(_.cls.isA.mapFast(_.value))
      }
      if (ancestors.nonEmpty || children.nonEmpty) {
        md.heading(2, "Inheritance")
        var depth = 0
        ancestors.foreach { name =>
          md.startNestedItem(depth)
          classLinkByName(md, name, from)
          md.endItem()
          depth += 1
        }
        md.startNestedItem(depth)
        md.append("**")
        md.text(cv.name)
        md.append("**")
        md.endItem()
        children.foreach { child =>
          md.startNestedItem(depth + 1)
          link(md, child, from)
          md.endItem()
        }
        md.endList()
      }
    }

    private def slotPage(md: Markdown, s: SlotView, from: Option[Page]): Unit = {
      val slot = s.slot
      uriItem(md, s)
      md.startItem("Range")
      slotRange(md, s, from)
      md.endItem()
      md.startItem("Cardinality")
      cardinality(md, slot)
      md.endItem()
      slotItems(md, slot)
      slot.isA.foreachFast { parent =>
        md.startItem("Parent")
        slotLinkByName(md, parent.value, from)
        md.endItem()
      }
      if (slot.mixins.nonEmpty) {
        md.startItem("Mixins")
        joined(md, slot.mixins)(m => slotLinkByName(md, m.value, from))
        md.endItem()
      }
      metadataItems(md, s, from)
      md.endList()
      elementTopSections(md, s, site)
      whereUsed(md, s, from)

      val usages = site.usagesOf(s)
      if (usages.nonEmpty) {
        md.heading(2, "Classes")
        md.paragraph("Classes that have this slot, with the range and cardinality it has in each.")
        md.tableHeader("Class", "Range", "Cardinality")
        usages.foreach { usage =>
          md.startRow()
          link(md, usage.classView, from)
          md.nextCell()
          range(md, usage.attribute, from)
          md.nextCell()
          cardinality(md, usage.attribute.slotView.slot)
          md.endRow()
        }
        md.endList()
      }
      examples(md, slot)
    }

    /** Where data can have the slot [[s]]: the classes that have it, and where data has each of
      * them. A class that data has nowhere else is listed last, on one line with the others.
      */
    private def whereUsed(md: Markdown, s: SlotView, from: Option[Page]): Unit = {
      val holders = site.classesWith(s)
      if (holders.nonEmpty) {
        md.heading(2, "Where you can use it")
        val isRoot = (cv: ClassView) => treeRoot.exists(_ eq cv)
        val (placed, others) = holders.partition(cv => isRoot(cv) || site.placesOf(cv).nonEmpty)
        placed.foreach { holder =>
          val places = site.placesOf(holder)
          md.startNestedItem(0)
          md.append("In ")
          classLabelLink(md, holder, from)
          if (isRoot(holder)) md.append(", at the top level")
          if (places.nonEmpty) md.append(if (isRoot(holder)) ", and under:" else ", under:")
          md.endItem()
          places.foreach { place =>
            md.startNestedItem(1)
            orJoined(md, place.slots) { av =>
              // The name the data has for the slot, linked to its page if it has one
              val name = av.slotView.name
              val page =
                if (site.isTopLevelSlot(place.classes.head, name)) site.slotPage(name) else None
              page.foldFast(md.code(av.slotView.aliasedName)) { p =>
                md.append('[')
                md.code(av.slotView.aliasedName)
                md.append("](")
                site.appendHref(md, from, p)
                md.append(')')
              }
            }
            md.append(" of ")
            orJoined(md, place.classes)(cv => classLabelLink(md, cv, from))
            md.endItem()
          }
        }
        if (others.nonEmpty) {
          md.startNestedItem(0)
          md.append(if (placed.isEmpty) "In " else "Also in ")
          joined(md, others)(cv => classLabelLink(md, cv, from))
          md.endItem()
        }
        md.endList()
      }
    }

    /** [[cv]] by its label from [[classLabel]] or its name, linked to its page. */
    private def classLabelLink(md: Markdown, cv: ClassView, from: Option[Page]): Unit = {
      val label = classLabel(cv).getOrElse(cv.name)
      site.pageOf(cv).foldFast(md.text(label))(p => pageLink(md, label, from, p))
    }

    /** [[items]] written by [[write]], with commas between them and "or" before the last. */
    private def orJoined[A](md: Markdown, items: Seq[A])(write: A => Unit): Unit =
      items.zipWithIndex.foreach { (item, i) =>
        if (i > 0) md.append(if (i == items.size - 1) " or " else ", ")
        write(item)
      }

    private def subsetPage(md: Markdown, s: SubsetView, from: Option[Page]): Unit = {
      // A subset has no URI of its own
      val members = site.membersOf(s)
      md.startItem("Members")
      md.number(members.size)
      md.endItem()
      metadataItems(md, s, from)
      md.endList()
      elementTopSections(md, s, site)

      elementTable(md, "Classes", "Class", members.collect { case cv: ClassView => cv }, from)(_ =>
        "",
      )
      elementTable(md, "Slots", "Slot", members.collect { case sl: SlotView => sl }, from)(_ => "")
      elementTable(md, "Enums", "Enum", members.collect { case ev: EnumView => ev }, from)(_ => "")
      elementTable(md, "Types", "Type", members.collect { case tv: TypeView => tv }, from)(_ => "")
      elementTable(
        md,
        "Functions",
        "Function",
        members.collect { case fv: FunctionView => fv },
        from,
      )(_ => "")
    }

    private def enumPage(md: Markdown, ev: EnumView, from: Option[Page]): Unit = {
      uriItem(md, ev)
      metadataItems(md, ev, from)
      md.endList()
      elementTopSections(md, ev, site)

      val hasSources = valueSources(md, ev, from)
      md.heading(2, "Permissible values")
      // Values with a rank come first. The others keep the order they were written in.
      val values =
        ev._enum.permissibleValues.values.toVector.sortBy(_.rank.getOrElseFast(Int.MaxValue))
      if (values.isEmpty)
        md.paragraph(
          if (hasSources) "The values come from the sources above, so they aren't listed here."
          else "This enum has no fixed list of values.",
        )
      else {
        md.tableHeader("Value", "Meaning", "Description")
        values.foreach { pv =>
          md.startRow()
          // scalafix:off PermissibleValueName, the value itself
          md.code(pv.text)
          // scalafix:on PermissibleValueName
          pv.alias.foreachFast { a =>
            md.append(" (")
            md.code(a)
            md.append(" in data)")
          }
          md.nextCell()
          pv.meaning.foreachFast(m => uri(md, m, ev.definingPrefixes))
          md.nextCell()
          pv.title.localized.foreachFast { t =>
            md.append("**")
            md.text(t)
            md.append("**")
            if (pv.description.isDefined) md.append(": ")
          }
          pv.description.localized.foreachFast(d => md.allOnOneLine(localLinks(d, from)))
          md.endRow()
        }
        md.endList()
      }
      usages(md, ev, from)
      functionUsages(md, ev, from)
    }

    /** A "Values from" section with where the values of [[ev]] come from, other than its own
      * permissible values: the enums it inherits from, the value sets it includes or excludes, its
      * concepts, its code set, and the query that finds its values in an ontology. Left out if it
      * has none of them.
      *
      * @return
      *   Whether the section was written
      */
    private def valueSources(md: Markdown, ev: EnumView, from: Option[Page]): Boolean = {
      val e = ev._enum
      val hasSources = e.inherits.nonEmpty || e.include.nonEmpty || e.minus.nonEmpty ||
        e.concepts.nonEmpty || e.codeSet.isDefined || e.reachableFrom.isDefined
      if (hasSources) {
        given PrefixMap = ev.definingPrefixes
        md.heading(2, "Values from")
        if (e.inherits.nonEmpty) {
          md.startItem("Inherits")
          joined(md, e.inherits)(i => enumLinkByName(md, i.value, from))
          md.endItem()
        }
        e.include.foreach { x =>
          md.startItem("Includes")
          enumExpression(md, x, from)
          md.endItem()
        }
        e.minus.foreach { x =>
          md.startItem("Excludes")
          enumExpression(md, x, from)
          md.endItem()
        }
        urisItem(md, "Concepts", e.concepts)
        e.codeSet.foreachFast { c =>
          md.startItem("Code set")
          uri(md, c, ev.definingPrefixes)
          md.endItem()
        }
        e.reachableFrom.foreachFast(reachability(md, _))
        md.endList()
      }
      hasSources
    }

    /** A short summary of a value set in the `include` or `minus` of an enum, such as "values `a`,
      * `b`", with its parts separated by "; ".
      */
    private def enumExpression(md: Markdown, x: AnonymousEnumExpression, from: Option[Page])(using
        prefixes: PrefixMap,
    ): Unit = {
      var first = true
      def part(label: String)(write: => Unit): Unit = {
        if (!first) md.append("; ")
        md.append(label)
        write
        first = false
      }
      if (x.permissibleValues.nonEmpty)
        part("values ")(joined(md, x.permissibleValues.keys)(md.code))
      if (x.inherits.nonEmpty)
        part("values of ")(joined(md, x.inherits)(i => enumLinkByName(md, i.value, from)))
      if (x.concepts.nonEmpty)
        part("concepts ")(joined(md, x.concepts)(c => uri(md, c, prefixes)))
      x.codeSet.foreachFast(c => part("code set ")(uri(md, c, prefixes)))
      x.reachableFrom.foreachFast { q =>
        part("terms reachable from ")(joined(md, q.sourceNodes)(n => uri(md, n, prefixes)))
      }
      if (first) md.append("a value set that this page doesn't show")
    }

    /** List items for a query that finds the values of an enum in an ontology. */
    private def reachability(
        md: Markdown,
        q: ReachabilityQuery,
    )(using prefixes: PrefixMap): Unit = {
      q.sourceOntology.foreachFast { o =>
        md.startItem("Source ontology")
        uri(md, o, prefixes)
        md.endItem()
      }
      urisItem(md, "Source nodes", q.sourceNodes)
      urisItem(md, "Relationship types", q.relationshipTypes)
      if (q.isDirect) md.item("Direct only", "yes")
      if (q.includeSelf) md.item("Includes the source nodes", "yes")
      if (q.traverseUp) md.item("Upwards", "yes, to the ancestors of the source nodes")
    }

    private def typePage(md: Markdown, tv: TypeView, from: Option[Page]): Unit = {
      val t = tv._type
      uriItem(md, tv)
      t.typeof.foreachFast { parent =>
        md.startItem("Parent")
        typeLinkByName(md, parent.value, from)
        md.endItem()
      }
      if (t.unionOf.nonEmpty) {
        md.startItem("Union of")
        joined(md, t.unionOf)(m => typeLinkByName(md, m.value, from))
        md.endItem()
      }
      t.base.foreachFast(b => codeItem(md, "Base", b))
      t.equalsString.foreachFast(v => codeItem(md, "Equals", v))
      codesItem(md, "Equals one of", t.equalsStringIn)
      t.pattern.foreachFast(p => codeItem(md, "Pattern", p))
      t.minimumValue.foreachFast(v => codeItem(md, "Minimum value", v.value.trim))
      t.maximumValue.foreachFast(v => codeItem(md, "Maximum value", v.value.trim))
      t.minimumLength.foreachFast(n => numberItem(md, "Minimum length", n))
      t.maximumLength.foreachFast(n => numberItem(md, "Maximum length", n))
      metadataItems(md, tv, from)
      md.endList()
      elementTopSections(md, tv, site)
      usages(md, tv, from)
      functionUsages(md, tv, from)
      examples(md, t)
    }

    private def functionPage(md: Markdown, fv: FunctionView, from: Option[Page]): Unit = {
      uriItem(md, fv)
      md.startItem("Parameters")
      fv.parameters.foldFast(md.append("none"))(cv => link(md, cv, from))
      md.endItem()
      md.startItem("Returns")
      fv.returns.foldFast(md.append("nothing"))(el => link(md, el, from))
      md.endItem()
      if (fv.function.errors.nonEmpty) {
        md.startItem("Errors")
        joined(md, fv.function.errors)(e => classLinkByName(md, e.value, from))
        md.endItem()
      }
      metadataItems(md, fv, from)
      md.endList()
      elementTopSections(md, fv, site)

      // The slots of the parameter class are the function's parameters, so they are shown here
      // rather than leaving the reader to follow the link.
      fv.parameters.foreachFast { cv =>
        val attributes = cv.sortedAttributeViews
        if (attributes.nonEmpty) {
          md.heading(2, "Parameters")
          if (options.slotLayout != DocsSlotLayout.Table)
            attributes.zipWithIndex.foreach { (av, i) =>
              val name = av.slotView.name
              val page = if (site.isTopLevelSlot(cv, name)) site.slotPage(name) else None
              slotItem(md, i == 0, av, page, av.slotView.slot.ifabsent, None, from)
            }
          else {
            md.tableHeader("Name", "Range", "Cardinality", "Default", "Description")
            attributes.foreach { av =>
              val slot = av.slotView.slot
              md.startRow()
              slotName(md, cv, av, from)
              md.nextCell()
              range(md, av, from)
              md.nextCell()
              cardinality(md, slot)
              md.nextCell()
              slot.ifabsent.foreachFast(md.code)
              md.nextCell()
              summary(md, slot, from)
              md.endRow()
            }
          }
          md.endList()
        }
      }

      val errors = fv.errors
      if (errors.nonEmpty) {
        md.heading(2, "Errors")
        md.paragraph("How the function can fail.")
        md.tableHeader("Class", "Description")
        errors.foreach { cv =>
          md.startRow()
          link(md, cv, from)
          md.nextCell()
          summary(md, cv.cls, from)
          md.endRow()
        }
        md.endList()
      }
    }

    /** A table of the functions that use [[el]] as their parameters, their return value or one of
      * their errors.
      */
    private def functionUsages(md: Markdown, el: ElementView[?, ?], from: Option[Page]): Unit = {
      val usages = site.functionUsagesOf(el)
      if (usages.nonEmpty) {
        md.heading(2, "Functions")
        md.tableHeader("Function", "Used as", "Description")
        usages.foreach { usage =>
          md.startRow()
          link(md, usage.functionView, from)
          md.nextCell()
          md.append(usage.role.label)
          md.nextCell()
          summary(md, usage.functionView.function, from)
          md.endRow()
        }
        md.endList()
      }
    }

    /** A table of the slots that have [[el]] as their range. */
    private def usages(md: Markdown, el: ElementView[?, ?], from: Option[Page]): Unit = {
      val usages = site.usagesOf(el)
      if (usages.nonEmpty) {
        md.heading(2, "Usages")
        md.tableHeader("Used by", "Slot", "Cardinality")
        usages.foreach { usage =>
          md.startRow()
          link(md, usage.classView, from)
          md.nextCell()
          slotName(md, usage.classView, usage.attribute, from)
          md.nextCell()
          cardinality(md, usage.attribute.slotView.slot)
          md.endRow()
        }
        md.endList()
      }
    }

    /** List items for the constraints of a slot. */
    private def slotItems(md: Markdown, slot: SlotDefinition): Unit = {
      if (slot.identifier) md.item("Identifier", "yes")
      if (slot.key) md.item("Key", "yes")
      if (slot.designatesType) md.item("Type designator", "yes")
      if (slot.recommended) md.item("Recommended", "yes")
      if (slot.inlinedAsList) md.item("Inlined", "yes, as a list")
      else if (slot.inlined) md.item("Inlined", "yes")
      slot.equalsString.foreachFast(v => codeItem(md, "Equals", v))
      codesItem(md, "Equals one of", slot.equalsStringIn)
      slot.pattern.foreachFast(p => codeItem(md, "Pattern", p))
      slot.minimumValue.foreachFast(v => codeItem(md, "Minimum value", v.value.trim))
      slot.maximumValue.foreachFast(v => codeItem(md, "Maximum value", v.value.trim))
      slot.minimumLength.foreachFast(n => numberItem(md, "Minimum length", n))
      slot.maximumLength.foreachFast(n => numberItem(md, "Maximum length", n))
      slot.ifabsent.foreachFast(v => codeItem(md, "Default", v))
    }

    /** List items for the names of [[el]] other than its name in the schema, which is in the
      * heading:
      *   - its title, a name for people to read,
      *   - its canonical name, the end of its default URI, if it is different,
      *   - for a slot, its name in data such as JSON, if it has an `alias`,
      *   - its other names, from `aliases`, which are only for people and searches,
      *   - the names that generated code gives it, if any of them is different.
      */
    private def nameItems(md: Markdown, el: ElementView[?, ?]): Unit = {
      val m = meta(el)
      val name = el.name
      m.title.localized.foreachFast { t =>
        md.startItem("Title")
        md.text(t)
        md.endItem()
      }
      // Subsets have no URI and no code, so their canonical name is nowhere
      if (el.canonicalName != name && !el.isInstanceOf[SubsetView])
        codeItem(md, "Canonical name", el.canonicalName)
      el match {
        case s: SlotView if s.aliasedName != name => codeItem(md, "Name in data", s.aliasedName)
        case _ =>
      }
      if (m.aliases.nonEmpty) {
        md.startItem("Other names")
        joined(md, m.aliases)(a => md.text(a.localized))
        md.endItem()
      }
      val names = if (concepts) Nil else codeNames(el)
      if (names.exists(_._2 != name)) {
        md.startItem("Names in code")
        // Targets that give the same name are listed together, like `PersonName` (Scala, Python).
        val targets = mutable.LinkedHashMap.empty[String, mutable.ListBuffer[String]]
        names.foreach((target, codeName) =>
          targets.getOrElseUpdate(codeName, mutable.ListBuffer.empty).addOne(target),
        )
        joined(md, targets) { (codeName, ts) =>
          md.code(codeName)
          md.append(" (")
          md.append(ts.mkString(", "))
          md.append(')')
        }
        md.endItem()
      }
    }

    /** The names that the code generators give [[el]], as pairs of target language and name. Types
      * are left out, as the generated code mostly uses built-in types for them. So is an enum in a
      * language that has no type for it.
      */
    private def codeNames(el: ElementView[?, ?]): Seq[(String, String)] = el match {
      case cv: ClassView => codeTargets.map(t => (t.language, t.renamer.className(cv)))
      case ev: EnumView =>
        codeTargets.filter(_.definesEnum(ev)).map(t => (t.language, t.renamer.enumName(ev)))
      case s: SlotView =>
        codeTargets.map { t =>
          // Python fields are named after the slot's name in data, made a valid identifier.
          if (t.renamer eq PydanticRenamer)
            (t.language, PydanticRenamer.attribute(s.aliasedName, isPythonName))
          else if (t.renamer eq JavaRenamer) (t.language, JavaRenamer.field(s.aliasedName))
          else if (t.renamer eq KotlinRenamer) (t.language, KotlinRenamer.property(s.aliasedName))
          else (t.language, t.renamer.slotName(s))
        }
      case fv: FunctionView => codeTargets.map(t => (t.language, t.renamer.functionName(fv)))
      case _ => Nil
    }

    /** The names that the Python generator gives its classes, class unions, enums and document
      * type, which fields do not take. It prunes as the documentation does.
      */
    private lazy val pythonNames: Set[String] =
      PydanticGenerator().moduleNames(
        PydanticGeneratorOptions(pruningMode = options.pruningMode, treeRoot = options.treeRoot),
      )

    private lazy val possiblePythonNames: Set[String] = DocsGenerator.possiblePythonNames(sv)

    /** Whether a Python field can't take [[name]]. [[possiblePythonNames]] is checked first, as it
      * needs no reachability pass, and most field names are not in it.
      */
    private def isPythonName(name: String): Boolean =
      possiblePythonNames(name) && pythonNames(name)

    /** List items for the metadata that every element can have. */
    private def metadataItems(md: Markdown, el: ElementView[?, ?], from: Option[Page]): Unit = {
      val m = meta(el)
      given PrefixMap = el.definingPrefixes
      urisItem(md, "Exact mappings", m.exactMappings)
      urisItem(md, "Close mappings", m.closeMappings)
      urisItem(md, "Related mappings", m.relatedMappings)
      urisItem(md, "Narrow mappings", m.narrowMappings)
      urisItem(md, "Broad mappings", m.broadMappings)
      if (m.seeAlso.nonEmpty) {
        md.startItem("See also")
        joined(md, m.seeAlso) { u =>
          // The URI of a documented element links to its page
          site.pageAtUri(u.original).foldFast(linkedUri(md, u, summon[PrefixMap])) { page =>
            md.append('[')
            uri(md, u, summon[PrefixMap])
            md.append("](")
            site.appendHref(md, from, page)
            md.append(')')
          }
        }
        md.endItem()
      }
      if (m.inSubset.nonEmpty) {
        md.startItem("Subsets")
        joined(md, m.inSubset) { r =>
          sv.subsets.get(r.value).flatMap(site.pageOf)
            .foldFast(md.text(r.value))(p => pageLink(md, r.value, from, p))
        }
        md.endItem()
      }
      if (el.definingSchema ne sv.root) codeItem(md, "Defined in", el.definingSchema.name)
    }

    /** The prefixes of the CURIEs written so far, with their namespaces. */
    private val usedPrefixes = mutable.TreeMap.empty[String, String]

    /** [[uri]] as a CURIE, or null if no prefix of [[prefixes]] gives one. The prefix is recorded
      * in [[usedPrefixes]].
      */
    private def compact(uri: String, prefixes: PrefixMap): String = {
      val curie = prefixes.compactOrNull(uri)
      if (curie ne null) {
        val prefix = curie.substring(0, curie.indexOf(':'))
        usedPrefixes.getOrElseUpdate(prefix, prefixes.namespaceOrNull(prefix))
      }
      curie
    }

    /** A URI or CURIE as code, shown as a CURIE when it has a known prefix.
      *
      * The URI is not linked, because it often doesn't resolve.
      */
    private def uri(md: Markdown, u: UriOrCurie, prefixes: PrefixMap): Unit = {
      val compacted = compact(u.original, prefixes)
      md.code(if (compacted ne null) compacted else u.original)
    }

    /** Like [[uri]], but linked to the full URI when that is a web address. Only for slots that
      * point to a page, such as `see_also`.
      */
    private def linkedUri(md: Markdown, u: UriOrCurie, prefixes: PrefixMap): Unit = {
      val uri = u.original
      val compacted = compact(uri, prefixes)
      val curie = if (compacted ne null) compacted else uri
      if (isLinkable(uri)) {
        md.append('[')
        md.code(curie)
        md.append("](")
        md.append(uri)
        md.append(')')
      } else md.code(curie)
    }

    /** The list item with the URI of [[el]]. */
    private def uriItem(md: Markdown, el: ElementView[?, ?]): Unit = {
      md.startItem("URI")
      val full = el.uri.original
      val compacted = compact(full, el.definingPrefixes)
      if (compacted ne null) {
        md.code(compacted)
        md.append(" (")
        md.code(full)
        md.append(')')
      } else md.code(full)
      md.endItem()
    }

    private def urisItem(md: Markdown, label: String, uris: Seq[UriOrCurie])(using
        r: PrefixMap,
    ): Unit =
      if (uris.nonEmpty) {
        md.startItem(label)
        joined(md, uris)(u => uri(md, u, r))
        md.endItem()
      }

    private def examples(md: Markdown, el: CommonMetadata): Unit =
      if (el.examples.exists(_.value.isDefined)) {
        md.heading(2, "Examples")
        md.tableHeader("Value", "Description")
        el.examples.foreach { example =>
          example.value.foreachFast { value =>
            md.startRow()
            md.code(value)
            md.nextCell()
            example.valueDescription.localized.foreachFast(md.allOnOneLine)
            md.endRow()
          }
        }
        md.endList()
      }

    /** The first paragraph of the description of [[el]], on one line, to fit in a table cell or a
      * list item.
      */
    private def summary(md: Markdown, el: CommonMetadata, from: Option[Page]): Unit =
      el.description.localized.foreachFast(d => md.oneLine(localLinks(d, from)))

    /** [[text]], Markdown from the schema, with its links to the URI of a documented element
      * changed to links to the element's page.
      */
    private def localLinks(text: String, from: Option[Page]): String =
      if (!text.contains("](")) text
      else
        LinkTarget.replaceAllIn(
          text,
          m =>
            site.pageAtUri(m.group(1)).foldFast(Regex.quoteReplacement(m.matched)) { page =>
              val href = new StringSink
              site.appendHref(href, from, page)
              Regex.quoteReplacement(s"](${href.result})")
            },
        )

    private def deprecation(md: Markdown, el: CommonMetadata): Unit =
      el.deprecated.localized.foreachFast(text => md.note("Deprecated", text))

    /** The range of a slot as it is in a class: links to the range, or to each range in its
      * `any_of`, `exactly_one_of` or `all_of`.
      */
    private def range(md: Markdown, av: AttributeView, from: Option[Page]): Unit =
      if (hasExpressionRanges(av.slotView.slot)) expressionRanges(md, av.slotView.slot, from)
      else {
        av match {
          case _: AnyView => md.append("Any")
          case a: ClassReferenceAttributeView =>
            link(md, a.classView, from)
            md.append(" (reference)")
          case a: ClassInlineAttributeView => link(md, a.classView, from)
          case a: TypeAttributeView => link(md, a.typeView, from)
          case a: EnumAttributeView => link(md, a.enumView, from)
        }
      }

    /** The range of a top-level slot, which might not resolve until a class uses the slot. */
    private def slotRange(md: Markdown, s: SlotView, from: Option[Page]): Unit =
      if (hasExpressionRanges(s.slot)) expressionRanges(md, s.slot, from)
      else linkByAnyName(md, s.derivedRange.value, from)

    private def hasExpressionRanges(slot: SlotDefinition): Boolean =
      hasRanges(slot.anyOf) || hasRanges(slot.exactlyOneOf) || hasRanges(slot.allOf)

    /** Links to the ranges in the `any_of` of [[slot]], joined with "or", and to those in its
      * `exactly_one_of` and `all_of`, after "exactly one of" and "all of". Each list that has
      * ranges is written, separated by "; ".
      */
    private def expressionRanges(md: Markdown, slot: SlotDefinition, from: Option[Page]): Unit = {
      var first = true
      def group(prefix: String, exprs: Seq[AnonymousSlotExpression], separator: String): Unit =
        if (hasRanges(exprs)) {
          if (!first) md.append("; ")
          md.append(prefix)
          var firstRange = true
          exprs.foreach { expr =>
            expr.range.foreachFast { r =>
              if (!firstRange) md.append(separator)
              linkByAnyName(md, r.value, from)
              firstRange = false
            }
          }
          first = false
        }
      group("", slot.anyOf, " or ")
      group("exactly one of ", slot.exactlyOneOf, ", ")
      group("all of ", slot.allOf, ", ")
    }

    /** The Name, Range, Cardinality and Description cells of [[row]] on a class page. */
    private def slotCells(md: Markdown, row: SlotRow, from: Option[Page]): Unit = {
      val av = row.attribute
      val slot = av.slotView.slot
      val page = if (row.topLevel) site.slotPage(slot.name) else None
      slotNameIn(md, av, page, from)
      md.append(slotMarker(slot))
      md.nextCell()
      range(md, av, from)
      md.nextCell()
      cardinality(md, slot)
      md.nextCell()
      summary(md, slot, from)
    }

    /** The slot [[av]] as an item of a list: its name, range and cardinality on one line, then the
      * first paragraph of its description as a paragraph of the item.
      *
      * @param first
      *   Whether it is the first item of the list
      * @param page
      *   The slot's page, which its name links to, if it has one
      * @param default
      *   The slot's default value, for a parameter of a function
      * @param inheritedFrom
      *   The class that the slot is inherited from, if it is not the class's own
      */
    private def slotItem(
        md: Markdown,
        first: Boolean,
        av: AttributeView,
        page: Option[Page],
        default: Option[String],
        inheritedFrom: Option[ClassView],
        from: Option[Page],
    ): Unit = {
      val slot = av.slotView.slot
      // The items are apart, so that each description is a paragraph of its item
      if (!first) md.append('\n')
      md.startNestedItem(0)
      slotNameIn(md, av, page, from, strong = true)
      md.append(slotMarker(slot))
      md.append(" · ")
      if (slot.multivalued) md.append("list of ")
      range(md, av, from)
      if (
        slot.multivalued &&
        (slot.exactCardinality.isDefined || slot.minimumCardinality.isDefined ||
          slot.maximumCardinality.isDefined)
      ) {
        md.append(" · ")
        cardinality(md, slot)
        md.append(" values")
      } else if (slot.required) {
        // Emphasized, so that a site can style it as a badge
        md.append(" · *required*")
      }
      default.foreachFast { d =>
        md.append(" · default ")
        md.code(d)
      }
      inheritedFrom.foreachFast { anc =>
        md.append(" · inherited from ")
        link(md, anc, from)
      }
      slot.description.localized.foreachFast { d =>
        // Indented by 4 spaces, as MkDocs needs, like the levels of a nested list
        md.append("\n\n    ")
        md.oneLine(localLinks(d, from))
      }
      if (concepts && page.isEmpty) slotFacts(md, av, from)
      else md.endItem()
    }

    /** The URI, constraints and metadata of the slot [[av]], which has no page of its own, as a
      * list in its list item. Ends the item.
      */
    private def slotFacts(md: Markdown, av: AttributeView, from: Option[Page]): Unit = {
      val slot = av.slotView.slot
      given prefixes: PrefixMap = av.slotView.definingPrefixes
      def fact(label: String)(write: => Unit): Unit = {
        md.startNestedItem(1)
        md.append("**")
        md.append(label)
        md.append(":** ")
        write
        md.endItem()
      }
      md.append("\n\n")
      fact("URI") {
        val full = av.slotView.uri.original
        val compacted = compact(full, prefixes)
        md.code(if (compacted ne null) compacted else full)
      }
      slot.deprecated.localized.foreachFast(d =>
        fact("Deprecated")(md.oneLine(localLinks(d, from))),
      )
      if (slot.aliases.nonEmpty)
        fact("Other names")(joined(md, slot.aliases)(a => md.text(a.localized)))
      if (slot.recommended) fact("Recommended")(md.append("yes"))
      val unit = av match {
        case t: TypeAttributeView =>
          t.equalsString.foldFast {
            if (t.equalsStringIn.nonEmpty)
              fact("Equals one of")(joined(md, t.equalsStringIn)(md.code))
          }(v => fact("Equals")(md.code(v)))
          t.pattern.foreachFast(p => fact("Pattern")(md.code(p.linkml)))
          t.minimumValue.foreachFast(v => fact("Minimum value")(md.code(v.value.trim)))
          t.maximumValue.foreachFast(v => fact("Maximum value")(md.code(v.value.trim)))
          t.minimumLength.foreachFast(n => fact("Minimum length")(md.number(n)))
          t.maximumLength.foreachFast(n => fact("Maximum length")(md.number(n)))
          t.unit
        case _ => slot.unit
      }
      unit
        .flatMap(u => u.symbol.orElse(u.ucumCode).orElse(u.abbreviation).orElse(u.descriptiveName))
        .foreachFast(u => fact("Unit")(md.code(u)))
      slot.ifabsent.foreachFast(v => fact("Default")(md.code(v)))
      def mappings(label: String, uris: Seq[UriOrCurie]): Unit =
        if (uris.nonEmpty) fact(label)(joined(md, uris)(u => uri(md, u, prefixes)))
      mappings("Exact mappings", slot.exactMappings)
      mappings("Close mappings", slot.closeMappings)
      mappings("Related mappings", slot.relatedMappings)
      mappings("Narrow mappings", slot.narrowMappings)
      mappings("Broad mappings", slot.broadMappings)
      if (slot.seeAlso.nonEmpty)
        fact("See also")(joined(md, slot.seeAlso)(linkedUri(md, _, prefixes)))
      val examples = slot.examples.filter(_.value.isDefined)
      if (examples.nonEmpty) fact("Examples") {
        joined(md, examples) { example =>
          md.code(example.value.get)
          example.valueDescription.localized.foreachFast { d =>
            md.append(" (")
            md.oneLine(d)
            md.append(')')
          }
        }
      }
    }

    /** The name of a slot of [[cv]], linked to the slot's page if it is a documented top-level
      * slot, and its name in data if it has an `alias`.
      */
    private def slotName(
        md: Markdown,
        cv: ClassView,
        av: AttributeView,
        from: Option[Page],
    ): Unit = {
      val name = av.slotView.name
      val page = if (site.isTopLevelSlot(cv, name)) site.slotPage(name) else None
      slotNameIn(md, av, page, from)
    }

    /** The name of the slot [[av]], linked to [[page]] if it is given, and its name in data if it
      * has an `alias`.
      */
    private def slotNameIn(
        md: Markdown,
        av: AttributeView,
        page: Option[Page],
        from: Option[Page],
        strong: Boolean = false,
    ): Unit = {
      val slot = av.slotView
      val name = slot.name
      if (strong) md.append("**")
      page.foldFast(md.text(name))(p => pageLink(md, name, from, p))
      if (strong) md.append("**")
      if (slot.aliasedName != name) {
        md.append(" (")
        md.code(slot.aliasedName)
        md.append(" in data)")
      }
    }

    private def slotMarker(slot: SlotDefinition): String =
      if (slot.identifier) " (identifier)"
      else if (slot.key) " (key)"
      else if (slot.designatesType) " (type designator)"
      else ""

    /** A link to the page about [[el]], or its name as code if it is not documented. */
    private def link(md: Markdown, el: ElementView[?, ?], from: Option[Page]): Unit =
      site.pageOf(el).foldFast(md.code(el.name))(p => pageLink(md, el.name, from, p))

    /** A link to the page [[to]], with [[label]] as its text. */
    private def pageLink(md: Markdown, label: String, from: Option[Page], to: Page): Unit = {
      md.append('[')
      md.text(label)
      md.append("](")
      site.appendHref(md, from, to)
      md.append(')')
    }

    private def classLinkByName(md: Markdown, name: String, from: Option[Page]): Unit =
      sv.classes.get(name).foldFast(md.code(name))(cv => link(md, cv, from))

    private def slotLinkByName(md: Markdown, name: String, from: Option[Page]): Unit =
      sv.slotDefinitions.get(name).foldFast(md.code(name))(s => link(md, s, from))

    private def enumLinkByName(md: Markdown, name: String, from: Option[Page]): Unit =
      sv.enums.get(name).foldFast(md.code(name))(ev => link(md, ev, from))

    private def typeLinkByName(md: Markdown, name: String, from: Option[Page]): Unit =
      sv.types.get(name).foldFast(md.code(name))(tv => link(md, tv, from))

    private def linkByAnyName(md: Markdown, name: String, from: Option[Page]): Unit =
      sv.elements.get(name).foldFast(md.code(name)) {
        case cv: ClassView if cv.isAny => md.append("Any")
        case el => link(md, el, from)
      }
  }
}

object DocsGenerator {

  /** [[text]] as a YAML string in double quotes, for front matter. */
  private[generator] def yamlString(sink: CharSink, text: String): Unit = {
    sink.append('"')
    text.foreach {
      case '"' => sink.append("\\\"")
      case '\\' => sink.append("\\\\")
      case c if c < ' ' || c == '\u007f' => sink.append(f"\\u${c.toInt}%04x")
      case c => sink.append(c)
    }
    sink.append('"')
  }

  /** The target of a Markdown link, `](target)` or `](<target>)`, without a title. */
  private val LinkTarget: Regex = """\]\(<?([^\s()<>]+)>?\)""".r

  /** All names that the Python generator can give its classes, class unions, document type, errors,
    * enums and functions `Protocol` for [[sv]], whatever is pruned.
    */
  private[docs] def possiblePythonNames(sv: SchemaView): Set[String] = {
    val names = Set.newBuilder[String]
    sv.classes.values.foreach { cv =>
      val name = PydanticRenamer.className(cv)
      names.addOne(name)
      names.addOne("Any".concat(name))
      names.addOne(PydanticRenamer.errorName(cv))
    }
    sv.enums.values.foreach(ev => names.addOne(PydanticRenamer.enumName(ev)))
    names.addOne(PydanticRenamer.functionsProtocolName(sv))
    names.addOne(PydanticRenamer.documentTypeName(sv))
    names.result()
  }

  /** A code generator whose names element pages show.
    *
    * @param language
    *   The language it writes
    * @param renamer
    *   How it names classes, slots and enums
    * @param definesEnum
    *   Whether it has a type for an enum
    */
  private final case class CodeTarget(
      language: String,
      renamer: Renamer,
      definesEnum: EnumView => Boolean,
  )

  private val codeTargets: Seq[CodeTarget] = Seq(
    CodeTarget("Scala", ScalaRenamer, ScalaGenerator.definesEnum),
    CodeTarget("TypeScript", TypeScriptRenamer, _ => true),
    CodeTarget("Python", PydanticRenamer, PydanticGenerator.definesEnum),
    CodeTarget("Java", JavaRenamer, JavaGenerator.definesEnum),
    CodeTarget("Kotlin", KotlinRenamer, KotlinGenerator.definesEnum),
    CodeTarget("Rust", RustRenamer, RustGenerator.definesEnum),
    CodeTarget("GraphQL", GraphQlRenamer, _ => true),
  )

  /** The metadata of [[el]], which every kind of element has. */
  private def meta(el: ElementView[?, ?]): CommonMetadata = el.inner.asInstanceOf[Element]

  /** Whether one of [[exprs]] has a range. */
  private def hasRanges(exprs: Seq[AnonymousSlotExpression]): Boolean =
    exprs.exists(_.range.isDefined)

  /** How many values a slot takes: `1`, `0..1`, or a range like `0..*` if it is multivalued. */
  private def cardinality(md: Markdown, slot: SlotDefinition): Unit =
    if (slot.multivalued) {
      slot.exactCardinality.foldFast {
        md.number(slot.minimumCardinality.getOrElseFast(if (slot.required) 1 else 0))
        md.append("..")
        slot.maximumCardinality.foldFast(md.append('*'))(md.number)
      }(md.number)
    } else md.append(if (slot.required) "1" else "0..1")

  /** A list item with a bold label and [[value]] as code. */
  private def codeItem(md: Markdown, label: String, value: String): Unit = {
    md.startItem(label)
    md.code(value)
    md.endItem()
  }

  /** A list item with a bold label and [[n]]. */
  /** [[n]] in decimal digits, with a comma between each group of three, such as `25,015`. */
  private[docs] def groupedNumber(n: Int): String = {
    val digits = math.abs(n.toLong).toString
    val out = new StringBuilder
    if (n < 0) out.append('-')
    digits.iterator.zipWithIndex.foreach { (c, i) =>
      if (i > 0 && (digits.length - i) % 3 == 0) out.append(',')
      out.append(c)
    }
    out.result()
  }

  private def numberItem(md: Markdown, label: String, n: Int): Unit = {
    md.startItem(label)
    md.number(n)
    md.endItem()
  }

  /** A list item with a bold label and [[values]] as code, if there are any. */
  private def codesItem(md: Markdown, label: String, values: Seq[String]): Unit =
    if (values.nonEmpty) {
      md.startItem(label)
      joined(md, values)(md.code)
      md.endItem()
    }

  /** [[items]] written with [[write]], separated by commas. */
  private def joined[V](md: Markdown, items: Iterable[V])(write: V => Unit): Unit = {
    var first = true
    items.foreach { item =>
      if (!first) md.append(", ")
      write(item)
      first = false
    }
  }

  /** Whether [[uri]] is a web address that can be the target of a Markdown link as it is. */
  private def isLinkable(uri: String): Boolean =
    (uri.startsWith("https://") || uri.startsWith("http://")) && {
      var i = 0
      while (
        i < uri.length && {
          val c = uri.charAt(i)
          c > ' ' && c != '(' && c != ')' && c != '<' && c != '>'
        }
      ) i += 1
      i == uri.length
    }
}
