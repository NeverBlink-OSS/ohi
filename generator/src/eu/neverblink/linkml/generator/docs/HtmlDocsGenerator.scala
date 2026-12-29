package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{DocsFormat, DocsGeneratorOptions}
import eu.neverblink.linkml.schemaview.SchemaView

/** Generator for the documentation of a LinkML schema as HTML. It is [[DocsGenerator]] with
  * [[DocsGeneratorOptions.format]] always set to `html`. A page has no `<html>` or `<body>`, so
  * that it can go into a site's template. It starts with its title as `<h1>`.
  *
  * [[generateFiles]] writes `index.html` plus `classes/<name>.html` and so on. With
  * [[DocsGeneratorOptions.onlyFile]], it writes only that file, such as `classes/person.html`.
  *
  * [[DocsGeneratorOptions.linkStyle]] sets how the pages link to each other. `file` links to the
  * `.html` files. `folder` links to folders, for a site that serves each page at a path such as
  * `/classes/person/`.
  *
  * A site that shows titles and a sidebar in its own template can use [[page]], which returns the
  * title separately from the content, and [[nav]], which returns the links of the sidebar.
  *
  * The pages are always separate files, so [[DocsGeneratorOptions.singleFile]] and
  * [[DocsGeneratorOptions.pageTitle]] are ignored. [[serialize]] fails with
  * `IllegalArgumentException`.
  */
class HtmlDocsGenerator(using sv: SchemaView) extends DocsGenerator {

  /** Sets the format of [[options]] to HTML. */
  override protected def pageOptions(options: DocsGeneratorOptions): DocsGeneratorOptions =
    super.pageOptions(options.copy(format = DocsFormat.Html))

  /** Returns the page at [[file]], such as `index.html` or `classes/person.html`, for a site that
    * shows the title itself. The content has no title heading and no generated header. Returns None
    * if the schema has no such page.
    *
    * The first page takes a pass over the whole schema. Each page after it is much faster, as long
    * as the options stay the same. [[nav]] and [[generateFiles]] with
    * [[DocsGeneratorOptions.onlyFile]] share that pass. Threads can share the generator, but it
    * writes one page at a time.
    *
    * @param options
    *   What to document. `format`, `only_file`, `single_file` and `page_title` are ignored.
    */
  def page(
      file: String,
      options: DocsGeneratorOptions = DocsGeneratorOptions(),
  ): Option[HtmlDocsGenerator.Page] =
    untitledPage(options, file).map(p => HtmlDocsGenerator.Page(p.title, p.content))

  /** Returns the sidebar of the documentation: a group for each kind of element, such as Classes,
    * with a link to the page of each element. The order is the same as on the index. Kinds without
    * pages are left out.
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
    *   The title as plain text, such as `Class: Person`. The title of the index is the schema's
    *   title. It is not escaped, so escape it before you put it in HTML.
    * @param html
    *   The content, without the title
    */
  final case class Page(title: String, html: String)

  /** A group of the sidebar, such as `Classes`, with a link to each page in it. */
  final case class NavGroup(label: String, pages: Seq[NavPage])

  /** A link of the sidebar.
    *
    * @param label
    *   The name of the element
    * @param file
    *   The file of its page, such as `classes/person.html`
    */
  final case class NavPage(label: String, file: String)
}
