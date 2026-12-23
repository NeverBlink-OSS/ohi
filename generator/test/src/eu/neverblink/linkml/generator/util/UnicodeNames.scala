package eu.neverblink.linkml.generator.util

import org.scalacheck.{Gen, Shrink}

/** Random names in many scripts. */
object UnicodeNames {

  private def range(from: Int, to: Int): Gen[String] =
    Gen.choose(from, to).map(cp => String(Character.toChars(cp)))

  private val character: Gen[String] = Gen.oneOf(
    Gen.alphaNumChar.map(_.toString),
    Gen.oneOf("a", "A", "1", "5", "u", " ", "_", "-", ".", "+", "/"),
    range(0xa1, 0x24f), // Latin
    range(0x300, 0x36f), // Combining marks
    range(0x370, 0x52f), // Greek and Cyrillic
    range(0x590, 0x6ff), // Hebrew and Arabic
    range(0x900, 0x97f), // Devanagari
    range(0xe01, 0xe3a), // Thai
    range(0x1200, 0x1248), // Ethiopic, whose codes have only digits
    range(0x2010, 0x2027), // Punctuation
    range(0x3040, 0x30ff), // Kana
    range(0x4e00, 0x9fff), // Han
    range(0xac00, 0xd7a3), // Hangul
    range(0xff01, 0xff5e), // Fullwidth ASCII
    range(0x12000, 0x12399), // Cuneiform, whose codes start like Ethiopic ones
    range(0x1f300, 0x1f5ff), // Emoji
    range(0x20000, 0x2a6df), // Han, outside the BMP
  )

  /** Different names made of the same few characters, so that many of them are almost the same. */
  val names: Gen[List[String]] = for
    alphabet <- Gen.choose(2, 5).flatMap(Gen.listOfN(_, character))
    size <- Gen.choose(1, 12)
    names <- Gen.listOfN(size, Gen.choose(1, 5).flatMap(Gen.listOfN(_, Gen.oneOf(alphabet))))
  yield names.map(_.mkString).distinct

  val name: Gen[String] = names.map(_.head)

  /** The name without what a naming style can change: separators and the case of ASCII letters.
    * Names that differ in more than that must not clash. A name of only separators is kept.
    */
  def letters(name: String): String = {
    val kept = name.filter(c =>
      if c < 0x80 then c.isLetterOrDigit else c > 0xa0 && !(c >= 0x2000 && c <= 0x206f),
    ).map(c => if c < 0x80 then c.toLower else c)
    if kept.isEmpty then name else kept
  }

  /** Shrinking a list of names could make them equal. */
  given noShrink: Shrink[List[String]] = Shrink.shrinkAny
}
