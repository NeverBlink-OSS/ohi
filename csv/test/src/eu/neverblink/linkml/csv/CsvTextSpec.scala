package eu.neverblink.linkml.csv

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class CsvTextSpec extends AnyWordSpec, Matchers {
  private def parse(text: String): Seq[Seq[String]] = CsvText.parse(text).map(_.cells.toSeq)

  private def write(rows: Seq[String]*): String = {
    val sb = new java.lang.StringBuilder
    rows.foreach(CsvText.writeRow(_, sb))
    sb.toString
  }

  "CsvText" should {
    "tell an empty cell from an empty string" in {
      parse("a,\"\",,b\n") shouldBe Seq(Seq("a", "", null, "b"))
      write(Seq("a", "", null, "b")) shouldBe "a,\"\",,b\n"
    }

    "read quotes, commas and line breaks in quoted cells" in {
      val row = Seq("a,b", "say \"hi\"", "two\nlines", "\r", "plain")
      parse(write(row)) shouldBe Seq(row)
    }

    "read any line break, with or without one at the end" in {
      for (end <- Seq("\n", "\r\n", "\r"); last <- Seq("", end))
        parse(s"a,b${end}c,d$last") shouldBe Seq(Seq("a", "b"), Seq("c", "d"))
    }

    "read empty cells at the end of the file" in {
      parse("a,b\nc,") shouldBe Seq(Seq("a", "b"), Seq("c", null))
      parse("a\n\n") shouldBe Seq(Seq("a"), Seq(null))
      parse("") shouldBe Nil
    }

    "skip a byte order mark" in {
      parse("\uFEFFa\n") shouldBe Seq(Seq("a"))
      parse("\uFEFF\"a\"\n") shouldBe Seq(Seq("a"))
    }

    "give the line that a row starts on" in {
      CsvText.parse("a\n\"b\nc\"\nd\n").map(_.line) shouldBe Seq(1, 2, 4)
    }

    "reject broken quotes" in {
      a[CsvException] should be thrownBy parse("\"a\n")
      a[CsvException] should be thrownBy parse("\"a\"b\n")
    }

    "read the lists that it writes" in {
      for (
        items <- Seq(
          Nil,
          Seq("a"),
          Seq(""),
          Seq("", ""),
          Seq("a|b", "c\\", "\\|", "\\d+"),
          Seq("a", "", "b"),
        )
      ) {
        val cell = parse(write(Seq(CsvText.joinList(items), "x"))).head.head
        CsvText.splitList(cell) shouldBe items
      }
    }

    "keep a backslash that escapes nothing" in {
      CsvText.splitList("""\d+|C:\dir""") shouldBe Seq("""\d+""", """C:\dir""")
    }
  }
}
