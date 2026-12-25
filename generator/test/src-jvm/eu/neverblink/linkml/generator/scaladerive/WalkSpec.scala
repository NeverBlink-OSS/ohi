package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.{ClassDef, ValueType}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.net.URLClassLoader

/** Checks which methods [[Walk]] writes for a small model, and runs the methods for two sets of
  * rules. `MetaWalksSpec` runs generated walks over the metamodel.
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

  private val view = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
  private val options = ScalaGeneratorOptions(`package` = "test")
  private val model: ScalaModel = ScalaGenerator(using view).model(options)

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

  /** Rules that return a list with the labels of the trees, and `node` for each node. */
  private object Labels extends WalkRules {
    def prefix = "l"
    def params = Seq("max" -> "Int")
    def result = WalkResult.Combined(
      "List[String]",
      "Nil",
      r => s"$r.isEmpty",
      (a, b) => s"$a ++ $b",
      (r, step) =>
        step match {
          case Step.Field(key) => s"$r.map(\"$key/\" + _)"
          case Step.Index(i) => s"$r.map($i.toString + \"/\" + _)"
          case Step.Key(k) => s"$r.map($k + \"/\" + _)"
        },
    )
    def tracksSteps = true
    def leaf(v: ValueType, x: String, env: Env): Option[String] = v match {
      case ValueType.Scalar(ScalaModel.Builtin.Str, _) => Some(s"List($x)")
      case _ => None
    }
    override def visit(c: ClassDef, x: String, env: Env): Option[String] =
      Option.when(c.linkmlName == "Node")("List(\"node\")")
    override def condition(c: ClassDef, f: ScalaModel.Field, env: Env): Option[String] =
      Option.when(f.key == "branches")(s"x.branches.size <= ${env("max")}")
  }

  /** Rules whose code for a label is an `if` without an `else`. */
  private object ShortLabels extends WalkRules {
    def prefix = "s"
    def params = Seq("out" -> "StringBuilder")
    def result = WalkResult.Effect
    def tracksSteps = false
    def leaf(v: ValueType, x: String, env: Env): Option[String] = v match {
      case ValueType.Scalar(ScalaModel.Builtin.Str, _) =>
        Some(s"if ($x.length < 3) ${env("out")}.append($x)")
      case _ => None
    }
    override def whenNone(c: ClassDef, f: ScalaModel.Field, env: Env): Option[String] =
      Option.when(f.key == "label")(s"${env("out")}.append(\"none\")")
  }

  private lazy val compiled: Class[?] = {
    val labels = Walk(model, Labels)
    val shortLabels = Walk(model, ShortLabels)
    val nodeLabels = labels.root(classDef("Node")).get
    val treeLabels = shortLabels.root(classDef("Tree")).get
    val check =
      s"""package test
         |
         |object Check {
         |  private def tree(name: String, children: Tree*) =
         |    Tree(label = Some(name), children = children)
         |
         |  def list(max: Int): String = {
         |    val next = Node(branches = Seq(tree("c")))
         |    val node = Node(branches = Seq(tree("a", tree("b")), tree("d")), next = Some(next))
         |    $nodeLabels(node, max).mkString("|")
         |  }
         |
         |  def short(): String = {
         |    val out = new StringBuilder
         |    $treeLabels(tree("long label", tree("ab"), Tree()), out)
         |    out.toString
         |  }
         |
         |${labels.methods()}
         |${shortLabels.methods()}}
         |""".stripMargin
    given SchemaView = view
    val classes = ScalaGenerator().generate(options).toSeq
    val result = ScalaBatchCompiler.compile(Seq("test" -> (classes :+ ("Check.scala" -> check))))
    result.errors.get("test").foreach(e => fail(s"compiler output:\n$e"))
    URLClassLoader(Array(result.classes.toNIO.toUri.toURL), getClass.getClassLoader)
      .loadClass("test.Check")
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

    "keep the code for the object itself when every other field is skipped" in {
      val walk = Walk(model, Labels)
      walk.root(classDef("Node"), Set("next", "branches")) should not be empty
      walk.methods() should include("List(\"node\")")
    }

    "combine results in the order of the fields, with the steps to each" in {
      val list = compiled.getMethod("list", classOf[Int])
      list.invoke(null, 2) shouldBe
        "node|branches/0/children/0/label/b|branches/0/label/a|branches/1/label/d|" +
        "next/node|next/branches/0/label/c"
    }

    "leave out a field whose condition is false" in {
      compiled.getMethod("list", classOf[Int]).invoke(null, 1) shouldBe
        "node|next/node|next/branches/0/label/c"
    }

    "run the code for a missing value only when there is none" in {
      compiled.getMethod("short").invoke(null) shouldBe "abnone"
    }
  }
}
