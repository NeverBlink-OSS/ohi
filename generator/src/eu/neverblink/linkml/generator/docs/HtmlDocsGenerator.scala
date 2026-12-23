package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{DocsFormat, DocsGeneratorOptions}
import eu.neverblink.linkml.rdf.io.CharSink
import eu.neverblink.linkml.schemaview.SchemaView

/** Generator for the documentation of a LinkML schema as HTML: [[DocsGenerator]] with
  * [[DocsGeneratorOptions.format]] always `html`. A page has no `<html>` or `<body>`, so that it
  * can go into a site's template, and starts with its title as `<h1>`.
  *
  * [[generateFiles]] writes `index.html` plus `classes/<name>.html` and so on. With
  * [[DocsGeneratorOptions.onlyFile]], it writes only that file, such as `classes/person.html`.
  * Links follow [[DocsGeneratorOptions.linkStyle]]: `file` links to the `.html` files, and `folder`
  * suits a site that serves each page as a folder, such as `/classes/person/`.
  *
  * For a site that puts the pages in its own template, [[page]] gives a page's title apart from its
  * content, and [[nav]] the links of a sidebar.
  *
  * The pages are always files of their own. [[DocsGeneratorOptions.singleFile]] and front matter
  * don't count, and [[serialize]] fails.
  */
class HtmlDocsGenerator(using sv: SchemaView) extends DocsGenerator {

  /** [[options]] for HTML, whatever their format. */
  override protected def pageOptions(options: DocsGeneratorOptions): DocsGeneratorOptions =
    super.pageOptions(options.copy(format = DocsFormat.Html))

  override protected def writeChars(sink: CharSink, options: DocsGeneratorOptions): Unit =
    throw new UnsupportedOperationException(
      "HTML documentation is written as files, with generateFiles. One document is Markdown only.",
    )

  /** The page at [[file]], such as `index.html` or `classes/person.html`, for a site that shows the
    * title itself: the content has no title heading and no generated header. None if the schema has
    * no such page.
    *
    * The first page takes a pass over the whole schema. Each page after it takes much less, as long
    * as the options stay the same. [[nav]] and [[generateFiles]] with
    * [[DocsGeneratorOptions.onlyFile]] share that pass. Threads can share the generator, but it
    * writes one page at a time.
    *
    * @param options
    *   What to document. `format`, `only_file`, `single_file` and `page_title` don't count.
    */
  def page(
      file: String,
      options: DocsGeneratorOptions = DocsGeneratorOptions(),
  ): Option[HtmlDocsGenerator.Page] =
    untitledPage(options, file).map(p => HtmlDocsGenerator.Page(p.title, p.content))

  /** The sidebar of the documentation: a group for each kind of element, such as Classes, with a
    * link to the page of each, in the order of the index. Kinds without pages are left out.
    *
    * @param options
    *   See [[page]]. Use the same options for both, so that the sidebar lists the pages that exist.
    */
  def nav(options: DocsGeneratorOptions = DocsGeneratorOptions()): Seq[HtmlDocsGenerator.NavGroup] =
    pageGroups(options).map { group =>
      HtmlDocsGenerator.NavGroup(
        group.label,
        group.pages.map(p => HtmlDocsGenerator.NavPage(p.label, p.file)),
      )
    }
}

object HtmlDocsGenerator {

  /** A page of the documentation.
    *
    * @param title
    *   Its title as plain text, such as `Class: Person`, or the schema's title for the index. Not
    *   escaped.
    * @param html
    *   Its content, without the title
    */
  final case class Page(title: String, html: String)

  /** A group of the sidebar, such as `Classes`, with a link to each page in it. */
  final case class NavGroup(label: String, pages: Seq[NavPage])

  /** A link of the sidebar: the element's name, and the file of its page, such as
    * `classes/person.html`.
    */
  final case class NavPage(label: String, file: String)
}
