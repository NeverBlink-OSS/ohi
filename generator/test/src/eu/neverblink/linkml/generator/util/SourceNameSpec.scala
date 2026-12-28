package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.schemaview.Case
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

class SourceNameSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  import UnicodeNames.*

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 2000)

  "encoded" should {
    "keep ASCII names" in {
      for name <- Seq("Person", "acted in", "a-b", "a.b/c:d", "Weight (kg)", "HTTPThing", "u91cd")
      do SourceName(name).encoded shouldBe name
    }

    "write non-ASCII characters as codes" in {
      SourceName("重量").encoded shouldBe "u91cdu91cf"
      SourceName("Größe").encoded shouldBe "Gru00f6u00dfe"
      SourceName("🎸").encoded shouldBe "ud83cudfb8"
    }

    "encode ASCII symbols" in {
      SourceName("C++").encoded shouldBe "Cu002bu002b"
      SourceName("C#").encoded shouldBe "Cu0023"
      SourceName("R&D cost").encoded shouldBe "Ru0026D cost"
      "#$%&*+<=>@".foreach(c => SourceName(s"a${c}b").encoded shouldBe f"au${c.toInt}%04xb")
      Seq("C", "C++", "C#").map(SourceName(_).base).distinct should have size 3
    }

    "write typographic punctuation and spaces as separators" in {
      SourceName("Customer’s order").encoded shouldBe "Customer_s order"
      SourceName("実際　重量").encoded shouldBe "u5b9fu969b_u91cdu91cf"
    }

    "write all characters of a name without letters or digits as codes" in {
      SourceName("+").encoded shouldBe "u002b"
      SourceName("–").encoded shouldBe "u2013"
    }

    "keep a character apart from a shorter code and a digit" in {
      SourceName("ሴ5").base should not be SourceName("𒍅").base
    }

    "give an ASCII name that isn't empty, and that is the same when encoded again" in {
      forAll(name) { n =>
        val encoded = SourceName(n).encoded
        encoded.forall(Case.isAllowedAscii) shouldBe true
        SourceName(n).base should not be empty
        SourceName(encoded).encoded shouldBe encoded
      }
    }

    "give different base names to names with different letters" in {
      forAll(names) { ns =>
        val distinct = ns.distinctBy(letters)
        distinct.map(SourceName(_).base).distinct should have size distinct.size
      }
    }
  }

  "className" should {
    "keep the base name" in {
      forAll(name)(n => Case.base(SourceName(n).className) shouldBe SourceName(n).base)
    }
  }

  "permissibleValues" should {
    "keep each value, as the text or the alias" in {
      forAll(names) { ns =>
        val values = SourceName.permissibleValues(ns)
        values.values.toSeq.map(v => v.alias.getOrElse(v.text)) shouldBe ns
      }
    }
  }
}
