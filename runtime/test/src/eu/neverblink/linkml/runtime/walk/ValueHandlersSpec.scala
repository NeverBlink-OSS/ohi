package eu.neverblink.linkml.runtime.walk

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.collection.mutable

class ValueHandlersSpec extends AnyWordSpec, Matchers {

  private val name = new ValueKind[String]("String", 0)
  private val age = new ValueKind[Int]("Int", 1)
  private val handlers = ValueHandlers(Vector(name, age))

  "ValueHandlers" should {
    "run the handlers of a kind in the order they were added, and no others" in {
      val found = mutable.ListBuffer.empty[String]
      val c = handlers
        .on(name, (x, path) => found += s"first $x at ${path.pointer}")
        .on(name, (x, _) => found += s"second $x")
        .on(age, (x, _) => found += s"age $x")
        .start.at("people").at(2).at("name")
      c.handle(name, "Ada")
      found.toList shouldBe List("first Ada at /people/2/name", "second Ada")
    }

    "not change when a handler is added" in {
      handlers.on(name, (_, _) => fail("This handler belongs to another object"))
      handlers.start.handle(name, "Ada")
      handlers.start.kinds shouldBe 0L
    }

    "refuse a kind of another schema" in {
      val other = new ValueKind[String]("String", 0)
      val outOfRange = new ValueKind[String]("String", 7)
      an[IllegalArgumentException] should be thrownBy handlers.on(other, (_, _) => ())
      an[IllegalArgumentException] should be thrownBy handlers.on(outOfRange, (_, _) => ())
    }
  }

  "The path" should {
    "be empty at the start" in {
      handlers.start.pointer shouldBe ""
    }

    "escape `~` and `/` in keys" in {
      handlers.start.at("a/b~c").at("d").pointer shouldBe "/a~1b~0c/d"
    }
  }

  "ValueKind.bit" should {
    "be the same for the kinds from the 64th on" in {
      ValueKind.bit(0) shouldBe 1L
      ValueKind.bit(62) should not be ValueKind.bit(63)
      ValueKind.bit(64) shouldBe ValueKind.bit(63)
      ValueKind.bit(200) shouldBe ValueKind.bit(63)
    }
  }
}
