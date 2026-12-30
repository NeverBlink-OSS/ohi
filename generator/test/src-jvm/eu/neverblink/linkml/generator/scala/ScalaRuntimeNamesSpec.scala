package eu.neverblink.linkml.generator.scala

import eu.neverblink.linkml.runtime.Reference
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** Checks that [[ScalaWords]] lists all runtime classes. JVM-only, because it reads class files.
  * Type aliases have no class file, so they aren't checked.
  */
class ScalaRuntimeNamesSpec extends AnyWordSpec, Matchers {
  "ScalaWords" should {
    "list all runtime classes" in {
      val dir = Path.of(classOf[Reference[?]].getResource("Reference.class").toURI).getParent
      val files = Files.list(dir)
      val names =
        try files.iterator.asScala.map(_.getFileName.toString).toVector
        finally files.close()
      val classes = names.filter(n => n.endsWith(".class") && n.head.isUpper && !n.contains('$'))
        .map(_.stripSuffix(".class"))
      classes should contain("Reference")
      // Private, so it isn't imported
      val visible = classes.toSet - "StringifyImpl"
      (visible -- ScalaWords.runtimeTypes) shouldBe empty
    }
  }
}
