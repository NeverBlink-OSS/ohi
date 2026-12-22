package eu.neverblink.linkml.generator.okf

import eu.neverblink.linkml.generator.options.{OkfGeneratorOptions, OkfInheritedSlots}
import eu.neverblink.linkml.schemaview.buildinfo.BuildConstants
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class OkfGeneratorSpec extends AnyWordSpec, Matchers {

  private val schema =
    """id: https://neverblink.eu/test/
      |name: test
      |title: Test schema
      |description: |-
      |  A schema
      |  for tests.
      |
      |  More about it.
      |license: CC-BY-4.0
      |last_updated_on: "2026-12-01"
      |prefixes:
      |  ex: https://neverblink.eu/test/
      |  schema: http://schema.org/
      |  qudt: http://qudt.org/vocab/unit/
      |default_prefix: ex
      |default_range: string
      |types:
      |  string:
      |    base: str
      |  integer:
      |    base: int
      |  Code:
      |    typeof: string
      |    pattern: "^[A-Z]{3}$"
      |subsets:
      |  core: {}
      |classes:
      |  Person:
      |    class_uri: schema:Person
      |    description: A person.
      |    in_subset: [core]
      |    keywords: [people]
      |    rules:
      |      - preconditions:
      |          slot_conditions:
      |            age:
      |              minimum_value: 18
      |    attributes:
      |      id:
      |        identifier: true
      |      code:
      |        range: Code
      |      age:
      |        description: Age in years.
      |        range: integer
      |        minimum_value: 0
      |        slot_uri: schema:age
      |        unit:
      |          ucum_code: a
      |        exact_mappings: [qudt:YR]
      |        see_also: [https://example.org/age]
      |        aliases: [years]
      |        examples:
      |          - value: "32"
      |            description: An adult.
      |      nickname:
      |        deprecated: Use name.
      |      status:
      |        range: Status
      |  OldPerson:
      |    deprecated: Use Person.
      |    deprecated_element_has_exact_replacement: ex:Person
      |enums:
      |  Status:
      |    description: Whether a person is active.
      |    permissible_values:
      |      active: {}
      |""".stripMargin

  /** Agent inherits `label` from a mixin, and Robot changes `role` with `slot_usage`. */
  private val hierarchy =
    """id: https://neverblink.eu/test/
      |name: test
      |prefixes:
      |  ex: https://neverblink.eu/test/
      |default_prefix: ex
      |default_range: string
      |types:
      |  string:
      |    base: str
      |classes:
      |  Named:
      |    mixin: true
      |    attributes:
      |      label: {}
      |  Agent:
      |    mixins: [Named]
      |    attributes:
      |      knows:
      |        range: Agent
      |        multivalued: true
      |      role:
      |        range: Status
      |  Robot:
      |    is_a: Agent
      |    slot_usage:
      |      role:
      |        description: What the robot does.
      |  Android:
      |    is_a: Robot
      |enums:
      |  Status:
      |    permissible_values:
      |      active: {}
      |  RobotStatus:
      |    inherits: [Status]
      |""".stripMargin

  private def files(
      text: String = schema,
      options: OkfGeneratorOptions = OkfGeneratorOptions(),
  ): Map[String, String] = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(text))
    OkfGenerator().generateFiles(options).map(_.toTuple).toMap
  }

  "OkfGenerator.generateFiles" should {
    "write the index and a concept for each class and enum" in {
      files().keySet shouldBe
        Set("index.md", "classes/person.md", "classes/old_person.md", "enums/status.md")
    }

    "list the concepts in the index" in {
      val index = files(options = OkfGeneratorOptions(bundleRoot = false))("index.md")
      index should startWith("# Test schema\n")
      index should include("- [Person](classes/person.md) - A person.\n")
      index should include("- [Status](enums/status.md) - Whether a person is active.\n")
    }

    "list the prefixes of the CURIEs on the pages in the index" in {
      val index = files()("index.md")
      index should include("## Prefixes")
      index should include("| `qudt` | `http://qudt.org/vocab/unit/` |\n")
      index should include("| `schema` | `http://schema.org/` |\n")
    }

    "write the front matter of a bundle root by default" in {
      files()("index.md") should startWith(
        """---
          |okf_version: "0.3"
          |title: "Test schema"
          |description: "A schema for tests."
          |license: "CC-BY-4.0"
          |---
          |
          |# Test schema""".stripMargin,
      )
    }

    "give the license as an SPDX expression where it can" in {
      import OkfGenerator.spdxLicense
      spdxLicense("https://creativecommons.org/licenses/by/4.0/") shouldBe "CC-BY-4.0"
      spdxLicense("http://creativecommons.org/licenses/by-nc-sa/3.0/legalcode") shouldBe
        "CC-BY-NC-SA-3.0"
      spdxLicense("https://creativecommons.org/publicdomain/zero/1.0/") shouldBe "CC0-1.0"
      spdxLicense("https://www.apache.org/licenses/LICENSE-2.0.txt") shouldBe "Apache-2.0"
      spdxLicense("https://opensource.org/licenses/MIT") shouldBe "MIT"
      spdxLicense("https://spdx.org/licenses/BSD-3-Clause.html") shouldBe "BSD-3-Clause"
      spdxLicense("https://example.org/license") shouldBe "https://example.org/license"
      val text = schema.replace("license: CC-BY-4.0", "license: https://example.org/license")
      files(text)("index.md") should include("license: \"https://example.org/license\"\n")
    }

    "write the front matter of a concept" in {
      files()("classes/person.md") should startWith(
        s"""---
           |type: "LinkML Class"
           |resource: "http://schema.org/Person"
           |title: "Person"
           |description: "A person."
           |tags: ["core", "people"]
           |generated: { by: "ohi-linkml/${BuildConstants.version}" }
           |sources:
           |  - resource: "https://neverblink.eu/test/"
           |    title: "Test schema"
           |    last_modified: "2026-12-01"
           |x-linkml-slots:
           |  "status": "../enums/status.md"
           |---
           |
           |# Class: Person""".stripMargin,
      )
      files()("enums/status.md") should include("type: \"LinkML Enum\"\n")
    }

    "point a deprecated concept to its replacement" in {
      val page = files()("classes/old_person.md")
      page should include("status: \"deprecated\"\n")
      page should include("superseded_by: \"person.md\"\n")
    }

    "list the URI, constraints and metadata of each slot, which has no file of its own" in {
      val page = files()("classes/person.md")
      page should include(
        """- **age** · `integer`
          |
          |    Age in years.
          |
          |    - **URI:** `schema:age`
          |    - **Other names:** years
          |    - **Minimum value:** `0`
          |    - **Unit:** `a`
          |    - **Exact mappings:** `qudt:YR`
          |    - **See also:** [`https://example.org/age`](https://example.org/age)
          |    - **Examples:** `32` (An adult.)
          |""".stripMargin,
      )
      page should include(
        "- **code** · `Code`\n\n    - **URI:** `ex:code`\n    - **Pattern:** `^[A-Z]{3}$`\n",
      )
      page should include("    - **Deprecated:** Use name.\n")
      page should include("- **status** · [Status](../enums/status.md)\n")
      page should not include "Names in code"
      page should not include "Rules"
      page should not include "<!--"
    }

    "list inherited slots by name under their class" in {
      val page = files(hierarchy)("classes/android.md")
      page should include(
        """## Slots
          |
          |- **role** · [Status](../enums/status.md) · inherited from [Agent](agent.md)
          |
          |    What the robot does.
          |""".stripMargin,
      )
      page should include(
        """### Inherited slots
          |
          |- From [Agent](agent.md): knows
          |- From [Named](named.md): label
          |""".stripMargin,
      )
    }

    "list inherited slots in full with inherited_slots: full" in {
      val options = OkfGeneratorOptions(inheritedSlots = OkfInheritedSlots.Full)
      val page = files(hierarchy, options)("classes/android.md")
      page should include("- **knows** · list of [Agent](agent.md)")
      page should include("- **label** · `string`")
      page should not include "Inherited slots"
    }

    "link a concept to its parents and to the ranges of its own slots" in {
      val all = files(hierarchy)
      all("classes/agent.md") should include(
        """x-linkml-mixins: ["named.md"]
          |x-linkml-slots:
          |  "knows": "agent.md"
          |  "role": "../enums/status.md"
          |---
          |""".stripMargin,
      )
      all("classes/robot.md") should include(
        """x-linkml-is_a: "agent.md"
          |x-linkml-slots:
          |  "role": "../enums/status.md"
          |---
          |""".stripMargin,
      )
      all("classes/android.md") should include("x-linkml-is_a: \"robot.md\"\n---\n")
      all("enums/robot_status.md") should include("x-linkml-inherits: [\"status.md\"]\n---\n")
    }

    "link only to the files it writes" in {
      ModelCatalogue.all.foreach { entry =>
        withClue(s"${entry.name}: ") {
          given SchemaView = entry.model
          val written = OkfGenerator().generateFiles()
          val paths = written.map(_.path).toSet
          written.foreach { (path, content) =>
            val dir = path.substring(0, path.lastIndexOf('/') + 1)
            // The generated links, whose file names are in lower case
            // And the paths in the front matter
            """\]\(([a-z0-9_./]+\.md)\)|"([a-z0-9_./]+\.md)"""".r.findAllMatchIn(content).foreach {
              m =>
                val link = Option(m.group(1)).getOrElse(m.group(2))
                paths should contain(java.net.URI.create(dir + link).normalize.getPath)
            }
          }
        }
      }
    }
  }
}
