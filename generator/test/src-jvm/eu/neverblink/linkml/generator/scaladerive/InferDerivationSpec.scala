package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.runtime.InferenceException
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader

/** Generates the classes of a schema without `infer()` methods, together with the `Infer` instance
  * from [[InferDerivation]], compiles them and runs the instance.
  */
class InferDerivationSpec extends AnyWordSpec, Matchers {

  private val inferSchema =
    """id: https://example.org/infer
      |name: infer
      |imports:
      |  - linkml:types
      |default_range: string
      |classes:
      |  Person:
      |    attributes:
      |      id:
      |        identifier: true
      |      first:
      |      last:
      |      full:
      |        equals_expression: '{first} {last}'
      |      pet:
      |        range: Pet
      |        inlined: true
      |      friends:
      |        range: Person
      |        multivalued: true
      |        inlined_as_list: true
      |  Pet:
      |    attributes:
      |      name:
      |      label:
      |        equals_expression: 'pet {name}'
      |""".stripMargin

  private val inferCheck =
    """package generated.infer
      |
      |import eu.neverblink.linkml.runtime.*
      |import InferInference.given
      |
      |object Check {
      |
      |  // Infers a Person, which has inferred slots of its own and holds a Pet and a list of Persons
      |  // that have theirs
      |  def nested(): String = {
      |    val friend = Person(id = "c", first = Some("C"), last = Some("D"))
      |    val p = Person(
      |      id = "a",
      |      first = Some("A"),
      |      last = Some("B"),
      |      pet = Some(Pet(name = Some("Rex"))),
      |      friends = Seq(friend),
      |    )
      |    val q = p.infer()
      |    Seq(q.full, q.pet.flatMap(_.label), q.friends.head.full, q.infer() eq q).mkString("|")
      |  }
      |
      |  def unchangedPet(): String = {
      |    val p = Person(
      |      id = "a",
      |      first = Some("A"),
      |      last = Some("B"),
      |      pet = Some(Pet(name = Some("Rex"), label = Some("pet Rex"))),
      |    )
      |    val q = p.infer()
      |    Seq(q.full, q.pet.get eq p.pet.get).mkString("|")
      |  }
      |
      |  def secondFriend(): String = {
      |    val c = Person(id = "c", first = Some("C"), last = Some("D"), full = Some("C D"))
      |    val e = Person(id = "e", first = Some("E"), last = Some("F"))
      |    val g = Person(id = "g", first = Some("G"), last = Some("H"), full = Some("G H"))
      |    val p = Person(
      |      id = "a",
      |      first = Some("A"),
      |      last = Some("B"),
      |      full = Some("A B"),
      |      friends = Seq(c, e, g),
      |    )
      |    val q = p.infer()
      |    Seq(q.friends(0) eq c, q.friends(1).full, q.friends(2) eq g).mkString("|")
      |  }
      |
      |  def contradiction(): String =
      |    Person(id = "a", first = Some("A"), last = Some("B"), full = Some("A C")).infer().toString
      |
      |  def nestedContradiction(): String =
      |    Person(
      |      id = "a",
      |      first = Some("A"),
      |      last = Some("B"),
      |      pet = Some(Pet(name = Some("Rex"), label = Some("pet Max"))),
      |    ).infer().toString
      |
      |  def missingInput(): String = Person(id = "a", last = Some("B")).infer().toString
      |}
      |""".stripMargin

  private val shapesSchema =
    """id: https://example.org/shapes
      |name: shapes
      |imports:
      |  - linkml:types
      |default_range: string
      |classes:
      |  Owner:
      |    attributes:
      |      id:
      |        identifier: true
      |      toys:
      |        range: Toy
      |        multivalued: true
      |        inlined: true
      |      animal:
      |        range: Animal
      |        inlined: true
      |  Toy:
      |    attributes:
      |      id:
      |        identifier: true
      |      name:
      |      label:
      |        equals_expression: 'toy {name}'
      |  Animal:
      |    abstract: true
      |    attributes:
      |      name:
      |  Dog:
      |    is_a: Animal
      |    attributes:
      |      label:
      |        equals_expression: 'dog {name}'
      |  Cat:
      |    is_a: Animal
      |    attributes:
      |      label:
      |        equals_expression: 'cat {name}'
      |  Code:
      |    attributes:
      |      name:
      |      code:
      |        required: true
      |        equals_expression: 'code {name}'
      |  Box:
      |    attributes:
      |      toy:
      |        range: Toy
      |        inlined: true
      |      tag:
      |        equals_expression: '{toy.label}'
      |""".stripMargin

  private val shapesCheck =
    """package generated.shapes
      |
      |import eu.neverblink.linkml.runtime.*
      |import ShapesInference.given
      |
      |object Check {
      |
      |  def toys(): String = {
      |    val ball = Toy(id = "ball", name = Some("Ball"))
      |    val kite = Toy(id = "kite", name = Some("Kite"), label = Some("toy Kite"))
      |    val q = Owner(id = "o", toys = Map("ball" -> ball, "kite" -> kite)).infer()
      |    Seq(q.toys("ball").label, q.toys("kite") eq kite).mkString("|")
      |  }
      |
      |  def animals(): String = {
      |    def label(a: Option[Animal]): Option[String] = a.flatMap {
      |      case d: Dog => d.label
      |      case c: Cat => c.label
      |      case _ => None
      |    }
      |    val dog = Owner(id = "d", animal = Some(Dog(name = Some("Rex")))).infer()
      |    val cat = Owner(id = "c", animal = Some(Cat(name = Some("Tom")))).infer()
      |    Seq(label(dog.animal), label(cat.animal)).mkString("|")
      |  }
      |
      |  def code(): String = {
      |    val c = Code(name = Some("X"), code = "code X")
      |    (c.infer() eq c).toString
      |  }
      |
      |  def wrongCode(): String = Code(name = Some("X"), code = "code Y").infer().toString
      |
      |  // The instance infers the Toy first, so `{toy.label}` reads its inferred label. The
      |  // generated `infer()` methods would throw here, as the label has no value yet.
      |  def nestedInput(): String =
      |    Box(toy = Some(Toy(id = "ball", name = Some("Ball")))).infer().tag.toString
      |}
      |""".stripMargin

  private val plainSchema =
    """id: https://example.org/plain
      |name: plain
      |imports:
      |  - linkml:types
      |default_range: string
      |classes:
      |  Thing:
      |    attributes:
      |      name:
      |      parts:
      |        range: Thing
      |        multivalued: true
      |        inlined_as_list: true
      |""".stripMargin

  private val plainCheck =
    """package generated.plain
      |
      |import eu.neverblink.linkml.runtime.*
      |import PlainInference.given
      |
      |object Check {
      |  def same(): String = {
      |    val t = Thing(name = Some("a"), parts = Seq(Thing(name = Some("b"))))
      |    (t.infer() eq t).toString
      |  }
      |}
      |""".stripMargin

  /** Returns the classes of `schema` without `infer()`, its `Infer` instance and `check`, in the
    * package `generated.<name>`.
    */
  private def sources(name: String, schema: String, check: String): Seq[(String, String)] = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema))
    val options = ScalaGeneratorOptions(`package` = s"generated.$name")
    ScalaGenerator().generate(options, inferMethods = false).toSeq ++
      ScalaDeriveGenerator().generate(options, Seq(InferDerivation())) :+ ("Check.scala" -> check)
  }

  private lazy val generated: Map[String, Seq[(String, String)]] = Map(
    "infer" -> sources("infer", inferSchema, inferCheck),
    "shapes" -> sources("shapes", shapesSchema, shapesCheck),
    "plain" -> sources("plain", plainSchema, plainCheck),
  )

  // One compiler run for all schemas, as a run for each is much slower
  private lazy val compiled = ScalaBatchCompiler.compile(generated.toSeq)

  private lazy val loader =
    URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader)

  /** Calls `Check.<method>()` in the package of the schema `name` and returns its result. */
  private def run(name: String, method: String): String = {
    compiled.errors.get(name).foreach(e => fail(s"compiler output:\n$e"))
    val module = loader.loadClass(s"generated.$name.Check$$").getField("MODULE$").get(null)
    // Reflection wraps what the check throws, which would hide the InferenceException
    try module.getClass.getMethod(method).invoke(module).toString
    catch { case e: InvocationTargetException => throw e.getCause }
  }

  "InferDerivation" should {
    "generate classes without infer() methods" in {
      generated.values.flatten.exists(_._2.contains("def infer()")) shouldBe false
    }

    "infer the slots of a value and of the values in it" in {
      run("infer", "nested") shouldBe "Some(A B)|Some(pet Rex)|Some(C D)|true"
    }

    "return a nested value that needs no change as the same object" in {
      run("infer", "unchangedPet") shouldBe "Some(A B)|true"
    }

    "copy a list from the first element that changes and keep the others" in {
      run("infer", "secondFriend") shouldBe "true|Some(E F)|true"
    }

    "infer the values of a map" in {
      run("shapes", "toys") shouldBe "Some(toy Ball)|true"
    }

    "infer a value of an abstract class by its case class" in {
      run("shapes", "animals") shouldBe "Some(dog Rex)|Some(cat Tom)"
    }

    "check a required inferred slot" in {
      run("shapes", "code") shouldBe "true"
      intercept[InferenceException](run("shapes", "wrongCode")).getMessage should include(
        "Slot 'code' is set to 'code Y'",
      )
    }

    "throw if a value contradicts its expression" in {
      intercept[InferenceException](run("infer", "contradiction")).getMessage should include(
        "Slot 'full' is set to 'A C'",
      )
    }

    "throw if a nested value contradicts its expression" in {
      intercept[InferenceException](run("infer", "nestedContradiction")).getMessage should include(
        "Slot 'label' is set to 'pet Max'",
      )
    }

    "throw if an expression reads a slot that has no value" in {
      intercept[InferenceException](run("infer", "missingInput")).getMessage should include(
        "Slot 'first' is referenced by an expression",
      )
    }

    "infer a nested value before an expression reads it" in {
      run("shapes", "nestedInput") shouldBe "Some(toy Ball)"
    }

    "use the identity instance for a schema with no equals_expression" in {
      generated("plain").exists(_._2.contains("Infer.identity")) shouldBe true
      run("plain", "same") shouldBe "true"
    }
  }
}
