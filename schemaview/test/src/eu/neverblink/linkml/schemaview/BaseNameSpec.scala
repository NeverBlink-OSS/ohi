package eu.neverblink.linkml.schemaview

import org.scalacheck.Gen
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

class BaseNameSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  val word: Gen[String] = Gen.nonEmptyStringOf(Gen.alphaLowerChar)
  val num: Gen[String] = Gen.nonEmptyStringOf(Gen.numChar)
  val mixed: Gen[String] = Gen.nonEmptyStringOf(Gen.oneOf(Gen.alphaLowerChar, Gen.numChar))
  val baseName: Gen[String] = Gen.nonEmptyListOf(Gen.oneOf(word, num, mixed)).map {
    // a number joins the word before it if that ends in a letter
    _.reduce((a, b) => if b.forall(_.isDigit) && a.last.isLetter then a + b else s"${a}_$b")
  }
  val nonBaseName: Gen[String] = Gen.oneOf(
    Gen.asciiPrintableStr,
    Gen.stringOf(
      Gen.oneOf(Gen.alphaLowerChar, Gen.alphaUpperChar, Gen.numChar, Gen.oneOf('_', '-', ' ')),
    ),
  )

  "not use underscores unless necessary" in {
    Case.baseToPascal(BaseName.unchecked("a_thing")) shouldBe "AThing"
    Case.baseToPascal(BaseName.unchecked("thing_a")) shouldBe "ThingA"
    Case.baseToPascal(BaseName.unchecked("thing_a_thing")) shouldBe "ThingAThing"
  }

  "use underscores for separating multiple numbers (4_2)" in {
    Case.baseToPascal(BaseName.unchecked("4_2")) shouldBe "4_2"
    Case.baseToCamel(BaseName.unchecked("4_2")) shouldBe "4_2"
  }

  "use underscores before a word that starts with a digit (x_4b)" in {
    Case.baseToPascal(BaseName.unchecked("x_4b")) shouldBe "X_4b"
    Case.baseToCamel(BaseName.unchecked("x_4b")) shouldBe "x_4b"
  }

  "use underscores to separate 1-char words (t_a_t)" in {
    Case.baseToPascal(BaseName.unchecked("t_a_t")) shouldBe "T_A_T"
    Case.baseToCamel(BaseName.unchecked("t_a_t")) shouldBe "tA_T"
  }

  "use underscores to separate 1-char words (e_o)" in {
    Case.baseToPascal(BaseName.unchecked("e_o")) shouldBe "E_O"
    Case.baseToCamel(BaseName.unchecked("e_o")) shouldBe "eO"
  }

  "use underscores to separate a 1-char word after a digit (a1_b)" in {
    Case.baseToPascal(BaseName.unchecked("a1_b")) shouldBe "A1_B"
    Case.baseToCamel(BaseName.unchecked("a1_b")) shouldBe "a1_B"
    Case.baseToPascal(BaseName.unchecked("1_a")) shouldBe "1_A"
  }

  "not use underscores to separate a longer word after a digit (a1_bc)" in {
    Case.baseToPascal(BaseName.unchecked("a1_bc")) shouldBe "A1Bc"
    Case.baseToCamel(BaseName.unchecked("a1_bc")) shouldBe "a1Bc"
  }

  "use underscores to separate a 1-char word before a digit (c_g0)" in {
    Case.baseToPascal(BaseName.unchecked("c_g0")) shouldBe "C_G0"
    Case.baseToCamel(BaseName.unchecked("c_g0")) shouldBe "cG0"
  }

  "base to base round-trip" in {
    forAll(baseName) { name =>
      Case.base(name) shouldBe name
      Case.base(Case.base(name)) shouldBe name
    }
  }

  "base to screaming snake round-trip" in {
    forAll(baseName) { name =>
      Case.base(Case.baseToScreamingSnake(BaseName.unchecked(name))) shouldBe name
    }
  }

  "base to camel round-trip" in {
    forAll(baseName) { name =>
      Case.base(Case.baseToCamel(BaseName.unchecked(name))) shouldBe name
    }
  }

  "base to pascal round-trip" in {
    forAll(baseName) { name =>
      Case.base(Case.baseToPascal(BaseName.unchecked(name))) shouldBe name
    }
  }

  "non-base to base round-trip" in {
    forAll(nonBaseName) { name =>
      val base = Case.base(name)
      Case.base(base) shouldBe base
    }
  }

  "non-base to screaming snake round-trip" in {
    forAll(nonBaseName) { name =>
      val base = Case.base(name)
      Case.base(Case.baseToScreamingSnake(BaseName.unchecked(base))) shouldBe base
    }
  }

  "non-base to camel round-trip" in {
    forAll(nonBaseName) { name =>
      val base = Case.base(name)
      Case.base(Case.baseToCamel(BaseName.unchecked(base))) shouldBe base
    }
  }

  "non-base to pascal round-trip" in {
    forAll(nonBaseName) { name =>
      val base = Case.base(name)
      Case.base(Case.baseToPascal(BaseName.unchecked(base))) shouldBe base
    }
  }
}
