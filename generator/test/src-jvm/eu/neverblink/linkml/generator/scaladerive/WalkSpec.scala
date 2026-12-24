package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.{ClassDef, ValueType}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks which methods [[Walk]] writes for a small model, with rules that act only on references.
  * The generated code isn't compiled here; `MetaWalksSpec` runs generated walks over the metamodel.
  */
class WalkSpec extends AnyWordSpec, Matchers {

  private val schema =
    """id: https://example.org/walk
      |name: walk
      |prefixes:
      |  linkml: https://w3id.org/linkml/
      |  ex: https://example.org/walk/
      |default_prefix: ex
      |imports:
      |  - linkml:types
      |default_range: string
      |classes:
      |  Target:
      |    attributes:
      |      id:
      |        identifier: true
      |  Tree:
      |    attributes:
      |      label:
      |      children:
      |        range: Tree
      |        multivalued: true
      |        inlined_as_list: true
      |  Node:
      |    attributes:
      |      target:
      |        range: Target
      |      next:
      |        range: Node
      |        inlined: true
      |      branches:
      |        range: Tree
      |        multivalued: true
      |        inlined_as_list: true
      |""".stripMargin

  private val model: ScalaModel = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
    ScalaGenerator().model(ScalaGeneratorOptions(`package` = "test"))
  }

  /** Rules that append the name in each reference to a `StringBuilder`. */
  private object References extends WalkRules {
    def prefix = "w"
    def params = Seq("out" -> "StringBuilder")
    def result = WalkResult.Effect
    def tracksSteps = false
    def leaf(v: ValueType, x: String, env: Env): Option[String] = v match {
      case ValueType.Ref(_) => Some(s"${env("out")}.append($x.value)")
      case _ => None
    }
  }

  private def classDef(linkmlName: String): ClassDef =
    model.classes.find(_.linkmlName == linkmlName).getOrElse(fail(s"No class $linkmlName"))

  "Walk" should {
    "leave out a recursive class without references" in {
      Walk(model, References).root(classDef("Tree")) shouldBe None
    }

    "walk a recursive class with references and leave out its fields without them" in {
      val walk = Walk(model, References)
      val root = walk.root(classDef("Node"))
      root should not be empty
      val code = walk.methods()
      code should include(s"def ${root.get}(")
      code should include("x.target")
      code should include("x.next")
      code should not include "x.branches"
      code should not include "Tree"
    }

    "write no method when every field with references is skipped" in {
      Walk(model, References).root(classDef("Node"), Set("target", "next")) shouldBe None
    }

    "refuse to skip a field that the class doesn't have" in {
      an[IllegalArgumentException] should be thrownBy
        Walk(model, References).root(classDef("Node"), Set("nope"))
    }
  }
}
