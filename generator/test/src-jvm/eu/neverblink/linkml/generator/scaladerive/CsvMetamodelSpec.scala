package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.net.URLClassLoader
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Writes the schemas of the test resources as CSV and reads them back. The metamodel is the
  * hardest case for tables, as its classes hold each other: an expression can hold expressions.
  *
  * JVM-only: it needs the Scala compiler.
  */
class CsvMetamodelSpec extends AnyWordSpec, Matchers {
  private val pkg = "eu.neverblink.linkml.metamodel"

  private lazy val driver: CsvDriver = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))
    val options = ScalaGeneratorOptions(`package` = pkg)
    val name = CsvCodecDerivation.objectName(ScalaGenerator().model(options))
    // The classes themselves are on the classpath
    val sources = ScalaDeriveGenerator().generate(options, Seq(CsvCodecDerivation())) ++
      Seq(CsvDriver.source(pkg, "SchemaDefinition", name, json = true))
    val compiled = ScalaBatchCompiler.compile(Seq("meta" -> sources))
    compiled.errors.get("meta").foreach(e => fail(s"compiler output:\n$e"))
    CsvDriver(
      URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader),
      pkg,
    )
  }

  private val schemas: Seq[(String, String)] =
    (eu.neverblink.linkml.tests.Resources.map.asScala.toSeq ++
      eu.neverblink.linkml.metamodel.Resources.map.asScala.toSeq)
      .filter((name, _) => name.endsWith(".yaml")).sortBy(_._1)

  "The CSV codec of the metamodel" should {
    "find schemas to check" in { schemas.size should be > 100 }

    for (name, text) <- schemas do
      s"write and read $name" in {
        val schema = Try(driver.fromJson(text)).getOrElse(cancel("the YAML codec can't read it"))
        val files = driver.toCsv(schema)
        driver.fromCsv(files.toMap) shouldBe schema
      }
  }
}
