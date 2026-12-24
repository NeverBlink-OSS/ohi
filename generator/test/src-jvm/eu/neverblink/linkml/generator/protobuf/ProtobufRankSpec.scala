package eu.neverblink.linkml.generator.protobuf

import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Field numbers from the ranks of slots. */
class ProtobufRankSpec extends AnyWordSpec, Matchers {

  private def model(body: String): ProtoModel = {
    given SchemaView = SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        """id: https://example.org/test/
          |name: test
          |prefixes:
          |  linkml: https://w3id.org/linkml/
          |  test: https://example.org/test/
          |default_prefix: test
          |default_range: string
          |imports:
          |  - linkml:types
          |""".stripMargin + body,
      ),
    )
    ProtobufGenerator().model()
  }

  private def numbers(m: ProtoModel, message: String): Map[String, Int] =
    m.messages.find(_.name == message).get.fields.map(f => f.key -> f.number).toMap

  "The field numbers" should {
    "be the ranks of the slots, and the others past all ranks" in {
      val m = model(
        """classes:
          |  Person:
          |    attributes:
          |      name:
          |        rank: 1
          |      age:
          |        range: integer
          |        rank: 7
          |      email: {}
          |  Pet:
          |    attributes:
          |      species:
          |        rank: 3
          |      owner: {}
          |""".stripMargin,
      )
      m.ranksIgnored shouldBe None
      numbers(m, "Person") shouldBe Map("name" -> 1, "age" -> 7, "email" -> 2)
      numbers(m, "Pet") shouldBe Map("species" -> 3, "owner" -> 4)
    }

    "take the rank of a slot_usage" in {
      val m = model(
        """slots:
          |  label:
          |    rank: 2
          |classes:
          |  Thing:
          |    slots: [label]
          |  Other:
          |    slots: [label]
          |    slot_usage:
          |      label:
          |        rank: 5
          |""".stripMargin,
      )
      numbers(m, "Thing") shouldBe Map("label" -> 2)
      numbers(m, "Other") shouldBe Map("label" -> 5)
    }

    "be in key order if two slots of a class have the same rank" in {
      val m = model(
        """classes:
          |  Person:
          |    attributes:
          |      name:
          |        rank: 1
          |      email:
          |        rank: 1
          |""".stripMargin,
      )
      m.ranksIgnored shouldBe
        Some(
          "class Person: its slots 'email' and 'name' have the same rank 1, which is their " +
            "field number",
        )
      numbers(m, "Person") shouldBe Map("email" -> 1, "name" -> 2)
    }

    "be in key order if a rank can't be a field number" in {
      for rank <- Seq(0, -1, 19000, 536870912) do
        model(
          s"""classes:
             |  Person:
             |    attributes:
             |      name:
             |        rank: $rank
             |""".stripMargin,
        ).ranksIgnored.get should startWith("class Person: its slot 'name' has rank")
    }

    "be in key order if the classes of a type designator give a slot different ranks" in {
      val m = model(
        """classes:
          |  Thing:
          |    abstract: true
          |    attributes:
          |      type:
          |        designates_type: true
          |        rank: 1
          |  A:
          |    is_a: Thing
          |    attributes:
          |      label:
          |        rank: 2
          |  B:
          |    is_a: Thing
          |    attributes:
          |      label:
          |        rank: 3
          |""".stripMargin,
      )
      m.ranksIgnored.get should include("its classes give the slot 'label' different ranks")
    }

    "be noted in the .proto file when at least one slot is numbered by key" in {
      val ranked = model(
        """classes:
          |  Person:
          |    attributes:
          |      name:
          |        rank: 1
          |""".stripMargin,
      )
      ProtobufGenerator.write(ranked, "") should not include ("numbered by key")
      val unranked = model(
        """classes:
          |  Person:
          |    attributes:
          |      name:
          |        rank: 1
          |      email: {}
          |""".stripMargin,
      )
      ProtobufGenerator.write(unranked, "") should include("numbered by key")
    }
  }
}
