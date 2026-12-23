package eu.neverblink.linkml.generator.okf

import eu.neverblink.linkml.generator.docs.{DocsGenerator, DocsSite}
import eu.neverblink.linkml.generator.options.{
  DocsGeneratorOptions,
  OkfGeneratorOptions,
  OkfInheritedSlots,
}
import eu.neverblink.linkml.metamodel.{CommonMetadata, Element}
import eu.neverblink.linkml.rdf.io.StringSink
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.LocalizedText.*
import eu.neverblink.linkml.runtime.{MetadataLanguage, UriOrCurie}
import eu.neverblink.linkml.schemaview.*
import eu.neverblink.linkml.schemaview.buildinfo.BuildConstants

import java.util.Locale

/** Generator for an [[https://okf.md/ Open Knowledge Format]] (OKF) bundle: Markdown files with
  * YAML front matter that describe the schema to agents.
  *
  * The files are `index.md`, which lists the concepts, plus a concept for each class,
  * `classes/<name>.md`, and each enum, `enums/<name>.md`. Slots and types have no files of their
  * own. Each class lists its slots with their URIs, constraints and metadata. The bodies are the
  * pages of [[DocsGenerator]].
  *
  * By default the output is a bundle of its own. Without [[OkfGeneratorOptions.bundleRoot]],
  * `index.md` has no front matter, so the output can be a folder of a larger bundle, such as
  * `ontology/`.
  *
  * Each concept says in `generated` that this generator made it, and in `sources` that it comes
  * from the schema. The `x-linkml-` keys link it to its parents and to the ranges of its own slots.
  */
class OkfGenerator(using sv: SchemaView) {
  import OkfGenerator.*

  /** The bundle, as pairs of file path and content. Paths are relative to the output folder and use
    * `/`.
    */
  def generateFiles(
      options: OkfGeneratorOptions = OkfGeneratorOptions(),
  ): Seq[(path: String, content: String)] = {
    given MetadataLanguage = MetadataLanguage(options.metadataLanguage)
    val (site, index, pages) = DocsGenerator().conceptPages(
      DocsGeneratorOptions(
        metadataLanguage = options.metadataLanguage,
        pruningMode = options.pruningMode,
        treeRoot = options.treeRoot,
      ),
      linkInherited = options.inheritedSlots == OkfInheritedSlots.Link,
    )
    val generatedBy = s"$Producer/${BuildConstants.version}"
    val files = Seq.newBuilder[(path: String, content: String)]
    files.addOne(
      (path = "index.md", content = if (options.bundleRoot) bundleFrontMatter + index else index),
    )
    pages.foreach { p =>
      files.addOne(
        (path = p.page.path, content = conceptFrontMatter(p.el, p.page, site, generatedBy) + p.body),
      )
    }
    files.result()
  }

  /** The front matter of the bundle-root `index.md`. */
  private def bundleFrontMatter(using MetadataLanguage): String = {
    val schema = sv.root
    val out = FrontMatter()
    out.field("okf_version", Version)
    out.field("title", schemaTitle)
    summary(schema).foreachFast(out.field("description", _))
    schema.license.foreachFast(l => out.field("license", spdxLicense(l)))
    out.result
  }

  private def schemaTitle(using MetadataLanguage): String =
    sv.root.title.localized.getOrElseFast(sv.root.name)

  /** The front matter of the concept about [[el]], a class or an enum, whose page is [[page]]. */
  private def conceptFrontMatter(
      el: ElementView[?, ?],
      page: DocsSite.Page,
      site: DocsSite,
      generatedBy: String,
  )(using MetadataLanguage): String = {
    val m = el.inner.asInstanceOf[Element]
    val out = FrontMatter()
    // In the order that OKF prefers
    out.field("type", if (el.isInstanceOf[EnumView]) "LinkML Enum" else "LinkML Class")
    out.field("resource", el.uri.original)
    out.field("title", el.name)
    summary(m).foreachFast(out.field("description", _))
    out.list("tags", (m.inSubset.map(_.value) ++ m.keywords.localized).distinct)
    if (m.deprecated.isDefined) {
      out.field("status", "deprecated")
      // The page of the replacement, if it has one
      m.deprecatedElementHasExactReplacement
        .flatMap { r =>
          val expanded = el.definingPrefixes.expandOrNull(r.original)
          site.pageAtUri(UriOrCurie.asUri(r).iri).orElse(Option(expanded).flatMap(site.pageAtUri))
        }
        .foreachFast { to =>
          val href = new StringSink
          site.appendHref(href, Some(page), to)
          out.field("superseded_by", href.result)
        }
    }
    out.generated(generatedBy)
    out.source(
      resource = sv.root.id.original,
      title = schemaTitle,
      lastModified = sv.root.lastUpdatedOn.mapFast(_.value).filter(isTimestamp),
    )
    graph(out, el, page, site)
    out.result
  }

  /** The `x-linkml-` keys of [[el]]: paths to its parents, and to the ranges of the slots that it
    * declares or changes with `slot_usage`.
    */
  private def graph(
      out: FrontMatter,
      el: ElementView[?, ?],
      page: DocsSite.Page,
      site: DocsSite,
  ): Unit = {
    def href(to: ElementView[?, ?]): Option[String] = site.pageOf(to).map { p =>
      val sink = new StringSink
      site.appendHref(sink, Some(page), p)
      sink.result
    }
    el match {
      case cv: ClassView =>
        cv.cls.isA.flatMap(p => sv.classes.get(ClassName.of(p))).flatMap(href).foreach { path =>
          out.field("x-linkml-is_a", path)
        }
        out.list(
          "x-linkml-mixins",
          cv.cls.mixins.flatMap(m => sv.classes.get(ClassName.of(m))).flatMap(href),
        )
        out.slots(site.slotRowsOf(cv).flatMap { row =>
          val av = row.attribute
          val own = row.inheritedFrom.isEmpty || cv.cls.slotUsage.contains(av.slotView.name)
          val range = av match {
            case a: ClassAttributeView if own => href(a.classView)
            case a: EnumAttributeView if own => href(a.enumView)
            case _ => None
          }
          range.map(r => (name = av.slotView.name, range = r))
        })
      case ev: EnumView =>
        out.list(
          "x-linkml-inherits",
          ev._enum.inherits.flatMap(i => sv.enums.get(EnumName.of(i))).flatMap(href),
        )
      case _ =>
    }
  }
}

object OkfGenerator {

  /** The version of OKF that the bundles follow. */
  val Version = "0.3"

  /** The name of this generator in `generated.by`, before its version. */
  private val Producer = "ohi-linkml"

  /** The first paragraph of the description of [[m]], on one line. */
  private def summary(m: CommonMetadata)(using MetadataLanguage): Option[String] =
    m.description.localized.mapFast { d =>
      d.trim.split("\n\\s*\n", 2).head.trim.replaceAll("\\s+", " ")
    }

  /** Whether [[text]] is a timestamp that OKF takes: an RFC 3339 date, or a date-time with an
    * offset.
    */
  private def isTimestamp(text: String): Boolean =
    text.matches("""\d{4}-\d{2}-\d{2}(T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2}))?""")

  private val CreativeCommons =
    """(?i)creativecommons\.org/licenses/(by(?:-nc)?(?:-sa|-nd)?)/(\d\.\d)""".r
  private val SpdxPage = """(?i)spdx\.org/licenses/([A-Za-z0-9.+-]+)""".r
  private val OpenSource = """(?i)opensource\.org/licenses?/([A-Za-z0-9.-]+)""".r

  /** The SPDX identifiers of the licenses at `opensource.org/licenses/<name>`. */
  private val openSourceIds = Map(
    "mit" -> "MIT",
    "mit-license" -> "MIT",
    "isc" -> "ISC",
    "isc-license" -> "ISC",
    "apache-2.0" -> "Apache-2.0",
    "bsd-2-clause" -> "BSD-2-Clause",
    "bsd-3-clause" -> "BSD-3-Clause",
    "mpl-2.0" -> "MPL-2.0",
  )

  /** [[license]] as an SPDX expression, which OKF asks for, if it is the address of a license that
    * has one, like `https://creativecommons.org/licenses/by/4.0/` for `CC-BY-4.0`. Otherwise
    * [[license]] as it is.
    */
  private[okf] def spdxLicense(license: String): String = {
    val address = license.trim
      .replaceFirst("""(?i)^https?://(www\.)?""", "")
      .replaceFirst("""(?i)(/legalcode(\.[a-z-]+)?|\.html|\.txt|\.php)?/?$""", "")
    address match {
      case CreativeCommons(kind, version) => s"CC-${kind.toUpperCase(Locale.ROOT)}-$version"
      case _ if address.equalsIgnoreCase("creativecommons.org/publicdomain/zero/1.0") => "CC0-1.0"
      case _ if address.equalsIgnoreCase("apache.org/licenses/LICENSE-2.0") => "Apache-2.0"
      case SpdxPage(id) => id
      case OpenSource(id) => openSourceIds.getOrElse(id.toLowerCase(Locale.ROOT), license)
      case _ => license
    }
  }

  /** YAML front matter, with its values in double quotes. */
  private final class FrontMatter {
    private val sink = new StringSink
    sink.append("---\n")

    def field(key: String, value: String): Unit = {
      sink.append(key)
      sink.append(": ")
      DocsGenerator.yamlString(sink, value)
      sink.append('\n')
    }

    /** A flow sequence of [[values]], left out if there are none. */
    def list(key: String, values: Seq[String]): Unit =
      if (values.nonEmpty) {
        sink.append(key)
        sink.append(": [")
        values.zipWithIndex.foreach { (v, i) =>
          if (i > 0) sink.append(", ")
          DocsGenerator.yamlString(sink, v)
        }
        sink.append("]\n")
      }

    /** A `sources` list with one entry. */
    def source(resource: String, title: String, lastModified: Option[String]): Unit = {
      sink.append("sources:\n  - resource: ")
      DocsGenerator.yamlString(sink, resource)
      sink.append("\n    title: ")
      DocsGenerator.yamlString(sink, title)
      lastModified.foreachFast { t =>
        sink.append("\n    last_modified: ")
        DocsGenerator.yamlString(sink, t)
      }
      sink.append('\n')
    }

    /** A map from slot names to ranges, left out if empty. */
    def slots(slots: Seq[(name: String, range: String)]): Unit =
      if (slots.nonEmpty) {
        sink.append("x-linkml-slots:\n")
        slots.foreach { s =>
          sink.append("  ")
          DocsGenerator.yamlString(sink, s.name)
          sink.append(": ")
          DocsGenerator.yamlString(sink, s.range)
          sink.append('\n')
        }
      }

    def generated(by: String): Unit = {
      sink.append("generated: { by: ")
      DocsGenerator.yamlString(sink, by)
      sink.append(" }\n")
    }

    /** The front matter, with the blank line after it. */
    def result: String = {
      sink.append("---\n\n")
      sink.result
    }
  }
}
