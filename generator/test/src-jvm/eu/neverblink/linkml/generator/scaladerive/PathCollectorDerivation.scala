package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*

/** Writes collectors of the references in a value of a metamodel class, at any depth, with the JSON
  * pointer to each. The tests compare them with a `PathCollector` macro.
  *
  * @param roots
  *   (name of the instance, metamodel class)
  */
final case class PathCollectorDerivation(
    roots: Seq[(String, String)],
    pkg: String = "eu.neverblink.linkml.nav",
    objectName: String = "MetaPathCollectors",
) extends MetaWalkDerivation(pkg, objectName) {

  protected def doc: String =
    "Collectors of the references in metamodel values, at any depth, with their paths."

  protected def imports: Seq[String] =
    Seq("eu.neverblink.linkml.runtime.*", "scala.collection.mutable")

  private val kinds = Map(
    "ClassDefinition" -> "class",
    "TypeDefinition" -> "type",
    "SlotDefinition" -> "slot",
    "EnumDefinition" -> "enum",
    "SubsetDefinition" -> "subset",
    "FunctionDefinition" -> "function",
    "Element" -> "element",
    "Definition" -> "element",
  )

  protected def rules(model: ScalaModel): WalkRules = new WalkRules {
    def prefix = "p"
    def params = Seq("path" -> "String", "out" -> "mutable.Growable[Hit]")
    def result = WalkResult.Effect
    def tracksSteps = true
    override def fields(c: ClassDef): Seq[Field] = c.fields.filterNot(isDerivedField)
    def leaf(v: ValueType, x: String, env: Env): Option[String] = v match {
      case ValueType.Ref(target) =>
        kinds.get(target).map { kind =>
          s"${env("out")}.addOne(Hit(${ScalaGenerator.scalaStringLiteral(kind)}, $x.value, ${env("path")}))"
        }
      case _ => None
    }
    override def enterStep(step: Step, env: Env): Env = {
      val path = env("path")
      env.updated(
        "path",
        step match {
          case Step.Field(key) => s"$path + ${ScalaGenerator.scalaStringLiteral("/" + key)}"
          case Step.Index(i) => s"""$path + "/" + $i"""
          case Step.Key(k) => s"""$path + "/" + PathCollector.escape($k)"""
        },
      )
    }
  }

  protected def instances(model: ScalaModel, walk: Walk): String =
    roots.map { (name, className) =>
      val c = classNamed(model, className)
      val body = walk.root(c).fold("()")(m => s"$m(t, path, out)")
      s"""  val $name: PathCollector[$className] = new PathCollector[$className] {
         |    def collect(t: $className, path: String, out: mutable.Growable[Hit]): Unit =
         |      $body
         |  }
         |""".stripMargin
    }.mkString("\n")
}
