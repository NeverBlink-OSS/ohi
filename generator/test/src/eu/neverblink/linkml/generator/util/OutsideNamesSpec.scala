package eu.neverblink.linkml.generator.util

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class OutsideNamesSpec extends AnyWordSpec, Matchers {
  private val full = Map(
    "List" -> "java.util.List",
    "Map" -> "java.util.Map",
    "std::" -> "::std::",
  )

  private def names(taken: String*) = OutsideNames(full, Set("Helper"), taken)

  "OutsideNames" should {
    "keep short names if nothing clashes" in {
      given OutsideNames = names("Person")
      code"List<${"Person"}> Helper" shouldBe "List<Person> Helper"
    }

    "use full names only for clashing names" in {
      given OutsideNames = names("List")
      code"Map<String, List<${"List"}>>" shouldBe "Map<String, java.util.List<List>>"
    }

    "not change parts of names" in {
      given OutsideNames = names("List")
      code"${"Any"}List List${"Any"} MyList a.List a::List" shouldBe
        "AnyList ListAny MyList a.List a::List"
    }

    "not change strings, comments and imports" in {
      val code =
        """import x.List
          |// a List
          |"a \" List" + List /* List
          |List */ List""".stripMargin
      names("List").in(code) shouldBe
        """import x.List
          |// a List
          |"a \" List" + java.util.List /* List
          |List */ java.util.List""".stripMargin
    }

    "recognize a string around a value" in {
      given OutsideNames = names("List")
      code"\"List ${"x"} List\" List" shouldBe "\"List x List\" java.util.List"
    }

    "replace a crate name only at the start of a path" in {
      names("std").in("std::fmt std") shouldBe "::std::fmt std"
    }

    "add underscores to a helper until its name is free" in {
      names("Helper", "Helper_")("Helper") shouldBe "Helper__"
      OutsideNames(full, Set("Helper"), Seq("HELPER"), ignoreCase = true)("Helper") shouldBe
        "Helper_"
    }

    "keep margins and indentation" in {
      given OutsideNames = names("List")
      codeMargin"""a
        |  List $${b}""" shouldBe "a\n  java.util.List ${b}"
      codeIndentMargin"""a
        |  ${"b\nc"} List""" shouldBe "a\n  b\n  c java.util.List"
    }
  }
}
