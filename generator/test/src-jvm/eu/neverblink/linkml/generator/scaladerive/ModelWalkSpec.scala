package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.StringWriter
import java.net.URLClassLoader
import javax.tools.ToolProvider
import scala.jdk.CollectionConverters.*
import scala.util.{Success, Try}

/** Compiles the walks that [[ModelWalkDerivation]] writes for small schemas and runs them, with
  * actions copied in at compile time and with lambdas, in Scala and in Java. `MetaWalksSpec`
  * compares the walk of the metamodel with the macros.
  */
class ModelWalkSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {

  // The classes `C` and `R` have the names that the type parameters of a walk have by default
  private val zooSchema =
    """id: https://example.org/zoo
      |name: zoo
      |imports:
      |  - linkml:types
      |default_range: string
      |classes:
      |  Zoo:
      |    attributes:
      |      name:
      |      star:
      |        range: Animal
      |        inlined: true
      |      animals:
      |        range: Animal
      |        multivalued: true
      |        inlined_as_list: true
      |      keepers:
      |        range: Keeper
      |        multivalued: true
      |        inlined: true
      |  Keeper:
      |    attributes:
      |      id:
      |        identifier: true
      |      age:
      |        range: integer
      |      boss:
      |        range: Keeper
      |      mood:
      |        range: Mood
      |      badge:
      |        range: Badge
      |  Animal:
      |    abstract: true
      |    attributes:
      |      name:
      |      keeper:
      |        range: Keeper
      |  Dog:
      |    is_a: Animal
      |    attributes:
      |      puppies:
      |        range: Dog
      |        multivalued: true
      |        inlined_as_list: true
      |  Cat:
      |    is_a: Animal
      |  C:
      |    attributes:
      |      r:
      |        range: R
      |        inlined: true
      |  R:
      |    attributes:
      |      name:
      |types:
      |  Badge:
      |    union_of: [string, integer]
      |enums:
      |  Mood:
      |    permissible_values:
      |      happy:
      |""".stripMargin

  private val zooCheck =
    """package generated.zoo
      |
      |import eu.neverblink.linkml.runtime.*
      |import eu.neverblink.linkml.runtime.walk.*
      |
      |import scala.collection.mutable
      |import scala.compiletime.erasedValue
      |
      |object Check {
      |  private type Out = mutable.ListBuffer[String]
      |
      |  val zoo: Zoo = Zoo(
      |    name = Some("Z"),
      |    star = Some(Cat(name = Some("Tom"), keeper = Some(Reference("a")))),
      |    animals = Seq(
      |      Cat(name = Some("Kit")),
      |      Dog(
      |        name = Some("Rex"),
      |        keeper = Some(Reference("b")),
      |        puppies = Seq(Dog(name = Some("Pip"), keeper = Some(Reference("a/1")))),
      |      ),
      |    ),
      |    keepers = Map("a/1" -> Keeper(id = "a/1", age = Some(7), boss = Some(Reference("b")))),
      |  )
      |
      |  object Bosses extends NoResult[Out], SameContext[Out, Unit], AllFields[Out, Unit] {
      |    inline def handles[T]: Boolean = inline erasedValue[T] match {
      |      case _: Reference[Keeper] => true
      |      case _ => false
      |    }
      |    inline def value[T](inline kind: ValueKind[T], x: T, c: Out): Unit = inline x match {
      |      case r: Reference[Keeper] => c += r.value
      |      case _ => ()
      |    }
      |    inline def missing(inline className: String, inline key: String, inline c: Out): Unit =
      |      c += "no " + key + " in " + className
      |  }
      |
      |  private val bosses: ZooWalk[Out, Unit] = ZooWalk(Bosses)
      |
      |  def inlined(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    bosses.walk(zoo, out)
      |    out.mkString("|")
      |  }
      |
      |  def lambdas(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    new ZooVisitor()
      |      .on(ZooValueKinds.keeperReference, (r, path) => out += s"${path.pointer}=${r.value}")
      |      .on(ZooValueKinds.intValue, (n, path) => out += s"${path.pointer}=${n + 1}")
      |      .walk(zoo)
      |    out.mkString("|")
      |  }
      |
      |  def objects(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    new ZooVisitor()
      |      .on(ZooValueKinds.dogObject, (d, path) => out += s"${path.pointer} ${d.name.get}")
      |      .on(ZooValueKinds.zooObject, (z, path) => out += s"${path.pointer} ${z.name.get}")
      |      .walk(zoo)
      |    out.mkString("|")
      |  }
      |
      |  def enumsAndUnions(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    val keeper = Keeper(id = "a", mood = Some(Mood.Happy), badge = Some(42))
      |    new ZooVisitor()
      |      .on(ZooValueKinds.moodValue, (m, path) => out += s"${path.pointer}=$m")
      |      .on(ZooValueKinds.stringOrIntValue, (b, path) => out += s"${path.pointer}=$b")
      |      .on(ZooValueKinds.intValue, (_, _) => out += "not an integer field")
      |      .walk(keeper)
      |    out.mkString("|")
      |  }
      |
      |  def classNamedLikeTypeParameter(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    new ZooVisitor().on(ZooValueKinds.stringValue, (s, _) => out += s)
      |      .walk(C(r = Some(R(name = Some("inner")))))
      |    out.mkString("|")
      |  }
      |}
      |""".stripMargin

  private val javaCheck =
    """package generated.zoo;
      |
      |import java.util.ArrayList;
      |import java.util.List;
      |
      |public class JavaCheck {
      |  public static String run() {
      |    List<String> out = new ArrayList<>();
      |    new ZooVisitor()
      |        .on(ZooValueKinds.keeperReference(), (r, path) -> out.add(path.pointer() + "=" + r.value()))
      |        .on(ZooValueKinds.stringValue(), (s, path) -> out.add(s.toUpperCase()))
      |        .walk(Check.zoo());
      |    return String.join("|", out);
      |  }
      |}
      |""".stripMargin

  /** More classes than a set of kinds has bits. `Root` holds one object of each. */
  private val manySchema = {
    val slots = (1 to 80).map { i =>
      s"      p$i:\n        range: Part$i\n        inlined: true\n"
    }.mkString
    val parts = (1 to 80).map(i => s"  Part$i:\n    attributes:\n      name:\n").mkString
    s"""id: https://example.org/many
       |name: many
       |imports:
       |  - linkml:types
       |default_range: string
       |classes:
       |  Root:
       |    attributes:
       |$slots$parts""".stripMargin
  }

  private val manyCheck =
    """package generated.many
      |
      |import eu.neverblink.linkml.runtime.walk.*
      |
      |import scala.collection.mutable
      |import scala.compiletime.erasedValue
      |
      |object Check {
      |  private type Out = mutable.ListBuffer[String]
      |
      |  object LastParts
      |      extends NoResult[Out],
      |        SameContext[Out, Unit],
      |        AllFields[Out, Unit],
      |        IgnoreMissing[Out, Unit] {
      |    inline def handles[T]: Boolean = inline erasedValue[T] match {
      |      case _: Part80 => true
      |      case _ => false
      |    }
      |    inline def value[T](inline kind: ValueKind[T], x: T, c: Out): Unit = inline x match {
      |      case p: Part80 => c += p.name.get
      |      case _ => ()
      |    }
      |  }
      |
      |  private val lastParts: ManyWalk[Out, Unit] = ManyWalk(LastParts)
      |
      |  def lastKindInline(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    val root = Root(p79 = Some(Part79(name = Some("a"))), p80 = Some(Part80(name = Some("b"))))
      |    lastParts.walk(root, out)
      |    out.mkString("|")
      |  }
      |
      |  def lastKinds(): String = {
      |    val out = mutable.ListBuffer.empty[String]
      |    val root = Root(
      |      p1 = Some(Part1(name = Some("one"))),
      |      p79 = Some(Part79(name = Some("a"))),
      |      p80 = Some(Part80(name = Some("b"))),
      |    )
      |    new ManyVisitor()
      |      .on(ManyValueKinds.part80Object, (p, path) => out += path.pointer + " " + p.name.get)
      |      .walk(root)
      |    s"${out.mkString("|")} of ${ManyValueKinds.all.size}"
      |  }
      |}
      |""".stripMargin

  /** Enough classes to make the compiler run out of stack if the code has a chain of operators with
    * one for each kind.
    */
  private val largeSchema = {
    val classes = (1 to 200).map(i => s"  Part$i:\n    attributes:\n      name:\n").mkString
    s"""id: https://example.org/large
       |name: large
       |imports:
       |  - linkml:types
       |default_range: string
       |classes:
       |$classes""".stripMargin
  }

  /** Classes with the names of types that the generated walk uses. */
  private val namesSchema = {
    val names = Seq("Unit", "Long", "Vector", "IndexedSeq", "ValueKind", "ValueHandler") ++
      Seq("ValueHandlers", "VisitorActions", "VisitorContext", "WalkActions", "WalkPath")
    val classes = names.map(n => s"  $n:\n    attributes:\n      name:\n").mkString
    s"""id: https://example.org/names
       |name: names
       |imports:
       |  - linkml:types
       |default_range: string
       |classes:
       |$classes""".stripMargin
  }

  private def sources(name: String, schema: String, check: String): Seq[(String, String)] =
    sources(name, schema) :+ ("Check.scala" -> check)

  private def sources(name: String, schema: String): Seq[(String, String)] =
    sources(name, SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(schema)))

  private def sources(name: String, sv: SchemaView): Seq[(String, String)] = {
    given SchemaView = sv
    val options = ScalaGeneratorOptions(`package` = s"generated.$name")
    ScalaGenerator().generate(options).toSeq ++
      ScalaDeriveGenerator().generate(options, Seq(ModelWalkDerivation))
  }

  /** (name of the set of sources, model) */
  private val catalogue = (ModelCatalogue.all :+ ModelCatalogue.kitchenSink).zipWithIndex
    .map((entry, i) => s"c$i" -> entry)

  private lazy val catalogueSources: Map[String, Try[Seq[(String, String)]]] =
    catalogue.map((name, entry) => name -> Try(sources(name, entry.model))).toMap

  private lazy val compiled = ScalaBatchCompiler.compile(
    Seq(
      "zoo" -> sources("zoo", zooSchema, zooCheck),
      "many" -> sources("many", manySchema, manyCheck),
      "large" -> sources("large", largeSchema),
      "names" -> sources("names", namesSchema),
    ) ++ catalogueSources.collect { case (name, Success(files)) => name -> files },
  )

  private lazy val loader =
    URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader)

  /** Calls `Check.<method>()` in the package of the schema `name` and returns its result. */
  private def run(name: String, method: String): String = {
    compiled.errors.get(name).foreach(e => fail(s"compiler output:\n$e"))
    val module = loader.loadClass(s"generated.$name.Check$$").getField("MODULE$").get(null)
    module.getClass.getMethod(method).invoke(module).toString
  }

  "A generated walk" should {
    "run the actions copied into it, also in values of an abstract class" in {
      run("zoo", "inlined") shouldBe
        "no keeper in Cat|b|a/1|b|a"
    }

    "run lambdas with the path of each value" in {
      run("zoo", "lambdas") shouldBe
        "/animals/1/keeper=b|/animals/1/puppies/0/keeper=a/1|" +
        "/keepers/a~11/age=8|/keepers/a~11/boss=b|/star/keeper=a"
    }

    "run lambdas on objects, before the objects in them" in {
      run("zoo", "objects") shouldBe " Z|/animals/1 Rex|/animals/1/puppies/0 Pip"
    }

    "work for a schema with classes named like its type parameters" in {
      run("zoo", "classNamedLikeTypeParameter") shouldBe "inner"
    }

    "tell apart kinds that share a bit" in {
      run("many", "lastKinds") shouldBe "/p80 b of 82"
      run("many", "lastKindInline") shouldBe "b"
    }

    "find the values of enum and union fields, each as a kind of its own" in {
      run("zoo", "enumsAndUnions") shouldBe "/badge=42|/mood=Happy"
    }

    "compile for a schema with hundreds of classes" in {
      compiled.errors.get("large").foreach(e => fail(s"compiler output:\n$e"))
    }

    "compile for a schema with classes named like the types it uses" in {
      compiled.errors.get("names").foreach(e => fail(s"compiler output:\n$e"))
    }

    for ((name, entry) <- catalogue) {
      s"compile for model '${entry.name}'" in {
        processSkip(entry.name, "")
        catalogueSources(name).get
        compiled.errors.get(name).foreach(e => fail(s"compiler output:\n$e"))
      }
    }

    "run lambdas from Java" in {
      compiled.errors.get("zoo").foreach(e => fail(s"compiler output:\n$e"))
      val dir = os.temp.dir(prefix = "model-walk-java")
      val source = dir / "JavaCheck.java"
      os.write(source, javaCheck)
      val compiler = ToolProvider.getSystemJavaCompiler
      val files = compiler.getStandardFileManager(null, null, null)
      val output = StringWriter()
      val classPath = s"${compiled.classes}${java.io.File.pathSeparator}" +
        System.getProperty("java.class.path")
      val ok = compiler.getTask(
        output,
        files,
        null,
        Seq("-d", compiled.classes.toString, "-cp", classPath).asJava,
        null,
        files.getJavaFileObjects(source.toIO),
      ).call()
      withClue(output.toString) { ok.booleanValue shouldBe true }
      loader.loadClass("generated.zoo.JavaCheck").getMethod("run").invoke(null) shouldBe
        "KIT|/animals/1/keeper=b|REX|/animals/1/puppies/0/keeper=a/1|PIP|" +
        "/keepers/a~11/boss=b|A/1|Z|/star/keeper=a|TOM"
    }
  }
}
