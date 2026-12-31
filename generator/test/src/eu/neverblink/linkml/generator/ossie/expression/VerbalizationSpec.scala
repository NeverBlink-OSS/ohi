package eu.neverblink.linkml.generator.ossie.expression

import eu.neverblink.linkml.generator.util.SourceName
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class VerbalizationSpec extends AnyWordSpec, Matchers {

  private def verbalization(concept: String, phrase: String, range: String, role: Option[String]) =
    Verbalization(Ref(SourceName(concept)), phrase, Ref(SourceName(range)), role)

  "parsing" should {
    "read a verbalization with and without a role" in {
      Verbalization.parse("{Person} has {Name}") shouldBe
        Some(verbalization("Person", "has", "Name", None))
      Verbalization.parse(" \t{Person}  is child of {Person:parent} ") shouldBe
        Some(verbalization("Person", "is child of", "Person", Some("parent")))
      Verbalization.parse("{A} x {B:r:{s}") shouldBe
        Some(verbalization("A", "x", "B", Some("r:{s")))
    }

    "give the text after the second concept" in {
      val read = verbalization("Aircraft", "has", "Integer", None)
      Verbalization.parseWithRest("{Aircraft} has {Integer} seats ") shouldBe Some((read, "seats"))
      Verbalization.parse("{Aircraft} has {Integer} seats") shouldBe None
    }

    "refuse other shapes" in {
      Seq(
        "",
        "{A}",
        "{A} x",
        "{A}{B}",
        "{} x {B}",
        "{A} x {}",
        "{A} x {B:}",
        "{A} x {B",
        "{A:r} x {B}",
        "x {A} y {B}",
        "{A} x {B} y {C}",
      ).foreach(Verbalization.parseWithRest(_) shouldBe None)
    }

    "read the phrase of a unary verbalization" in {
      Verbalization.unaryPhrase("{Person} is old ") shouldBe Some("is old")
      Verbalization.unaryPhrase("{Person} ") shouldBe None
      Verbalization.unaryPhrase("{Person}") shouldBe None
      Verbalization.unaryPhrase("{Person} has {Name}") shouldBe None
    }
  }
}
