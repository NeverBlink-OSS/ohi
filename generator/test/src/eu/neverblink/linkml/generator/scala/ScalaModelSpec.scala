package eu.neverblink.linkml.generator.scala

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks that [[ScalaGenerator.model]] describes the classes that [[ScalaGenerator.generate]]
  * generates. `model` itself fails if the type of a field in the model differs from the printed
  * type.
  */
class ScalaModelSpec extends AnyWordSpec, Matchers {
  private val options = ScalaGeneratorOptions(`package` = "test")

  private def check(sv: SchemaView): Unit = {
    given SchemaView = sv
    val generator = ScalaGenerator()
    val model = generator.model(options)
    val files = generator.generate(options).toSeq
    val sources = files.map(_._2).mkString("\n")
    model.classes.map(_.linkmlName) should contain theSameElementsAs
      sv.classes.values.filterNot(_.isAny).map(_.name)
    model.classes.flatMap(_.implName).foreach { impl =>
      withClue(s"case class $impl: ") {
        sources should include(s"case class $impl(")
      }
    }
    model.enums.foreach { e =>
      e.cases.foreach { (name, _) =>
        withClue(s"enum ${e.name}: ") {
          sources should include(s"case object $name extends ${e.name}")
        }
      }
    }
    model.document.foreach { d =>
      files.map(_._1) should contain(d.name.concat(".scala"))
    }
  }

  private val schema =
    """id: https://example.org/model
      |name: model
      |prefixes:
      |  linkml: https://w3id.org/linkml/
      |  ex: https://example.org/model/
      |default_prefix: ex
      |imports:
      |  - linkml:types
      |default_range: string
      |classes:
      |  Container:
      |    tree_root: true
      |    attributes:
      |      shapes:
      |        range: Shape
      |        multivalued: true
      |        inlined_as_list: true
      |      labels:
      |        range: Label
      |        multivalued: true
      |        inlined: true
      |      people:
      |        range: Person
      |        multivalued: true
      |        inlined_as_list: true
      |  Shape:
      |    abstract: true
      |    attributes:
      |      kind:
      |        designates_type: true
      |  Circle:
      |    is_a: Shape
      |  Square:
      |    is_a: Shape
      |  Label:
      |    attributes:
      |      key:
      |        identifier: true
      |      text:
      |  Person:
      |    attributes:
      |      first:
      |      full:
      |        equals_expression: '{first}'
      |""".stripMargin

  "ScalaGenerator.model" should {
    "describe the classes of the metamodel" in {
      check(SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta")))
    }

    ModelCatalogue.all.foreach { entry =>
      s"describe the classes of ${entry.path}" in check(entry.model)
    }

    "describe type designators, dict roles and inferred slots" in {
      given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
      val model = ScalaGenerator().model(options)
      val shape = model.classByName("Shape")
      shape.designator.map(_.key) shouldBe Some("kind")
      shape.designator.toSeq.flatMap(_.members.map(_._2)) should contain theSameElementsAs
        Seq(Seq("Circle"), Seq("Square"))

      val label = model.classByName("Label")
      label.fields.map(f => f.key -> f.role) shouldBe
        Seq("key" -> ScalaModel.Role.Id, "text" -> ScalaModel.Role.Value)

      val inferred = model.classByName("Person").inferred
      inferred.map(_.slotName) shouldBe Seq("full")
      inferred.head.optional shouldBe true
      inferred.head.expression should include("x.first")
    }
  }

  "ScalaGenerator.generate" should {
    "leave out infer() when inferMethods is off" in {
      given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
      val sources = ScalaGenerator().generate(options, inferMethods = false).map(_._2)
      sources.exists(_.contains("def infer()")) shouldBe false
      ScalaGenerator().generate(options).exists(_._2.contains("def infer()")) shouldBe true
    }
  }
}
