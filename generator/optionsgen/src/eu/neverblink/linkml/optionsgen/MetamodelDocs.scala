package eu.neverblink.linkml.optionsgen

import eu.neverblink.linkml.generator.docs.DocsGenerator
import eu.neverblink.linkml.generator.options.{
  DocsGeneratorOptions,
  DocsLinkStyle,
  DocsPageTitle,
  PruningMode,
}
import eu.neverblink.linkml.schemaview.{ClassView, SchemaIssues, SchemaView}

/** The pages of the docs site about the LinkML metamodel, written by our own docs generator. */
object MetamodelDocs {

  /** The pages as pairs of path, relative to the metamodel folder of the docs, and content. */
  def apply(): Seq[(path: String, content: String)] = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))
    val options = DocsGeneratorOptions(
      pruningMode = PruningMode.Skip,
      // Starlight shows the title of the front matter as the heading
      pageTitle = DocsPageTitle.FrontMatter,
      // Astro serves each page as a folder
      linkStyle = DocsLinkStyle.Folder,
    )
    Generator().generateFiles(options).map(f => (path = f.path, content = sidebarLabel(f.content)))
  }

  /** What schema authors call the metaclasses they write most. The metaclasses have no titles. */
  private val labels = Map(
    "schema_definition" -> "the schema",
    "class_definition" -> "a class",
    "slot_definition" -> "a slot",
    "enum_definition" -> "an enum",
    "type_definition" -> "a type",
    "subset_definition" -> "a subset",
    "permissible_value" -> "a permissible value",
    "anonymous_slot_expression" -> "a slot expression",
    "anonymous_class_expression" -> "a class expression",
    "anonymous_enum_expression" -> "an enum expression",
    "anonymous_type_expression" -> "a type expression",
  )

  private class Generator(using SchemaView) extends DocsGenerator {
    override protected def classLabel(cv: ClassView): Option[String] = labels.get(cv.name)
  }

  /** The sidebar groups pages by kind, so their labels there leave out the kind, like "Slot: " in
    * the title "Slot: range".
    */
  private def sidebarLabel(content: String): String =
    """(?m)^title: "(\w+): (.*)"$""".r.replaceFirstIn(content, "$0\nsidebar:\n  label: \"$2\"")
}
