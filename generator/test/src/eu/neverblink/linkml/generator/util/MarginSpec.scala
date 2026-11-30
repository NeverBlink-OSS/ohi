package eu.neverblink.linkml.generator.util

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class MarginSpec extends AnyWordSpec, Matchers {
  "margin interpolator" should {
    "strip the margins as stripMargin does" in {
      val name = "A"
      margin"""struct $name {
              |    x: i64,
              |}
              |""" shouldBe "struct A {\n    x: i64,\n}\n"
    }

    "strip the margin of a line that starts after a value that ends a line" in {
      val block = "a\n"
      margin"""
              |$block   |b""" shouldBe "\na\nb"
    }

    "not strip the margins of the lines of a value" in {
      val table = "| a | b |\n  | 1 | 2 |"
      margin"""/// ${table}
              |""" shouldBe "/// | a | b |\n  | 1 | 2 |\n"
    }

    "process escapes like the s interpolator" in {
      val x = 1
      margin"""a\t$x\n
              |b""" shouldBe "a\t1\n\nb"
    }
  }
}
