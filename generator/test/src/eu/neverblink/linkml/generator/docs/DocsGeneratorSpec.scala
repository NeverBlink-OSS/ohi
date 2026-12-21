package eu.neverblink.linkml.generator.docs

import eu.neverblink.linkml.generator.options.{
  DocsGeneratorOptions,
  DocsLinkStyle,
  DocsPageTitle,
  DocsSlotLayout,
  ErDiagramGeneratorOptions,
  PydanticGeneratorOptions,
  PruningMode,
}
import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator
import eu.neverblink.linkml.generator.pydantic.PydanticGenerator
import eu.neverblink.linkml.metamodel.{ClassDefinition, Prefix, SchemaDefinition}
import eu.neverblink.linkml.runtime.Uri
import eu.neverblink.linkml.schemaview.{ClassView, ElementView, SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.collection.immutable.VectorMap

class DocsGeneratorSpec extends AnyWordSpec, Matchers {

  /** Load a self-contained schema, for the cases the model catalogue does not cover. */
  private def schemaOf(body: String): SchemaView =
    SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://neverblink.eu/test/
           |name: test
           |default_range: string
           |types:
           |  string:
           |    base: str
           |$body
           |""".stripMargin,
      ),
    )

  /** The generated files of [[sv]], keyed by path. */
  private def files(
      sv: SchemaView,
      options: DocsGeneratorOptions = DocsGeneratorOptions(),
  ): Map[String, String] =
    DocsGenerator(using sv).generateFiles(options).map(_.toTuple).toMap

  /** A schema with 25 classes, `C01` to `C25`, and one slot. */
  private lazy val manyClasses: SchemaView = schemaOf(
    (1 to 25)
      .map(n => f"  C$n%02d:\n    description: Class $n\n    slots: [label]")
      .mkString("classes:\n", "\n", "\nslots:\n  label:\n    description: A label"),
  )

  "DocsGenerator.generateFiles" should {
    "give every function of a catalogue model a page, and list it on the index" in {
      ModelCatalogue.all.filter(_.model.root.functions.nonEmpty).foreach { entry =>
        withClue(s"${entry.name}: ") {
          val pages = files(entry.model)
          val index = pages("index.md")
          index should include("## Functions")
          entry.model.root.functions.keys.foreach { name =>
            val page = entry.model.functions(name)
            pages.keySet should contain(s"functions/${DocsRenamer.functionName(page)}.md")
            index should include(s"| [$name](functions/")
          }
        }
      }
    }

    "describe what a function takes, gives back and fails with" in {
      val pages = files(ModelCatalogue.functions.returns.model)
      val fetch = pages("functions/fetch.md")
      fetch should include("# Function: fetch")
      fetch should include("- **Parameters:** [FetchRequest](../classes/fetch_request.md)")
      fetch should include("- **Returns:** [Item](../classes/item.md)")
      fetch should include("## Parameters")
      // The slots of the parameter class are the parameters, so they are shown on the page
      fetch should include(
        "- **id** · [string](../types/string.md) · *required*\n\n    Identifier to fetch.\n",
      )
      fetch should include("## Errors")
      fetch should include("| [Closed](../classes/closed.md) | The store is closed. |")

      val reindex = pages("functions/list_items.md")
      reindex should include("- **Parameters:** none")
      pages("functions/status.md") should include(
        "- **Returns:** [Status](../enums/status.md)",
      )
      pages("functions/total_value.md") should include(
        "- **Returns:** [Price](../types/price.md)",
      )
    }

    "list the functions that use a class, an enum or a type" in {
      val pages = files(ModelCatalogue.functions.returns.model)
      pages("classes/closed.md") should include(
        "| [fetch](../functions/fetch.md) | Error | Returns one item, which is a class. |",
      )
      pages("classes/fetch_request.md") should include(
        "| [fetch](../functions/fetch.md) | Parameters |",
      )
      pages("enums/status.md") should include(
        "| [status](../functions/status.md) | Return value |",
      )
      pages("types/price.md") should include(
        "| [total_value](../functions/total_value.md) | Return value |",
      )
    }

    "leave functions out when pruning from the tree root" in {
      val pages = files(
        ModelCatalogue.functions.returns.model,
        DocsGeneratorOptions(pruningMode = PruningMode.TreeRoot),
      )
      pages.keys.filter(_.startsWith("functions/")) shouldBe empty
      pages("index.md") should not include "## Functions"
    }

    "write an index plus a page for each class, slot, enum and type in its own folder" in {
      val result = files(ModelCatalogue.`enum`.model)
      result.keySet shouldBe Set(
        "index.md",
        "classes/some_class.md",
        "enums/some_enum.md",
        "types/string.md",
      )
    }

    "write only the file that only_file names, as it is among all the files" in {
      ModelCatalogue.all.foreach { entry =>
        withClue(s"${entry.name}: ") {
          files(entry.model).foreach { (path, content) =>
            files(entry.model, DocsGeneratorOptions(onlyFile = Some(path))) shouldBe
              Map(path -> content)
          }
        }
      }
    }

    "write each page alone as it is among all the files, with one generator and other options" in {
      val sv = ModelCatalogue.inheritance.model
      val generator = DocsGenerator(using sv)
      for (mode <- Seq(PruningMode.Schema, PruningMode.Skip, PruningMode.Schema)) {
        val options = DocsGeneratorOptions(pruningMode = mode)
        files(sv, options).foreach { (path, content) =>
          generator.generateFiles(options.copy(onlyFile = Some(path))).map(_.toTuple).toMap shouldBe
            Map(path -> content)
        }
      }
    }

    "write nothing when only_file names no file" in {
      val sv = ModelCatalogue.inheritance.model
      files(sv, DocsGeneratorOptions(onlyFile = Some("classes/nothing.md"))) shouldBe empty
      files(sv, DocsGeneratorOptions(onlyFile = Some("docs.md"))) shouldBe empty
      files(sv, DocsGeneratorOptions(singleFile = true, onlyFile = Some("docs.md"))).keySet shouldBe
        Set("docs.md")
      files(sv, DocsGeneratorOptions(singleFile = true, onlyFile = Some("index.md"))) shouldBe
        empty
    }

    "name the path and the content of each file" in {
      val index = DocsGenerator(using ModelCatalogue.inheritance.model).generateFiles().head
      index.path shouldBe "index.md"
      index.content should startWith("<!-- Generated by ohi LinkML from ")
      DocsSite.PageKind.values.map(_.dir).toSeq shouldBe
        Seq("classes", "slots", "enums", "types", "functions", "subsets", "all")
      DocsSite.PageKind.elementKinds.map(_.dir) shouldBe
        Seq("classes", "slots", "enums", "types", "functions", "subsets")
    }

    "list only the first index_limit elements of a kind, and all of them on pages of their own" in {
      val result =
        files(manyClasses, DocsGeneratorOptions(indexLimit = Some(10), listPageSize = 10))
      result.keySet.filter(_.startsWith("all/")) shouldBe
        Set("all/classes-1.md", "all/classes-2.md", "all/classes-3.md")
      result.keySet.count(_.startsWith("classes/")) shouldBe 25

      val index = result("index.md")
      index should include("| [C10](classes/c10.md) | Class 10 |\n")
      index should not include "[C11]"
      index should include(
        "| [C10](classes/c10.md) | Class 10 |\n\n" +
          "The first 10 of 25 classes. [All classes](all/classes-1.md)\n\n",
      )
      // The slots are no more than the limit, so the index lists them all
      index should include("| [label](slots/label.md) |")

      val second = result("all/classes-2.md")
      second should include("# Classes\n\n")
      second should include(
        "11 to 20 of 25. [Index](../index.md) · [Previous](classes-1.md) · [Next](classes-3.md)\n\n",
      )
      second should include("| Class | Description |\n")
      second should include("| [C11](../classes/c11.md) | Class 11 |\n")
      second should include("| [C20](../classes/c20.md) | Class 20 |\n")
      second should not include "[C21]"
      result("all/classes-1.md") should not include "[Previous]"
      result("all/classes-3.md") should include("21 to 25 of 25. [Index](../index.md) · [Previous]")
      result("all/classes-3.md") should not include "[Next]"
    }

    "link the pages of a full list to folders, and give them a title in front matter" in {
      val result = files(
        manyClasses,
        DocsGeneratorOptions(
          indexLimit = Some(10),
          listPageSize = 10,
          linkStyle = DocsLinkStyle.Folder,
          pageTitle = DocsPageTitle.FrontMatter,
        ),
      )
      result("index.md") should include("[All classes](all/classes-1/)")
      val second = result("all/classes-2.md")
      second should startWith("---\ntitle: \"Classes\"\n---\n\n")
      second should not include "# Classes"
      second should include("[Index](../../) · [Previous](../classes-1/) · [Next](../classes-3/)")
      second should include("| [C11](../../classes/c11/) | Class 11 |")
    }

    "write a page of a full list alone as it is among all the files" in {
      val options = DocsGeneratorOptions(indexLimit = Some(10), listPageSize = 10)
      val all = files(manyClasses, options)
      all.foreach { (path, content) =>
        files(manyClasses, options.copy(onlyFile = Some(path))) shouldBe Map(path -> content)
      }
      files(manyClasses, options.copy(onlyFile = Some("all/classes-4.md"))) shouldBe empty
      files(manyClasses, DocsGeneratorOptions(onlyFile = Some("all/classes-1.md"))) shouldBe empty
    }

    "list every element without index_limit, and in one document" in {
      files(manyClasses).keySet.filter(_.startsWith("all/")) shouldBe empty
      files(manyClasses)("index.md") should include("[C25]")
      val doc = files(manyClasses, DocsGeneratorOptions(singleFile = true, indexLimit = Some(10)))
      doc.keySet shouldBe Set("docs.md")
      doc("docs.md") should include("[C25](#class-c25)")
      doc("docs.md") should not include "All classes"
    }

    "start every page with the generated header" in {
      files(ModelCatalogue.inheritance.model).values.foreach { page =>
        page should startWith(
          "<!-- Generated by ohi LinkML from https://neverblink.eu/linkml/tests/inheritance/. " +
            "DO NOT EDIT. -->\n",
        )
      }
    }

    "describe the schema and list its elements on the index page" in {
      val index = files(ModelCatalogue.inheritance.model)("index.md")
      index should include("# inheritance\n")
      index should include("- **Tree root:** [ChildClass](classes/child_class.md)\n")
      index should include("| [BaseClass](classes/base_class.md) |  |\n")
      index should include("| [some_slot](slots/some_slot.md) |  |\n")
      index should include("| [string](types/string.md) | A character string |\n")
    }

    "list the slots of a class, with their ranges, cardinalities and where they come from" in {
      val page = files(
        ModelCatalogue.inheritance.model,
        DocsGeneratorOptions(slotLayout = DocsSlotLayout.List),
      )("classes/child_class.md")
      page should include("# Class: ChildClass\n")
      page should include("- **Parent:** [BaseClass](base_class.md)\n")
      page should include("- **Tree root:** yes\n")
      page should include(
        """## Slots
          |
          |- **[some_slot](../slots/some_slot.md)** · [string](../types/string.md)
          |
          |- **[some_other_slot](../slots/some_other_slot.md)** · [integer](../types/integer.md) · *required* · inherited from [BaseClass](base_class.md)
          |
          |- **[yet_another_slot](../slots/yet_another_slot.md)** · [BaseRefClass](base_ref_class.md) (reference) · *required*
          |""".stripMargin,
      )
    }

    "group the slots of a class by the class they come from, by default" in {
      val pages = files(ModelCatalogue.inheritance.model)
      pages("classes/child_class.md") should include(
        """## Slots
          |
          |### Own slots
          |
          |- **[some_slot](../slots/some_slot.md)** · [string](../types/string.md)
          |
          |- **[yet_another_slot](../slots/yet_another_slot.md)** · [BaseRefClass](base_ref_class.md) (reference) · *required*
          |
          |### From [BaseClass](base_class.md)
          |
          |- **[some_other_slot](../slots/some_other_slot.md)** · [integer](../types/integer.md) · *required*
          |
          |""".stripMargin,
      )
      // With one group, there are no headings
      pages("classes/base_class.md") should include(
        "## Slots\n\n- **[some_other_slot](../slots/some_other_slot.md)** · ",
      )
    }

    "list the slots of a class and the parameters of a function in tables, with slot_layout table" in {
      val options = DocsGeneratorOptions(slotLayout = DocsSlotLayout.Table)
      files(ModelCatalogue.inheritance.model, options)("classes/child_class.md") should include(
        """| Name | Range | Cardinality | Description | Inherited from |
          || --- | --- | --- | --- | --- |
          || [some_slot](../slots/some_slot.md) | [string](../types/string.md) | 0..1 |  |  |
          || [some_other_slot](../slots/some_other_slot.md) | [integer](../types/integer.md) | 1 |  | [BaseClass](base_class.md) |
          || [yet_another_slot](../slots/yet_another_slot.md) | [BaseRefClass](base_ref_class.md) (reference) | 1 |  |  |
          |""".stripMargin,
      )
      files(ModelCatalogue.functions.returns.model, options)("functions/fetch.md") should include(
        "| id | [string](../types/string.md) | 1 |  | Identifier to fetch. |",
      )
    }

    "show the inheritance of a class as a nested list" in {
      // Each level is indented by 4 spaces, as MkDocs needs. GitHub and other CommonMark tools
      // read it the same way as 2 spaces.
      val pages = files(ModelCatalogue.inheritance.model)
      pages("classes/child_class.md") should include(
        """## Inheritance
          |
          |- [BaseClass](base_class.md)
          |    - **ChildClass**
          |""".stripMargin,
      )
      pages("classes/base_class.md") should include(
        """- **BaseClass**
          |    - [ChildClass](child_class.md)
          |""".stripMargin,
      )
    }

    "mark identifiers and keep attributes without a slot page unlinked" in {
      val page = files(ModelCatalogue.inheritance.model)("classes/base_ref_class.md")
      page should include("- **id** (identifier) · [string](../types/string.md) · *required*\n")
    }

    "keep an attribute unlinked in subclasses when a top-level slot has its name" in {
      val sv = schemaOf(
        """classes:
          |  Base:
          |    attributes:
          |      name:
          |        description: The attribute
          |  Child:
          |    is_a: Base
          |  Other:
          |    slots: [name]
          |slots:
          |  name:
          |    description: The top-level slot
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("classes/child.md") should include(
        "- **name** · [string](../types/string.md) · inherited from [Base](base.md)\n\n" +
          "    The attribute\n",
      )
      pages("classes/other.md") should include(
        "- **[name](../slots/name.md)** · [string](../types/string.md)\n\n    The top-level slot\n",
      )
      pages("slots/name.md") should not include "child.md"
    }

    "show the slot as each class has it, after the slot_usage of the class" in {
      val sv = schemaOf(
        """classes:
          |  Base:
          |    slots: [size]
          |  Child:
          |    is_a: Base
          |  Strict:
          |    is_a: Base
          |    slot_usage:
          |      size:
          |        required: true
          |        description: The size, which must be given
          |slots:
          |  size:
          |    description: The size
          |""".stripMargin,
      )
      val pages = files(sv)
      val size = "- **[size](../slots/size.md)** · [string](../types/string.md)"
      pages("classes/base.md") should include(size + "\n\n    The size\n")
      pages("classes/child.md") should include(
        size + " · inherited from [Base](base.md)\n\n    The size\n",
      )
      pages("classes/strict.md") should include(
        size + " · *required* · inherited from [Base](base.md)\n\n    The size, which must be given\n",
      )
    }

    "list the slots that use a class as their range" in {
      val page = files(ModelCatalogue.inheritance.model)("classes/base_ref_class.md")
      page should include(
        """## Usages
          |
          || Used by | Slot | Cardinality |
          || --- | --- | --- |
          || [ChildClass](child_class.md) | [yet_another_slot](../slots/yet_another_slot.md) | 1 |
          |""".stripMargin,
      )
    }

    "add the top sections of a subclass after the facts of each element" in {
      val sv = ModelCatalogue.inheritance.model
      val generator = new DocsGenerator(using sv) {
        override protected def elementTopSections(
            md: Markdown,
            el: ElementView[?, ?],
            site: DocsSite,
        ): Unit = {
          md.heading(2, "Overview")
          md.paragraph(s"About ${el.name}, see [the index](${
              if (site.pageOf(el).isDefined) "../" else ""
            }index.md).")
        }
      }
      val pages = generator.generateFiles().map(_.toTuple).toMap
      pages("classes/child_class.md") should include(
        "- **Parent:** [BaseClass](base_class.md)\n\n## Overview\n\nAbout ChildClass, see [the index](../index.md).\n\n" +
          "## Inheritance",
      )
      pages("slots/some_slot.md") should include("## Overview\n\nAbout some_slot")
    }

    "add the sections of a subclass at the end of the pages" in {
      val sv = ModelCatalogue.inheritance.model
      val generator = new DocsGenerator(using sv) {
        override protected def indexSections(md: Markdown, site: DocsSite): Unit = {
          md.heading(2, "Diagram")
          md.codeBlock(
            "mermaid",
            ErDiagramGenerator(using sv).serialize(ErDiagramGeneratorOptions()),
          )
        }

        override protected def elementSections(
            md: Markdown,
            el: ElementView[?, ?],
            site: DocsSite,
        ): Unit = {
          md.startHeading(2)
          md.text("Notes on " + el.name)
          md.endBlock()
        }
      }
      val pages = generator.generateFiles().map(_.toTuple).toMap
      pages("index.md") should include("## Diagram\n\n```mermaid\n")
      pages("index.md") should include("erDiagram\n")
      pages("classes/child_class.md") should endWith("## Notes on ChildClass\n\n")
      // In one document, the pages are sections, so their headings are one level lower.
      val document = generator.serialize()
      document should include("## Diagram\n\n```mermaid\n")
      document should include("### Notes on ChildClass\n\n")
    }

    "list the classes that have a slot on the slot's page" in {
      val page = files(ModelCatalogue.inheritance.model)("slots/some_other_slot.md")
      page should include("# Slot: some_other_slot\n")
      page should include("- **Range:** [integer](../types/integer.md)\n")
      page should include("- **Cardinality:** 1\n")
      page should include(
        "| [BaseClass](../classes/base_class.md) | [integer](../types/integer.md) | 1 |\n",
      )
      // ChildClass inherits the slot unchanged, so it is not listed again in the table, only where
      // data can have the slot
      page.drop(page.indexOf("## Classes")) should not include "ChildClass"
      page should include("- In [ChildClass](../classes/child_class.md), at the top level\n")
    }

    "list the permissible values of an enum with their meanings" in {
      val page = files(ModelCatalogue.`enum`.model)("enums/some_enum.md")
      page should include(
        """| Value | Meaning | Description |
          || --- | --- | --- |
          || `SOME_OPTION` | `ex:some_option` |  |
          || `SOME_OTHER_OPTION` |  |  |
          || `YET_ANOTHER_OPTION` |  |  |
          |""".stripMargin,
      )
      page should include("| [SomeClass](../classes/some_class.md) | some_slot | 0..1 |\n")
    }

    "say when an enum has no fixed list of values" in {
      files(ModelCatalogue.emptyEnum.model).collect {
        case (path, page) if path.startsWith("enums/") => page
      }.foreach(_ should include("This enum has no fixed list of values."))
    }

    "say where the values of an enum come from" in {
      val sv = schemaOf(
        """prefixes:
          |  NCBITaxon: http://purl.obolibrary.org/obo/NCBITaxon_
          |enums:
          |  Base:
          |    permissible_values:
          |      a:
          |  Derived:
          |    inherits: [Base]
          |    include:
          |      - permissible_values:
          |          b:
          |    minus:
          |      - permissible_values:
          |          a:
          |  Species:
          |    reachable_from:
          |      source_nodes: [NCBITaxon:9606]
          |      is_direct: true
          |      include_self: true
          |""".stripMargin,
      )
      val pages = files(sv, DocsGeneratorOptions(pruningMode = PruningMode.Skip))
      pages("enums/derived.md") should include(
        """## Values from
          |
          |- **Inherits:** [Base](base.md)
          |- **Includes:** values `b`
          |- **Excludes:** values `a`
          |
          |## Permissible values
          |
          |The values come from the sources above, so they aren't listed here.
          |""".stripMargin,
      )
      pages("enums/species.md") should include(
        """## Values from
          |
          |- **Source nodes:** `NCBITaxon:9606`
          |- **Direct only:** yes
          |- **Includes the source nodes:** yes
          |""".stripMargin,
      )
    }

    "link mixins in both directions" in {
      val pages = files(ModelCatalogue.mixin.model)
      pages("classes/some_class.md") should include(
        "- **Mixins:** [SomeOtherClass](some_other_class.md)\n",
      )
      pages("classes/some_other_class.md") should include(
        "- **Mixed into:** [SomeClass](some_class.md)\n",
      )
      pages("classes/some_other_class.md") should include("- **Mixin:** yes")
    }

    "show each range of an any_of" in {
      val page = files(ModelCatalogue.unionRange.model)("classes/union.md")
      page should include("[integer](../types/integer.md) or [string](../types/string.md)")
    }

    "show each range of an exactly_one_of or all_of" in {
      val sv = schemaOf(
        """classes:
          |  Cat: {}
          |  Dog: {}
          |  Owner:
          |    slots: [pet, buddy]
          |slots:
          |  pet:
          |    exactly_one_of:
          |      - range: Cat
          |      - range: Dog
          |  buddy:
          |    all_of:
          |      - range: Cat
          |      - range: Dog
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("slots/pet.md") should include(
        "- **Range:** exactly one of [Cat](../classes/cat.md), [Dog](../classes/dog.md)\n",
      )
      pages("slots/buddy.md") should include(
        "- **Range:** all of [Cat](../classes/cat.md), [Dog](../classes/dog.md)\n",
      )
      pages("classes/owner.md") should include(
        "- **[pet](../slots/pet.md)** · exactly one of [Cat](cat.md), [Dog](dog.md)\n",
      )
      pages("classes/dog.md") should include("| [Owner](owner.md) | [pet](../slots/pet.md) |")
      pages("classes/dog.md") should include("| [Owner](owner.md) | [buddy](../slots/buddy.md) |")
    }

    "list the unique keys of a class" in {
      val sv = schemaOf(
        """classes:
          |  Person:
          |    slots: [email]
          |    attributes:
          |      name:
          |    unique_keys:
          |      contact:
          |        unique_key_slots: [name, email]
          |        description: No two people share a name and an email.
          |        consider_nulls_inequal: true
          |slots:
          |  email:
          |""".stripMargin,
      )
      files(sv)("classes/person.md") should include(
        """## Unique keys
          |
          || Name | Slots | Description |
          || --- | --- | --- |
          || contact | name, [email](../slots/email.md) | No two people share a name and an email. Missing values never match. |
          |""".stripMargin,
      )
    }

    "say that a class has rules, which the page doesn't show" in {
      val sv = schemaOf(
        """classes:
          |  Person:
          |    attributes:
          |      age:
          |    rules:
          |      - preconditions:
          |          slot_conditions:
          |            age:
          |              equals_string: "0"
          |        postconditions:
          |          slot_conditions:
          |            age:
          |              required: true
          |""".stripMargin,
      )
      files(sv)("classes/person.md") should include(
        "- **Rules:** 1, not shown here. See the schema.\n",
      )
    }

    "link the license when it is a web address" in {
      def index(license: String): String =
        files(schemaOf(s"license: $license\nclasses:\n  A: {}"))("index.md")
      index("https://creativecommons.org/licenses/by/4.0/") should include(
        "- **License:** [https://creativecommons.org/licenses/by/4.0/]" +
          "(https://creativecommons.org/licenses/by/4.0/)\n",
      )
      index("CC-BY-4.0") should include("- **License:** CC-BY-4.0\n")
    }

    "show URIs and mappings without links, but link see_also" in {
      val page = files(
        schemaOf(
          """prefixes:
            |  schema: https://schema.org/
            |classes:
            |  Person:
            |    class_uri: schema:Person
            |    exact_mappings: [https://old-vocab.example/Person]
            |    see_also: [https://example.org/person.html]
            |""".stripMargin,
        ),
      )("classes/person.md")
      page should include("- **URI:** `schema:Person` (`https://schema.org/Person`)\n")
      page should include("- **Exact mappings:** `https://old-vocab.example/Person`\n")
      page should include(
        "- **See also:** [`https://example.org/person.html`](https://example.org/person.html)\n",
      )
    }

    "show cardinalities" in {
      val page = files(ModelCatalogue.cardinality.model).collectFirst {
        case (path, page) if path.startsWith("classes/") => page
      }.get
      val string = "[string](../types/string.md)"
      page should include(s"- **[one](../slots/one.md)** · $string · *required*\n")
      page should include(s"- **[at_most_one](../slots/at_most_one.md)** · $string\n")
      page should include(
        s"- **[at_least_one](../slots/at_least_one.md)** · list of $string · *required*\n",
      )
      page should include(s"- **[zero_or_more](../slots/zero_or_more.md)** · list of $string\n")
      val table = files(
        ModelCatalogue.cardinality.model,
        DocsGeneratorOptions(slotLayout = DocsSlotLayout.Table),
      )
      Seq("| 1 |", "| 0..1 |", "| 1..* |", "| 0..* |").foreach(
        table("classes/cardinal.md") should include(_),
      )
    }

    "show explicit cardinalities" in {
      val page = files(ModelCatalogue.cardinalityExplicit.model)("classes/cardinal.md")
      page should include(
        "- **[exactly_two](../slots/exactly_two.md)** · list of [string](../types/string.md) · 2 values\n",
      )
      page should include(
        "- **[one_to_three](../slots/one_to_three.md)** · list of [string](../types/string.md) · 1..3 values\n",
      )
    }

    "show the constraints of a slot" in {
      val sv = schemaOf(
        """classes:
          |  Person:
          |    slots: [code, friends]
          |slots:
          |  code:
          |    equals_string: X|Y
          |    minimum_length: 2
          |    maximum_length: 8
          |    recommended: true
          |  friends:
          |    range: Person
          |    multivalued: true
          |    inlined_as_list: true
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("slots/code.md") should include(
        """- **Recommended:** yes
          |- **Equals:** `X|Y`
          |- **Minimum length:** 2
          |- **Maximum length:** 8
          |""".stripMargin,
      )
      pages("slots/friends.md") should include("- **Inlined:** yes, as a list\n")
    }

    "show the values that a slot and a type allow" in {
      val sv = schemaOf(
        """  status:
          |    typeof: string
          |    equals_string_in: [active, inactive]
          |classes:
          |  Person:
          |    slots: [color, state]
          |slots:
          |  color:
          |    equals_string_in: [red, "a|b"]
          |  state:
          |    range: status
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("slots/color.md") should include("- **Equals one of:** `red`, `a|b`\n")
      pages("types/status.md") should include("- **Equals one of:** `active`, `inactive`\n")
    }

    "show the parent and the constraints of a type" in {
      val page = files(ModelCatalogue.typeDerivation.model)("types/code.md")
      page should include("- **Parent:** [string](string.md)\n")
      page should include("- **Pattern:** `^[A-Z]{3}$`\n")
    }

    "document only the classes reachable from the tree root in tree root mode" in {
      val sv = schemaOf(
        """classes:
          |  Root:
          |    tree_root: true
          |    attributes:
          |      child:
          |        range: Child
          |  Child:
          |  Unused:
          |""".stripMargin,
      )
      files(sv, DocsGeneratorOptions(pruningMode = PruningMode.TreeRoot)).keySet
        .filter(_.startsWith("classes/")) shouldBe Set("classes/root.md", "classes/child.md")
      files(sv, DocsGeneratorOptions(pruningMode = PruningMode.Skip)).keySet should contain(
        "classes/unused.md",
      )
    }

    "give elements whose names differ only in case their own files" in {
      val sv = schemaOf(
        """classes:
          |  Person:
          |  person:
          |""".stripMargin,
      )
      val pages = files(sv)
      pages.keySet should contain allOf ("classes/person.md", "classes/person_2.md")
      pages("index.md") should include("[person](classes/person_2.md)")
      pages("classes/person_2.md") should include("- **Canonical name:** `Person`\n")
    }

    "show the other names of an element" in {
      val sv = schemaOf(
        """classes:
          |  natural person:
          |    title: Natural person
          |    aliases: [human, individual]
          |    slots: [birth date]
          |    attributes:
          |      type:
          |slots:
          |  birth date:
          |    alias: birthDate
          |enums:
          |  Gender:
          |    permissible_values:
          |      female:
          |        alias: F
          |        title: Female
          |        description: A woman or a girl.
          |""".stripMargin,
      )
      val pages = files(sv, DocsGeneratorOptions(pruningMode = PruningMode.Skip))
      pages("classes/natural_person.md") should include(
        """# Class: natural person
          |
          |- **Title:** Natural person
          |- **Canonical name:** `NaturalPerson`
          |- **Other names:** human, individual
          |- **Names in code:** `NaturalPerson` (Scala, TypeScript, Python, Java, Kotlin, Rust, GraphQL)
          |- **URI:**""".stripMargin,
      )
      pages("classes/natural_person.md") should include(
        "- **[birth date](../slots/birth_date.md)** (`birthDate` in data) · ",
      )
      pages("classes/natural_person.md") should include("- **type** · ")
      pages("slots/birth_date.md") should include(
        """# Slot: birth date
          |
          |- **Canonical name:** `birth_date`
          |- **Name in data:** `birthDate`
          |- **Names in code:** `birthDate` (Scala, TypeScript, Python, Java, Kotlin), `birth_date` (Rust, GraphQL)
          |""".stripMargin,
      )
      pages("enums/gender.md") should include(
        "| `female` (`F` in data) |  | **Female**: A woman or a girl. |\n",
      )
      // All the names are the same, so there is nothing more to show.
      pages("enums/gender.md") should include("# Enum: Gender\n\n- **URI:**")
    }

    "know every name of a Python module that a field can't take" in {
      ModelCatalogue.all.foreach { entry =>
        val possible = DocsGenerator.possiblePythonNames(entry.model)
        Seq(PruningMode.TreeRoot, PruningMode.Schema, PruningMode.Skip).foreach { mode =>
          withClue(s"${entry.name}, $mode: ") {
            PydanticGenerator(using entry.model)
              .moduleNames(PydanticGeneratorOptions(pruningMode = mode))
              .diff(possible) shouldBe empty
          }
        }
      }
    }

    "keep the Python name of a field that has the name of a pruned class" in {
      val sv = schemaOf(
        """classes:
          |  Container:
          |    tree_root: true
          |    slots: [Unused]
          |  Unused: {}
          |slots:
          |  Unused: {}
          |""".stripMargin,
      )
      val page =
        files(sv, DocsGeneratorOptions(pruningMode = PruningMode.TreeRoot))("slots/unused.md")
      page should include("- **Names in code:** ")
      page should not include "Unused_"
      val pruned =
        files(sv, DocsGeneratorOptions(pruningMode = PruningMode.Skip))("slots/unused.md")
      pruned should include("`Unused_` (Python)")
    }

    "show only the names that the code generators give" in {
      val sv = schemaOf(
        """classes:
          |  Container:
          |    tree_root: true
          |    extensions:
          |      tree_root_as: list
          |    slots: [TestDocument]
          |slots:
          |  TestDocument:
          |    range: status_kind
          |enums:
          |  status_kind: {}
          |""".stripMargin,
      )
      val pages = files(sv)
      // The Python generator names the document type of the schema `TestDocument`, so it renames
      // the field
      pages("slots/test_document.md") should include(
        "- **Names in code:** `testDocument` (Scala, Java, Kotlin), `TestDocument` " +
          "(TypeScript, Rust), `TestDocument_` (Python), `test_document` (GraphQL)\n",
      )
      PydanticGenerator(using sv).serialize() should include("    TestDocument_: ")
      // An enum without values is a string in Scala, Python, Java, Kotlin and Rust, so only TypeScript and
      // GraphQL have a type with its name
      pages("enums/status_kind.md") should include(
        "- **Names in code:** `StatusKind` (TypeScript, GraphQL)\n",
      )
    }

    "escape names and keep descriptions on one line in tables" in {
      val sv = schemaOf(
        """classes:
          |  Root:
          |    description: |-
          |      Holds *things* | stuff.
          |      More on the next line.
          |
          |      A second paragraph.
          |    attributes:
          |      _private_:
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("index.md") should include(
        "| [Root](classes/root.md) | Holds *things* \\| stuff. More on the next line. |\n",
      )
      // The page itself keeps the whole description.
      pages("classes/root.md") should include(
        "Holds *things* | stuff.\nMore on the next line.\n\nA second paragraph.\n",
      )
      pages("classes/root.md") should include("- **\\_private\\_** · ")
    }

    "link the URIs of documented elements in descriptions and see_also to their pages" in {
      val sv = schemaOf(
        """classes:
          |  Person:
          |    description: >-
          |      A [person](https://neverblink.eu/test/Person) with a
          |      [name](<https://neverblink.eu/test/name>), unlike an
          |      [animal](https://neverblink.eu/test/Animal).
          |    see_also:
          |      - https://neverblink.eu/test/name
          |      - https://example.org/person.html
          |    slots: [name]
          |slots:
          |  name:
          |    description: The [person](https://neverblink.eu/test/Person)'s name.
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("classes/person.md") should include(
        "A [person](person.md) with a [name](../slots/name.md), unlike an " +
          "[animal](https://neverblink.eu/test/Animal).",
      )
      pages("classes/person.md") should include(
        "- **See also:** [`https://neverblink.eu/test/name`](../slots/name.md), " +
          "[`https://example.org/person.html`](https://example.org/person.html)\n",
      )
      // In lists and tables, and from the index
      pages("classes/person.md") should include("    The [person](person.md)'s name.\n")
      pages("index.md") should include(
        "| [name](slots/name.md) | The [person](classes/person.md)'s name. |",
      )
      DocsGenerator(using sv).serialize() should include("A [person](#class-person) with a")
    }

    "show where data can have a slot, in user terms when a subclass names the classes" in {
      val sv = schemaOf(
        """classes:
          |  Library:
          |    title: The library
          |    tree_root: true
          |    slots: [title]
          |    attributes:
          |      books:
          |        range: Book
          |        multivalued: true
          |        inlined_as_list: true
          |  Book:
          |    slots: [title]
          |  Shelf:
          |    slots: [title]
          |    attributes:
          |      items:
          |        range: Book
          |        multivalued: true
          |        inlined_as_list: true
          |slots:
          |  title: {}
          |""".stripMargin,
      )
      val page = files(sv)("slots/title.md")
      page should include("## Where you can use it\n\n")
      // Named like every other link to a class page, not by its title
      page should include("- In [Library](../classes/library.md), at the top level\n")
      page should include(
        """- In [Book](../classes/book.md), under:
          |    - `books` of [Library](../classes/library.md)
          |    - `items` of [Shelf](../classes/shelf.md)
          |""".stripMargin,
      )
      // Data has a shelf nowhere, so it is only named
      page should include("- Also in [Shelf](../classes/shelf.md)\n")

      val labelled = new DocsGenerator(using sv) {
        override protected def classLabel(cv: ClassView): Option[String] =
          if (cv.name == "Book") Some("a book") else None
      }
      labelled.generateFiles().map(_.toTuple).toMap.apply("slots/title.md") should include(
        "- In [a book](../classes/book.md), under:\n",
      )
    }

    "give each subset a page that lists its elements, and link to it" in {
      val sv = schemaOf(
        """subsets:
          |  core:
          |    description: The core elements.
          |classes:
          |  Person:
          |    description: One of the [core](https://neverblink.eu/test/core) classes.
          |    in_subset: [core]
          |""".stripMargin,
      )
      val pages = files(sv)
      pages("index.md") should include(
        "## Subsets\n\n| Subset | Description |\n| --- | --- |\n" +
          "| [core](subsets/core.md) | The core elements. |\n",
      )
      pages("classes/person.md") should include("- **Subsets:** [core](../subsets/core.md)\n")
      pages("classes/person.md") should include("One of the [core](../subsets/core.md) classes.")
      pages("subsets/core.md") should include(
        """# Subset: core
          |
          |The core elements.
          |
          |- **Members:** 1
          |
          |## Classes
          |
          || Class | Description |
          || --- | --- |
          || [Person](../classes/person.md) | One of the [core](core.md) classes. |
          |""".stripMargin,
      )
    }

    "put the title of each page in its front matter, with page_title front_matter" in {
      val sv = schemaOf("title: The \"test\" \\ schema\nclasses:\n  Person: {}")
      val pages = files(sv, DocsGeneratorOptions(pageTitle = DocsPageTitle.FrontMatter))
      pages("index.md") should startWith(
        "---\ntitle: \"The \\\"test\\\" \\\\ schema\"\n---\n\n<!-- Generated by ohi LinkML",
      )
      pages("classes/person.md") should startWith("---\ntitle: \"Class: Person\"\n---\n\n<!--")
      pages("classes/person.md") should not include "# Class: Person"
      // One document keeps its headings
      DocsGenerator(using sv).serialize(
        DocsGeneratorOptions(singleFile = true, pageTitle = DocsPageTitle.FrontMatter),
      ) should include("# Class: Person")
    }

    "link the name of an element in the default prefix to its page, even when it has a URI" in {
      val sv = schemaOf(
        """classes:
          |  Person:
          |    class_uri: https://schema.org/Person
          |    description: See [Person](https://schema.org/Person) and [also](https://neverblink.eu/test/Person).
          |""".stripMargin,
      )
      files(sv)("classes/person.md") should include(
        "See [Person](person.md) and [also](person.md).",
      )
    }

    "show the metamodel version of the schema on the index" in {
      val sv = schemaOf("metamodel_version: 1.7.0")
      files(sv)("index.md") should include("- **Metamodel version:** 1.7.0\n")
    }

    "show deprecation notices" in {
      val sv = schemaOf(
        """classes:
          |  Old:
          |    deprecated: Use New instead.
          |""".stripMargin,
      )
      files(sv)("classes/old.md") should include("> **Deprecated:** Use New instead.\n")
    }

    "write descriptions in the requested language" in {
      val sv = schemaOf(
        """classes:
          |  Thing:
          |    description:
          |      en: A thing.
          |      de: Ein Ding.
          |""".stripMargin,
      )
      files(sv, DocsGeneratorOptions(metadataLanguage = "de"))("classes/thing.md") should include(
        "Ein Ding.",
      )
      files(sv)("classes/thing.md") should include("A thing.")
    }
  }

  "DocsGenerator.serialize" should {
    "write all pages as sections of one document, linked with anchors" in {
      given SchemaView = ModelCatalogue.inheritance.model
      val result = DocsGenerator().serialize()
      result should startWith("<!-- Generated by ohi LinkML from ")
      result should include("# inheritance\n")
      result should include("- **Tree root:** [ChildClass](#class-child_class)\n")
      result should include(
        """<a id="class-child_class"></a>
          |
          |## Class: ChildClass
          |""".stripMargin,
      )
      result should include("### Slots\n")
      result should include("- **Parent:** [BaseClass](#class-base_class)\n")
      result should include("[some_other_slot](#slot-some_other_slot)")
      // Only the first line is the header: the sections do not repeat it.
      "Generated by ohi LinkML".r.findAllMatchIn(result).size shouldBe 1
    }

    "show a URI that would be read back as a CURIE as it is, rather than fail" in {
      // A schema built in code can have the URI `ex:Person` while it declares the prefix `ex`
      given SchemaView = SchemaView.single(
        SchemaDefinition(
          id = Uri("https://example.org/test"),
          name = "test",
          prefixes = VectorMap("ex" -> Prefix("ex", Uri("https://example.org/"))),
          classes = Map("Person" -> ClassDefinition("Person", classUri = Some(Uri("ex:Person")))),
        ),
      )
      DocsGenerator().serialize() should include("`ex:Person`")
    }
  }

  "DocsGenerator.generateFiles with singleFile" should {
    "give one document, as serialize does" in {
      given SchemaView = ModelCatalogue.inheritance.model
      val options = DocsGeneratorOptions(singleFile = true)
      DocsGenerator().generateFiles(options) shouldBe Seq(
        ("docs.md", DocsGenerator().serialize(options)),
      )
    }
  }

  "DocsGenerator.generateFiles with linkStyle" should {
    val folders = DocsGeneratorOptions(linkStyle = DocsLinkStyle.Folder)

    "link to folders, with every page a folder below the one of its kind" in {
      val sv = schemaOf(
        """classes:
          |  Thing: {}
          |  Person:
          |    is_a: Thing
          |    slots: [name]
          |slots:
          |  name: {}
          |""".stripMargin,
      )
      val pages = files(sv, folders)
      pages("index.md") should include("| [Person](classes/person/) |")
      pages("classes/person.md") should include("- **Parent:** [Thing](../thing/)")
      pages("classes/person.md") should include(
        "- **[name](../../slots/name/)** · [string](../../types/string/)",
      )
    }

    "give links to the pages that are there, with either style" in {
      for (entry <- ModelCatalogue.all; style <- Seq(DocsLinkStyle.File, DocsLinkStyle.Folder)) {
        withClue(s"${entry.name}, $style: ") {
          val pages = files(entry.model, DocsGeneratorOptions(linkStyle = style))
          pages.foreach { (path, content) =>
            // Where a link is relative to: the page's folder, or with folders the page itself
            val from =
              if style == DocsLinkStyle.Folder && path != "index.md" then path.stripSuffix(".md")
              else path.split('/').init.mkString("/")
            // Without a folder, `file:////` would resolve to `//...` on Scala Native
            val base = if from.isEmpty then "file:///" else s"file:///$from/"
            """\]\(([^)#:]+)\)""".r.findAllMatchIn(content).map(_.group(1)).foreach { link =>
              val target = java.net.URI(base).resolve(link).getPath.drop(1)
              val file =
                if style == DocsLinkStyle.Folder then target.stripSuffix("/") + ".md" else target
              withClue(s"$path links to $link: ")(pages.keySet should contain(file))
            }
          }
        }
      }
    }
  }

  "DocsGenerator.groupedNumber" should {
    "put a comma between each group of three digits" in {
      Seq(0, 7, 999, 1000, 25015, 1234567, -1000).map(DocsGenerator.groupedNumber) shouldBe
        Seq("0", "7", "999", "1,000", "25,015", "1,234,567", "-1,000")
    }
  }
}
