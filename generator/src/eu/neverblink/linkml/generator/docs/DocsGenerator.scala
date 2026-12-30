package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{
  DocsFormat,
  DocsGeneratorOptions,
  DocsLinkStyle,
  DocsPageTitle,
  DocsSlotLayout,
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
import eu.neverblink.linkml.runtime.{FullIri, MetadataLanguage, PrefixMap, UriOrCurie}
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable
import scala.util.matching.Regex

/** Generator for the documentation of a LinkML schema.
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
  * large schema is much faster than writing all of them.
  *
  * With [[DocsGeneratorOptions.format]] `html`, [[generateFiles]] writes the same pages as HTML, as
  * `index.html` plus `classes/<name>.html` and so on. HTML can't be written as one document.
  * [[HtmlDocsGenerator]] can also return the title of a page separately from its content.
  *
  * Descriptions are Markdown. Markdown pages copy them as they are. For HTML pages,
  * [[MarkdownHtml]] converts them to HTML.
  *
  * All pages are written through a [[DocWriter]], which is [[Markdown]] or [[Html]].
  *
  * To add sections to the pages, such as diagrams, extend this class and override [[indexSections]]
  * or [[elementSections]].
  */
class DocsGenerator(using sv: SchemaView) extends CharDocumentGenerator[DocsGeneratorOptions] {
  private lazy val codeTargets = DocsGenerator.codeTargetsOf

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
  protected def indexSections(md: DocWriter, site: DocsSite): Unit = ()

  /** Write sections at the end of the page about [[el]], a class, slot, enum or type. Does nothing
    * here, and can be overridden to add sections such as a diagram of a class.
    *
    * @param md
    *   Where to write. See [[indexSections]].
    * @param site
    *   The documented elements and their pages
    */
  protected def elementSections(md: DocWriter, el: ElementView[?, ?], site: DocsSite): Unit = ()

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
  protected def elementTopSections(md: DocWriter, el: ElementView[?, ?], site: DocsSite): Unit =
    ()

  /** Creates the writer of one page in [[format]], which writes into [[sink]]. */
  private def pageWriter(sink: CharSink, format: DocsFormat): DocWriter =
    if (format == DocsFormat.Html) new Html(sink) else new Markdown(sink, 0)

  /** Returns the extension of the page files in [[format]]. Links between pages use it too. */
  private def extension(format: DocsFormat): String =
    if (format == DocsFormat.Html) ".html" else ".md"

  /** Returns the file in [[format]] of the page whose `.md` path is [[path]]. */
  private def file(path: String, format: DocsFormat): String =
    if (format == DocsFormat.Html) path.stripSuffix(".md") + ".html" else path

  /** Adjusts [[options]] to the format. HTML pages are always separate files, with the title as a
    * heading. Every page method calls this, so calls with the same options share [[prepared]].
    */
  protected def pageOptions(options: DocsGeneratorOptions): DocsGeneratorOptions =
    if (options.format == DocsFormat.Html)
      options.copy(singleFile = false, pageTitle = DocsPageTitle.Heading)
    else options

  /** The documentation as `index.md` plus one file for each documented element, as pairs of file
    * path and content. Paths are relative to the output folder and use `/`. With
    * [[DocsGeneratorOptions.singleFile]], it is only `docs.md`, with what [[serialize]] gives. With
    * [[DocsGeneratorOptions.onlyFile]], it is only that file, or nothing if there is no such file.
    *
    * @param options
    *   What to document. See [[DocsGeneratorOptions]].
    */
  def generateFiles(
      options: DocsGeneratorOptions = DocsGeneratorOptions(),
  ): Seq[(path: String, content: String)] = {
    val opts = pageOptions(options)
    if (opts.singleFile) {
      if (opts.onlyFile.forall(_ == "docs.md"))
        Seq((path = "docs.md", content = serialize(opts)))
      else Nil
    } else opts.onlyFile.foldFast(pageFiles(opts))(pageFile(opts, _))
  }

  /** The options of the last call to a page method, without [[DocsGeneratorOptions.onlyFile]], and
    * the site and the writer made for them.
    *
    * Making the site and the writer takes a pass over the whole schema, which is much slower than
    * writing one page. A caller that writes one page at a time, such as the playground, should
    * reuse one generator, so that they are made only once.
    *
    * Writing a page fills caches in the site and the writer, so the page methods lock the writer.
    * Threads that share a generator write its pages one at a time. Two threads may both make the
    * site, but neither gets a site made for other options.
    */
  @volatile private var prepared: (DocsGeneratorOptions, DocsSite, PageWriter) = null

  /** Returns the site and the writer for [[options]]. Reuses the ones in [[prepared]] if they were
    * made for the same options.
    */
  private def prepare(options: DocsGeneratorOptions): (DocsSite, PageWriter) = {
    val key = options.copy(onlyFile = None)
    val last = prepared
    if ((last ne null) && last._1 == key) (last._2, last._3)
    else {
      val site = newSite(key)
      val writer = PageWriter(site, key)
      prepared = (key, site, writer)
      (site, writer)
    }
  }

  /** The file at [[path]] alone, if there is one. */
  private def pageFile(
      options: DocsGeneratorOptions,
      path: String,
  ): Seq[(path: String, content: String)] = {
    val (site, writer) = prepare(options)
    writer.synchronized {
      if (path == file("index.md", options.format)) Seq((path = path, content = writer.indexPage))
      else
        elementAt(site, path, options.format).foldFast(Nil) { el =>
          Seq((path = path, content = writer.elementPage(el, site.pageOf(el).get)))
        }
    }
  }

  /** Returns the element whose page in [[format]] is at [[path]], if there is one. */
  private def elementAt(
      site: DocsSite,
      path: String,
      format: DocsFormat,
  ): Option[ElementView[?, ?]] = {
    val ext = extension(format)
    if (!path.endsWith(ext)) None else site.elementAt(path.stripSuffix(ext) + ".md")
  }

  /** Returns the title of the page at [[path]] as plain text, and its content without the title
    * heading, front matter or generated header. This is for a site that shows the title itself.
    * Returns None if there is no such page.
    */
  private[docs] def untitledPage(
      options: DocsGeneratorOptions,
      path: String,
  ): Option[(title: String, content: String)] = {
    val opts = multiFile(options)
    val (site, writer) = prepare(opts)
    writer.synchronized {
      if (path == file("index.md", opts.format)) Some(writer.untitledIndex)
      else
        elementAt(site, path, opts.format).map { el =>
          writer.untitledElement(el, site.pageOf(el).get)
        }
    }
  }

  /** Returns [[options]] for writing separate files. [[untitledPage]] and [[pageGroups]] use the
    * same options as [[generateFiles]] with `only_file`, so all three share [[prepared]].
    */
  private def multiFile(options: DocsGeneratorOptions): DocsGeneratorOptions =
    pageOptions(options).copy(singleFile = false)

  /** Returns the pages of each kind of element, such as `Classes`, in the order of the index. Each
    * page has the name of its element and the path of its file. Kinds without pages are left out.
    */
  private[docs] def pageGroups(
      options: DocsGeneratorOptions,
  ): Seq[(label: String, pages: Seq[(label: String, file: String)])] = {
    val opts = multiFile(options)
    val (site, writer) = prepare(opts)
    writer.synchronized {
      site.elementsByKind.map { group =>
        val pages = group.elements.flatMap { el =>
          site.pageOf(el).map(p => (label = el.name, file = file(p.path, opts.format)))
        }
        (label = group.kind.groupLabel, pages = pages)
      }.filter(_.pages.nonEmpty)
    }
  }

  private def newSite(options: DocsGeneratorOptions): DocsSite =
    new DocsSite(
      options.pruning,
      singleFile = false,
      options.linkStyle,
      extension = extension(options.format),
    )

  private def pageFiles(options: DocsGeneratorOptions): Seq[(path: String, content: String)] = {
    val site = newSite(options)
    val writer = PageWriter(site, options)
    val files = Seq.newBuilder[(path: String, content: String)]
    files.addOne((path = file("index.md", options.format), content = writer.indexPage))
    site.elementsByKind.foreach { group =>
      group.elements.foreach { el =>
        val page = site.pageOf(el).get
        files.addOne(
          (path = file(page.path, options.format), content = writer.elementPage(el, page)),
        )
      }
    }
    files.result()
  }

  /** Writes the documentation as one Markdown document: the index, then a section for each
    * documented element. Fails with `IllegalArgumentException` for HTML, which can't be written as
    * one document. [[HtmlDocsGenerator]] always fails here.
    *
    * @param options
    *   What to document. See [[DocsGeneratorOptions]].
    */
  override protected def writeChars(sink: CharSink, options: DocsGeneratorOptions): Unit = {
    if (pageOptions(options).format == DocsFormat.Html)
      throw IllegalArgumentException(
        "HTML documentation can't be written as one document. Use generateFiles to write one " +
          "file for each page, or use DocsGenerator with the Markdown format.",
      )
    val site = new DocsSite(options.pruning, singleFile = true, options.linkStyle)
    // One document has a heading for each page, and no front matter
    val writer = PageWriter(site, options.copy(pageTitle = DocsPageTitle.Heading))
    sink.append(GeneratedHeader.html)
    writer.index(new Markdown(sink, 0))
    val md = new Markdown(sink, 1)
    site.elementsByKind.foreach { group =>
      group.elements.foreach { el =>
        val page = site.pageOf(el).get
        md.startAnchor()
        page.appendAnchor(md)
        md.endAnchor()
        writer.element(md, el, page)
      }
    }
  }

  /** The index and the pages of the classes and enums, as concepts of an OKF bundle, without the
    * generated header. Slots have no pages, so class pages show the URI, constraints and metadata
    * of each slot. The index lists the pages and the prefixes of the CURIEs on them. Names in code
    * and rules are left out.
    *
    * @param options
    *   What to document. The link style and `single_file` don't count.
    * @param linkInherited
    *   Whether class pages list inherited slots by name, see [[DocsSite.isAsInherited]]
    */
  private[generator] def conceptPages(
      options: DocsGeneratorOptions,
      linkInherited: Boolean = false,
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
    val writer = PageWriter(site, options, concepts = true, linkInherited)
    val pages = (site.classes ++ site.enums).map { el =>
      val page = site.pageOf(el).get
      (el = el, page = page, body = writer.elementPage(el, page))
    }
    (site = site, index = writer.indexPage, pages = pages)
  }

  /** Writes the pages of one [[DocsSite]] through a [[DocWriter]]. [[render]] creates a writer for
    * each page, in the format of [[options]]. [[writeChars]] uses one [[Markdown]] writer for the
    * whole document.
    *
    * @param concepts
    *   Whether the pages are concepts of an OKF bundle, as in [[conceptPages]]
    * @param linkInherited
    *   See [[conceptPages]]
    */
  private final class PageWriter(
      site: DocsSite,
      options: DocsGeneratorOptions,
      concepts: Boolean = false,
      linkInherited: Boolean = false,
  ) {
    private given MetadataLanguage = MetadataLanguage(options.metadataLanguage)

    private val treeRoot: Option[ClassView] = sv.treeRoot

    /** Whether the title of each page is in its front matter, rather than its heading. */
    private val frontMatter = options.pageTitle == DocsPageTitle.FrontMatter

    private def indexTitle: String = sv.root.title.localized.getOrElseFast(sv.root.name)

    private def elementTitle(el: ElementView[?, ?], page: Page): String =
      s"${page.kind.label}: ${el.name}"

    /** The index page as a file of its own. */
    def indexPage: String = render(indexTitle)(index(_))

    /** The page about [[el]] as a file of its own. */
    def elementPage(el: ElementView[?, ?], page: Page): String =
      render(elementTitle(el, page))(element(_, el, page))

    /** Returns the title of the index page, and its content without the title heading, front matter
      * or generated header.
      */
    def untitledIndex: (title: String, content: String) =
      (title = indexTitle, content = content(index(_, titled = false)))

    /** Returns the title and content of the page about [[el]], in the same form as
      * [[untitledIndex]].
      */
    def untitledElement(el: ElementView[?, ?], page: Page): (title: String, content: String) =
      (title = elementTitle(el, page), content = content(element(_, el, page, titled = false)))

    /** Returns the output of [[write]], without front matter or the generated header. */
    private def content(write: DocWriter => Unit): String = {
      val sink = new StringSink
      write(pageWriter(sink, options.format))
      sink.result
    }

    /** One page as a string: the front matter, if there is one, then the generated header, unless
      * the page is a concept, then what [[write]] writes.
      */
    private def render(title: String)(write: DocWriter => Unit): String = {
      val sink = new StringSink
      if (frontMatter) {
        sink.append("---\ntitle: ")
        yamlString(sink, title)
        sink.append("\n---\n\n")
      }
      if (!concepts) sink.append(GeneratedHeader.html)
      write(pageWriter(sink, options.format))
      sink.result
    }

    /** Writes the index page: what the schema is, and a table of each kind of element.
      *
      * @param titled
      *   Whether the page starts with a title heading. False by default if the title is in front
      *   matter.
      */
    def index(md: DocWriter, titled: Boolean = !frontMatter): Unit = {
      val schema = sv.root
      if (titled) {
        md.startHeading(1)
        md.text(indexTitle)
        md.endHeading()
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
        if (isLinkable(l)) md.link(_.append(l))(md.text(l))
        else md.text(l)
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
        site.elementsByKind.foreach { group =>
          elementTable(md, group.kind.groupLabel, group.kind.label, group.elements) {
            case cv: ClassView => classSuffix(cv)
            case _ => ""
          }
        }
        indexSections(md, site)
      }
    }

    private def classSuffix(cv: ClassView): String =
      if (cv.cls.`abstract`) " (abstract)" else if (cv.cls.mixin) " (mixin)" else ""

    /** A table of [[elements]] with their descriptions, under its own heading. */
    private def elementTable[V <: ElementView[?, ?]](
        md: DocWriter,
        title: String,
        column: String,
        elements: Seq[V],
        from: Option[Page] = None,
    )(suffix: V => String): Unit =
      if (elements.nonEmpty) {
        md.heading(2, title)
        md.tableHeader(column, "Description")
        elements.foreach { el =>
          md.startRow()
          link(md, el, from)
          md.plain(suffix(el))
          md.nextCell()
          summary(md, meta(el), from)
          md.endRow()
        }
        md.endTable()
      }

    /** A table of the prefixes of the CURIEs on the pages written so far, and on this one. */
    private def prefixTable(md: DocWriter): Unit =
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
        md.endTable()
      }

    /** A list of links to the pages of [[elements]], each with its summary, under its own heading.
      */
    private def elementList(md: DocWriter, title: String, elements: Seq[ElementView[?, ?]]): Unit =
      if (elements.nonEmpty) {
        md.heading(2, title)
        elements.foreach { el =>
          md.startNestedItem(0)
          link(md, el, None)
          el match {
            case cv: ClassView => md.plain(classSuffix(cv))
            case _ =>
          }
          if (meta(el).description.localized.isDefined) md.plain(" - ")
          summary(md, meta(el), None)
          md.endItem()
        }
        md.endList()
      }

    /** Writes the page about [[el]]. [[page]] is that page.
      *
      * @param titled
      *   See [[index]]
      */
    def element(
        md: DocWriter,
        el: ElementView[?, ?],
        page: Page,
        titled: Boolean = !frontMatter,
    ): Unit = {
      val from = Some(page)
      if (titled) {
        md.startHeading(1)
        md.text(elementTitle(el, page))
        md.endHeading()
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

    private def classPage(md: DocWriter, cv: ClassView, from: Option[Page]): Unit = {
      val cls = cv.cls
      uriItem(md, cv)
      if (cls.`abstract`)
        md.item("Abstract", "yes, so data can only have instances of its subclasses")
      if (cls.mixin) {
        md.startItem("Mixin")
        md.plain("yes, so other classes can add its slots with ")
        md.code("mixins")
        md.endItem()
      }
      if (treeRoot.exists(_ eq cv)) md.item("Tree root", "yes")
      // Rules are conditions on several slots at once, which need more than a line each
      if (cls.rules.nonEmpty && !concepts) {
        md.startItem("Rules")
        md.number(cls.rules.size)
        md.plain(", not shown here. See the schema.")
        md.endItem()
      }
      cls.isA.foreachFast { parent =>
        md.startItem("Parent")
        classLinkByName(md, ClassName.of(parent), from)
        md.endItem()
      }
      if (cls.mixins.nonEmpty) {
        md.startItem("Mixins")
        joined(md, cls.mixins)(m => classLinkByName(md, ClassName.of(m), from))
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

      val allRows = site.slotRowsOf(cv)
      if (allRows.nonEmpty) {
        md.heading(2, "Slots")
        val (named, rows) =
          if (linkInherited) allRows.partition(site.isAsInherited(cv, _)) else (Nil, allRows)
        if (rows.nonEmpty) slots(md, cv, rows, from)
        if (named.nonEmpty) inheritedNames(md, cv, named, from)
      }

      uniqueKeys(md, cv, from)
      usages(md, cv, from)
      functionUsages(md, cv, from)
    }

    /** [[rows]] of [[cv]] in the configured layout. */
    private def slots(
        md: DocWriter,
        cv: ClassView,
        rows: Seq[SlotRow],
        from: Option[Page],
    ): Unit = {
      def items(rows: Seq[SlotRow], showInheritance: Boolean): Unit =
        rows.foreach { row =>
          val av = row.attribute
          val page = if (row.topLevel) site.slotPage(av.slotView.slot.name) else None
          val inheritedFrom = if (showInheritance) row.inheritedFrom else None
          slotItem(md, av, page, None, inheritedFrom, from)
        }
      if (options.slotLayout == DocsSlotLayout.List) {
        items(rows, showInheritance = true)
        md.endList()
      } else if (options.slotLayout == DocsSlotLayout.Grouped) {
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
              md.plain("From ")
              link(md, anc, from)
              md.endHeading()
            }
          }
          items(group, showInheritance = !headings)
        }
        md.endList()
      } else {
        md.tableHeader("Name", "Range", "Cardinality", "Description", "Inherited from")
        rows.foreach { row =>
          md.startRow()
          slotCells(md, row, from)
          md.nextCell()
          row.inheritedFrom.foreachFast(anc => link(md, anc, from))
          md.endRow()
        }
        md.endTable()
      }
    }

    /** The names of [[rows]] of [[cv]], under links to the classes they come from, nearest first.
      */
    private def inheritedNames(
        md: DocWriter,
        cv: ClassView,
        rows: Seq[SlotRow],
        from: Option[Page],
    ): Unit = {
      md.heading(3, "Inherited slots")
      val groups = rows.groupBy(_.inheritedFrom.get.name)
      cv.ancestorsWithSelf.foreach { anc =>
        groups.get(anc.name).foreach { group =>
          md.startNestedItem(0)
          md.plain("From ")
          link(md, anc, from)
          md.plain(": ")
          joined(md, group)(row => md.text(row.attribute.slotView.name))
          md.endItem()
        }
      }
      md.endList()
    }

    /** A table of the `unique_keys` of [[cv]], with the slots of each. */
    private def uniqueKeys(md: DocWriter, cv: ClassView, from: Option[Page]): Unit =
      if (cv.cls.uniqueKeys.nonEmpty) {
        md.heading(2, "Unique keys")
        md.tableHeader("Name", "Slots", "Description")
        cv.cls.uniqueKeys.foreach { (name, key) =>
          md.startRow()
          md.text(name)
          md.nextCell()
          joined(md, key.uniqueKeySlots) { slot =>
            val page =
              if (site.isTopLevelSlot(cv, SlotName.of(slot))) site.slotPage(slot.value) else None
            page.foldFast(md.text(slot.value))(p => pageLink(md, slot.value, from, p))
          }
          md.nextCell()
          val description = key.description.localized
          description.foreachFast(md.oneLine)
          if (key.considerNullsInequal) {
            if (description.isDefined) md.plain(" ")
            md.plain("Missing values never match.")
          }
          md.endRow()
        }
        md.endTable()
      }

    /** The `is_a` ancestors of [[cv]] and its direct children, as a nested list. Left out if [[cv]]
      * has neither.
      */
    private def inheritance(
        md: DocWriter,
        cv: ClassView,
        children: Seq[ClassView],
        from: Option[Page],
    ): Unit = {
      val ancestors = mutable.ListBuffer.empty[ClassName]
      val seen = mutable.HashSet(cv.name)
      var parent = cv.cls.isA.mapFast(r => ClassName(r.value))
      while (parent.isDefined && seen.add(parent.get)) {
        ancestors.prepend(parent.get)
        parent = sv.classes.get(parent.get).flatMapFast(_.cls.isA.mapFast(r => ClassName(r.value)))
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
        md.startStrong()
        md.text(cv.name)
        md.endStrong()
        md.endItem()
        children.foreach { child =>
          md.startNestedItem(depth + 1)
          link(md, child, from)
          md.endItem()
        }
        md.endList()
      }
    }

    private def slotPage(md: DocWriter, s: SlotView, from: Option[Page]): Unit = {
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
        slotLinkByName(md, SlotName.of(parent), from)
        md.endItem()
      }
      if (slot.mixins.nonEmpty) {
        md.startItem("Mixins")
        joined(md, slot.mixins)(m => slotLinkByName(md, SlotName.of(m), from))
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
        md.endTable()
      }
      examples(md, slot)
    }

    /** Where data can have the slot [[s]]: the classes that have it, and where data has each of
      * them. A class that data has nowhere else is listed last, on one line with the others.
      *
      * In a schema where many classes link to each other this can be very long, so each list is cut
      * short at one of the limits in [[DocsGenerator]], with a count of what is left out.
      */
    private def whereUsed(md: DocWriter, s: SlotView, from: Option[Page]): Unit = {
      val holders = site.classesWith(s)
      if (holders.nonEmpty) {
        md.heading(2, "Where you can use it")
        val isRoot = (cv: ClassView) => treeRoot.exists(_ eq cv)
        val (placed, others) = holders.partition(cv => isRoot(cv) || site.isPlaced(cv))
        val placedShown = shown(placed.size, MaxUsageClasses)
        placed.take(placedShown).foreach { holder =>
          val places = site.placesOf(holder)
          md.startNestedItem(0)
          md.plain("In ")
          classLabelLink(md, holder, from)
          if (isRoot(holder)) md.plain(", at the top level")
          if (places.nonEmpty) md.plain(if (isRoot(holder)) ", and under:" else ", under:")
          md.endItem()
          val placesShown = shown(places.size, MaxUsagePlaces)
          places.take(placesShown).foreach { place =>
            md.startNestedItem(1)
            orJoinedAtMost(md, place.slots, MaxUsagePlaceSlots, "slots") { av =>
              // The name the data has for the slot, linked to its page if it has one
              val name = av.slotView.name
              val page =
                if (site.isTopLevelSlot(place.classes.head, name)) site.slotPage(name) else None
              page.foldFast(md.code(av.slotView.aliasedName)) { p =>
                md.link(site.appendHref(_, from, p))(md.code(av.slotView.aliasedName))
              }
            }
            md.plain(" of ")
            orJoinedAtMost(md, place.classes, MaxUsagePlaceClasses, "classes")(cv =>
              classLabelLink(md, cv, from),
            )
            md.endItem()
          }
          if (places.size > placesShown) {
            md.startNestedItem(1)
            md.plain("and ")
            md.number(places.size - placesShown)
            md.plain(" more")
            md.endItem()
          }
        }
        if (placed.size > placedShown) {
          md.startNestedItem(0)
          md.plain("In ")
          md.number(placed.size - placedShown)
          md.plain(" more classes")
          md.endItem()
        }
        if (others.nonEmpty) {
          md.startNestedItem(0)
          md.plain(if (placed.isEmpty) "In " else "Also in ")
          val othersShown = shown(others.size, MaxUsageClasses)
          joined(md, others.take(othersShown))(cv => classLabelLink(md, cv, from))
          if (others.size > othersShown) {
            md.plain(" and ")
            md.number(others.size - othersShown)
            md.plain(" more classes")
          }
          md.endItem()
        }
        md.endList()
      }
    }

    /** At most [[max]] of [[items]], as in [[orJoined]]. If there are more, the last of them is
      * followed by "or" and how many more [[noun]] there are.
      */
    private def orJoinedAtMost[A](md: DocWriter, items: Seq[A], max: Int, noun: String)(
        write: A => Unit,
    ): Unit =
      if (items.size <= shown(items.size, max)) orJoined(md, items)(write)
      else {
        joined(md, items.take(max))(write)
        md.plain(" or ")
        md.number(items.size - max)
        md.plain(s" more $noun")
      }

    /** [[cv]] by its label from [[classLabel]] or its name, linked to its page. */
    private def classLabelLink(md: DocWriter, cv: ClassView, from: Option[Page]): Unit = {
      val label = classLabel(cv).getOrElse(cv.name)
      site.pageOf(cv).foldFast(md.text(label))(p => pageLink(md, label, from, p))
    }

    /** [[items]] written by [[write]], with commas between them and "or" before the last. */
    private def orJoined[A](md: DocWriter, items: Seq[A])(write: A => Unit): Unit =
      items.zipWithIndex.foreach { (item, i) =>
        if (i > 0) md.plain(if (i == items.size - 1) " or " else ", ")
        write(item)
      }

    private def subsetPage(md: DocWriter, s: SubsetView, from: Option[Page]): Unit = {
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

    private def enumPage(md: DocWriter, ev: EnumView, from: Option[Page]): Unit = {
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
            md.plain(" (")
            md.code(a)
            md.plain(" in data)")
          }
          md.nextCell()
          pv.meaning.foreachFast(m => uri(md, m, ev.definingPrefixes))
          md.nextCell()
          pv.title.localized.foreachFast { t =>
            md.startStrong()
            md.text(t)
            md.endStrong()
            if (pv.description.isDefined) md.plain(": ")
          }
          pv.description.localized.foreachFast(d => md.allOnOneLine(localLinks(d, from)))
          md.endRow()
        }
        md.endTable()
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
    private def valueSources(md: DocWriter, ev: EnumView, from: Option[Page]): Boolean = {
      val e = ev._enum
      val hasSources = e.inherits.nonEmpty || e.include.nonEmpty || e.minus.nonEmpty ||
        e.concepts.nonEmpty || e.codeSet.isDefined || e.reachableFrom.isDefined
      if (hasSources) {
        given PrefixMap = ev.definingPrefixes
        md.heading(2, "Values from")
        if (e.inherits.nonEmpty) {
          md.startItem("Inherits")
          joined(md, e.inherits)(i => enumLinkByName(md, EnumName.of(i), from))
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
    private def enumExpression(md: DocWriter, x: AnonymousEnumExpression, from: Option[Page])(using
        prefixes: PrefixMap,
    ): Unit = {
      var first = true
      def part(label: String)(write: => Unit): Unit = {
        if (!first) md.plain("; ")
        md.plain(label)
        write
        first = false
      }
      if (x.permissibleValues.nonEmpty)
        part("values ")(joined(md, x.permissibleValues.keys)(md.code))
      if (x.inherits.nonEmpty)
        part("values of ")(joined(md, x.inherits)(i => enumLinkByName(md, EnumName.of(i), from)))
      if (x.concepts.nonEmpty)
        part("concepts ")(joined(md, x.concepts)(c => uri(md, c, prefixes)))
      x.codeSet.foreachFast(c => part("code set ")(uri(md, c, prefixes)))
      x.reachableFrom.foreachFast { q =>
        part("terms reachable from ")(joined(md, q.sourceNodes)(n => uri(md, n, prefixes)))
      }
      if (first) md.plain("a value set that this page doesn't show")
    }

    /** List items for a query that finds the values of an enum in an ontology. */
    private def reachability(
        md: DocWriter,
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

    private def typePage(md: DocWriter, tv: TypeView, from: Option[Page]): Unit = {
      val t = tv._type
      uriItem(md, tv)
      t.typeof.foreachFast { parent =>
        md.startItem("Parent")
        typeLinkByName(md, TypeName.of(parent), from)
        md.endItem()
      }
      if (t.unionOf.nonEmpty) {
        md.startItem("Union of")
        joined(md, t.unionOf)(m => typeLinkByName(md, TypeName.of(m), from))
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

    private def functionPage(md: DocWriter, fv: FunctionView, from: Option[Page]): Unit = {
      uriItem(md, fv)
      md.startItem("Parameters")
      fv.parameters.foldFast(md.plain("none"))(cv => link(md, cv, from))
      md.endItem()
      md.startItem("Returns")
      fv.returns.foldFast(md.plain("nothing"))(el => link(md, el, from))
      md.endItem()
      if (fv.function.errors.nonEmpty) {
        md.startItem("Errors")
        joined(md, fv.function.errors)(e => classLinkByName(md, ClassName.of(e), from))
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
          if (options.slotLayout != DocsSlotLayout.Table) {
            attributes.foreach { av =>
              val name = av.slotView.name
              val page = if (site.isTopLevelSlot(cv, name)) site.slotPage(name) else None
              slotItem(md, av, page, av.slotView.slot.ifabsent, None, from)
            }
            md.endList()
          } else {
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
            md.endTable()
          }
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
        md.endTable()
      }
    }

    /** A table of the functions that use [[el]] as their parameters, their return value or one of
      * their errors.
      */
    private def functionUsages(md: DocWriter, el: ElementView[?, ?], from: Option[Page]): Unit = {
      val usages = site.functionUsagesOf(el)
      if (usages.nonEmpty) {
        md.heading(2, "Functions")
        md.tableHeader("Function", "Used as", "Description")
        usages.foreach { usage =>
          md.startRow()
          link(md, usage.functionView, from)
          md.nextCell()
          md.plain(usage.role.label)
          md.nextCell()
          summary(md, usage.functionView.function, from)
          md.endRow()
        }
        md.endTable()
      }
    }

    /** A table of the slots that have [[el]] as their range. */
    private def usages(md: DocWriter, el: ElementView[?, ?], from: Option[Page]): Unit = {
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
        md.endTable()
      }
    }

    /** List items for the constraints of a slot. */
    private def slotItems(md: DocWriter, slot: SlotDefinition): Unit = {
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
    private def nameItems(md: DocWriter, el: ElementView[?, ?]): Unit = {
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
          md.plain(" (")
          md.plain(ts.mkString(", "))
          md.plain(")")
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
      case s: SlotView => codeTargets.map(t => (t.language, t.renamer.slotName(s)))
      case fv: FunctionView => codeTargets.map(t => (t.language, t.renamer.functionName(fv)))
      case _ => Nil
    }

    /** List items for the metadata that every element can have. */
    private def metadataItems(md: DocWriter, el: ElementView[?, ?], from: Option[Page]): Unit = {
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
          site.pageAtUri(UriOrCurie.asUri(u).iri).foldFast(linkedUri(md, u, summon[PrefixMap])) {
            page => md.link(site.appendHref(_, from, page))(uri(md, u, summon[PrefixMap]))
          }
        }
        md.endItem()
      }
      if (m.inSubset.nonEmpty) {
        md.startItem("Subsets")
        joined(md, m.inSubset) { r =>
          sv.subsets.get(SubsetName.of(r)).flatMap(site.pageOf)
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
    private def uri(md: DocWriter, u: UriOrCurie, prefixes: PrefixMap): Unit = {
      val compacted = compact(u.original, prefixes)
      md.code(if (compacted ne null) compacted else u.original)
    }

    /** Like [[uri]], but linked to the full URI when that is a web address. Only for slots that
      * point to a page, such as `see_also`.
      */
    private def linkedUri(md: DocWriter, u: UriOrCurie, prefixes: PrefixMap): Unit = {
      val uri = u.original
      val compacted = compact(uri, prefixes)
      val curie = if (compacted ne null) compacted else uri
      if (isLinkable(uri)) md.link(_.append(uri))(md.code(curie))
      else md.code(curie)
    }

    /** The list item with the URI of [[el]]. */
    private def uriItem(md: DocWriter, el: ElementView[?, ?]): Unit = {
      md.startItem("URI")
      val full = el.uri.original
      val compacted = compact(full, el.definingPrefixes)
      if (compacted ne null) {
        md.code(compacted)
        md.plain(" (")
        md.code(full)
        md.plain(")")
      } else md.code(full)
      md.endItem()
    }

    private def urisItem(md: DocWriter, label: String, uris: Seq[UriOrCurie])(using
        r: PrefixMap,
    ): Unit =
      if (uris.nonEmpty) {
        md.startItem(label)
        joined(md, uris)(u => uri(md, u, r))
        md.endItem()
      }

    private def examples(md: DocWriter, el: CommonMetadata): Unit =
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
        md.endTable()
      }

    /** The first paragraph of the description of [[el]], on one line, to fit in a table cell or a
      * list item.
      */
    private def summary(md: DocWriter, el: CommonMetadata, from: Option[Page]): Unit =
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
            site.pageAtUri(FullIri(m.group(1))).foldFast(Regex.quoteReplacement(m.matched)) {
              page =>
                val href = new StringSink
                site.appendHref(href, from, page)
                Regex.quoteReplacement(s"](${href.result})")
            },
        )

    private def deprecation(md: DocWriter, el: CommonMetadata): Unit =
      el.deprecated.localized.foreachFast(text => md.note("Deprecated", text))

    /** The range of a slot as it is in a class: links to the range, or to each range in its
      * `any_of`, `exactly_one_of` or `all_of`.
      */
    private def range(md: DocWriter, av: AttributeView, from: Option[Page]): Unit =
      if (hasExpressionRanges(av.slotView.slot)) expressionRanges(md, av.slotView.slot, from)
      else {
        av match {
          case _: AnyView => md.plain("Any")
          case a: ClassReferenceAttributeView =>
            link(md, a.classView, from)
            md.plain(" (reference)")
          case a: ClassInlineAttributeView => link(md, a.classView, from)
          case a: TypeAttributeView => link(md, a.typeView, from)
          case a: EnumAttributeView => link(md, a.enumView, from)
        }
      }

    /** The range of a top-level slot, which might not resolve until a class uses the slot. */
    private def slotRange(md: DocWriter, s: SlotView, from: Option[Page]): Unit =
      if (hasExpressionRanges(s.slot)) expressionRanges(md, s.slot, from)
      else linkByAnyName(md, ElementName.of(s.derivedRange), from)

    private def hasExpressionRanges(slot: SlotDefinition): Boolean =
      hasRanges(slot.anyOf) || hasRanges(slot.exactlyOneOf) || hasRanges(slot.allOf)

    /** Links to the ranges in the `any_of` of [[slot]], joined with "or", and to those in its
      * `exactly_one_of` and `all_of`, after "exactly one of" and "all of". Each list that has
      * ranges is written, separated by "; ".
      */
    private def expressionRanges(md: DocWriter, slot: SlotDefinition, from: Option[Page]): Unit = {
      var first = true
      def group(prefix: String, exprs: Seq[AnonymousSlotExpression], separator: String): Unit =
        if (hasRanges(exprs)) {
          if (!first) md.plain("; ")
          md.plain(prefix)
          var firstRange = true
          exprs.foreach { expr =>
            expr.range.foreachFast { r =>
              if (!firstRange) md.plain(separator)
              linkByAnyName(md, ElementName.of(r), from)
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
    private def slotCells(md: DocWriter, row: SlotRow, from: Option[Page]): Unit = {
      val av = row.attribute
      val slot = av.slotView.slot
      val page = if (row.topLevel) site.slotPage(slot.name) else None
      slotNameIn(md, av, page, from)
      md.plain(slotMarker(slot))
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
      * @param page
      *   The slot's page, which its name links to, if it has one
      * @param default
      *   The slot's default value, for a parameter of a function
      * @param inheritedFrom
      *   The class that the slot is inherited from, if it is not the class's own
      */
    private def slotItem(
        md: DocWriter,
        av: AttributeView,
        page: Option[Page],
        default: Option[String],
        inheritedFrom: Option[ClassView],
        from: Option[Page],
    ): Unit = {
      val slot = av.slotView.slot
      // The items are apart, so that each description is a paragraph of its item
      md.startSpacedItem()
      slotNameIn(md, av, page, from, strong = true)
      md.plain(slotMarker(slot))
      md.plain(" · ")
      if (slot.multivalued) md.plain("list of ")
      range(md, av, from)
      if (
        slot.multivalued &&
        (slot.exactCardinality.isDefined || slot.minimumCardinality.isDefined ||
          slot.maximumCardinality.isDefined)
      ) {
        md.plain(" · ")
        cardinality(md, slot)
        md.plain(" values")
      } else if (slot.required) {
        md.plain(" · ")
        md.badge("required")
      }
      default.foreachFast { d =>
        md.plain(" · default ")
        md.code(d)
      }
      inheritedFrom.foreachFast { anc =>
        md.plain(" · inherited from ")
        link(md, anc, from)
      }
      slot.description.localized.foreachFast { d =>
        md.itemParagraph()
        md.oneLine(localLinks(d, from))
      }
      if (concepts && page.isEmpty) slotFacts(md, av, from)
      else md.endItem()
    }

    /** The URI, constraints and metadata of the slot [[av]], which has no page of its own, as a
      * list in its list item. Ends the item.
      */
    private def slotFacts(md: DocWriter, av: AttributeView, from: Option[Page]): Unit = {
      val slot = av.slotView.slot
      given prefixes: PrefixMap = av.slotView.definingPrefixes
      def fact(label: String)(write: => Unit): Unit = {
        md.startItem(label, 1)
        write
        md.endItem()
      }
      md.startNestedList()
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
      if (slot.recommended) fact("Recommended")(md.plain("yes"))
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
            md.plain(" (")
            md.oneLine(d)
            md.plain(")")
          }
        }
      }
    }

    /** The name of a slot of [[cv]], linked to the slot's page if it is a documented top-level
      * slot, and its name in data if it has an `alias`.
      */
    private def slotName(
        md: DocWriter,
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
        md: DocWriter,
        av: AttributeView,
        page: Option[Page],
        from: Option[Page],
        strong: Boolean = false,
    ): Unit = {
      val slot = av.slotView
      val name = slot.name
      if (strong) md.startStrong()
      page.foldFast(md.text(name))(p => pageLink(md, name, from, p))
      if (strong) md.endStrong()
      if (slot.aliasedName != name) {
        md.plain(" (")
        md.code(slot.aliasedName)
        md.plain(" in data)")
      }
    }

    private def slotMarker(slot: SlotDefinition): String =
      if (slot.identifier) " (identifier)"
      else if (slot.key) " (key)"
      else if (slot.designatesType) " (type designator)"
      else ""

    /** A link to the page about [[el]], or its name as code if it is not documented. */
    private def link(md: DocWriter, el: ElementView[?, ?], from: Option[Page]): Unit =
      site.pageOf(el).foldFast(md.code(el.name))(p => pageLink(md, el.name, from, p))

    /** A link to the page [[to]], with [[label]] as its text. */
    private def pageLink(md: DocWriter, label: String, from: Option[Page], to: Page): Unit = {
      md.link(site.appendHref(_, from, to))(md.text(label))
    }

    private def classLinkByName(md: DocWriter, name: ClassName, from: Option[Page]): Unit =
      sv.classes.get(name).foldFast(md.code(name))(cv => link(md, cv, from))

    private def slotLinkByName(md: DocWriter, name: SlotName, from: Option[Page]): Unit =
      sv.slotDefinitions.get(name).foldFast(md.code(name))(s => link(md, s, from))

    private def enumLinkByName(md: DocWriter, name: EnumName, from: Option[Page]): Unit =
      sv.enums.get(name).foldFast(md.code(name))(ev => link(md, ev, from))

    private def typeLinkByName(md: DocWriter, name: TypeName, from: Option[Page]): Unit =
      sv.types.get(name).foldFast(md.code(name))(tv => link(md, tv, from))

    private def linkByAnyName(md: DocWriter, name: ElementName, from: Option[Page]): Unit =
      sv.elements.get(name).foldFast(md.code(name)) {
        case cv: ClassView if cv.isAny => md.plain("Any")
        case el => link(md, el, from)
      }
  }
}

object DocsGenerator {

  // Limits on the "Where you can use it" section of slot pages, which can otherwise grow to tens of
  // megabytes in a densely linked schema.

  /** The most classes listed in the section, both the ones listed with the slots that hold them and
    * the ones listed on one line at the end.
    */
  private[docs] val MaxUsageClasses = 20

  /** The most groups of slots listed under each class. */
  private[docs] val MaxUsagePlaces = 10

  /** The most slots in one group of slots. */
  private[docs] val MaxUsagePlaceSlots = 5

  /** The most classes in one group of slots. */
  private[docs] val MaxUsagePlaceClasses = 20

  /** Returns how many of [[size]] items to list, at most [[max]]. A list is cut short only when at
    * least two items are left out, so that "1 more" never takes the place of a single item.
    */
  private def shown(size: Int, max: Int): Int = if (size <= max + 1) size else max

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

  private def codeTargetsOf(using SchemaView): Seq[CodeTarget] = Seq(
    CodeTarget("Scala", ScalaRenamer(), ScalaGenerator.definesEnum),
    CodeTarget("TypeScript", TypeScriptRenamer(), _ => true),
    CodeTarget("Python", PydanticRenamer(), PydanticGenerator.definesEnum),
    CodeTarget("Java", JavaRenamer(), JavaGenerator.definesEnum),
    CodeTarget("Kotlin", KotlinRenamer(), KotlinGenerator.definesEnum),
    CodeTarget("Rust", RustRenamer(), RustGenerator.definesEnum),
    CodeTarget("GraphQL", GraphQlRenamer(), _ => true),
  )

  /** The metadata of [[el]], which every kind of element has. */
  private def meta(el: ElementView[?, ?]): CommonMetadata = el.inner.asInstanceOf[Element]

  /** Whether one of [[exprs]] has a range. */
  private def hasRanges(exprs: Seq[AnonymousSlotExpression]): Boolean =
    exprs.exists(_.range.isDefined)

  /** How many values a slot takes: `1`, `0..1`, or a range like `0..*` if it is multivalued. */
  private def cardinality(md: DocWriter, slot: SlotDefinition): Unit =
    if (slot.multivalued) {
      slot.exactCardinality.foldFast {
        md.number(slot.minimumCardinality.getOrElseFast(if (slot.required) 1 else 0))
        md.plain("..")
        slot.maximumCardinality.foldFast(md.plain("*"))(md.number)
      }(md.number)
    } else md.plain(if (slot.required) "1" else "0..1")

  /** A list item with a bold label and [[value]] as code. */
  private def codeItem(md: DocWriter, label: String, value: String): Unit = {
    md.startItem(label)
    md.code(value)
    md.endItem()
  }

  /** A list item with a bold label and [[n]]. */
  private def numberItem(md: DocWriter, label: String, n: Int): Unit = {
    md.startItem(label)
    md.number(n)
    md.endItem()
  }

  /** A list item with a bold label and [[values]] as code, if there are any. */
  private def codesItem(md: DocWriter, label: String, values: Seq[String]): Unit =
    if (values.nonEmpty) {
      md.startItem(label)
      joined(md, values)(md.code)
      md.endItem()
    }

  /** [[items]] written with [[write]], separated by commas. */
  private def joined[V](md: DocWriter, items: Iterable[V])(write: V => Unit): Unit = {
    var first = true
    items.foreach { item =>
      if (!first) md.plain(", ")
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
