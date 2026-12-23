package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.schemaview.Case
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

class SourceNamesSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  import UnicodeNames.*

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 2000)

  "encode" should {
    "keep ASCII names" in {
      for name <- Seq("Person", "acted in", "a-b", "HTTPThing", "u91cd") do
        SourceNames.encode(name) shouldBe name
    }

    "write non-ASCII characters as codes" in {
      SourceNames.encode("重量") shouldBe "u91cdu91cf"
      SourceNames.encode("Größe") shouldBe "Gru00f6u00dfe"
      SourceNames.encode("🎸") shouldBe "ud83cudfb8"
    }

    "write typographic punctuation and spaces as separators" in {
      SourceNames.encode("Customer’s order") shouldBe "Customer_s order"
      SourceNames.encode("実際　重量") shouldBe "u5b9fu969b_u91cdu91cf"
    }

    "write all characters of a name without letters or digits as codes" in {
      SourceNames.encode("+") shouldBe "u002b"
      SourceNames.encode("–") shouldBe "u2013"
    }

    "keep a character apart from a shorter code and a digit" in {
      SourceNames.base("ሴ5") should not be SourceNames.base("𒍅")
    }

    "give an ASCII name that isn't empty, and that is the same when encoded again" in {
      forAll(name) { n =>
        val encoded = SourceNames.encode(n)
        encoded.forall(Case.isAllowedAscii) shouldBe true
        SourceNames.base(n) should not be empty
        SourceNames.encode(encoded) shouldBe encoded
      }
    }

    "give different base names to names with different letters" in {
      forAll(names) { ns =>
        val distinct = ns.distinctBy(letters)
        distinct.map(SourceNames.base).distinct should have size distinct.size
      }
    }
  }

  "pascal" should {
    "keep the base name" in {
      forAll(name)(n => Case.base(SourceNames.pascal(n)) shouldBe SourceNames.base(n))
    }
  }

  "permissibleValues" should {
    "keep each value, as the text or the alias" in {
      forAll(names) { ns =>
        val values = SourceNames.permissibleValues(ns)
        values.values.toSeq.map(v => v.alias.getOrElse(v.text)) shouldBe ns
      }
    }
  }
}
