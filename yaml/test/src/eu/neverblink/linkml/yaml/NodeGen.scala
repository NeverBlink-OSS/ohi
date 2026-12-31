package eu.neverblink.linkml.yaml

import org.scalacheck.Gen
import eu.neverblink.yaml.Yaml

/** Random YAML nodes, with strings that are hard to write. */
object NodeGen {

  private val tricky = Gen.oneOf(
    "",
    " ",
    "a",
    "a b",
    "a: b",
    "a #b",
    "-",
    "- a",
    "-1",
    "+1",
    "0x1F",
    "0o7",
    "1.5",
    ".5",
    ".inf",
    "-.inf",
    ".nan",
    "true",
    "False",
    "null",
    "~",
    "?",
    "? a",
    ":",
    "a:",
    "#",
    "&a",
    "*a",
    "!a",
    "|",
    ">",
    "'",
    "\"",
    "%",
    "@",
    "`",
    "[",
    "{",
    ",",
    "a\nb",
    "a\tb",
    "\u0001",
    "\u0085",
    '\uFFFE'.toString,
    "Привіт",
    "★🎸",
    "a\\b",
    "a\"b",
    " a",
    "a ",
  )

  private val text = Gen.frequency(3 -> tricky, 1 -> Gen.asciiStr, 1 -> Gen.alphaNumStr)

  val scalar: Gen[Yaml] = Gen.oneOf(
    text.map(Yaml.string),
    text.map(Yaml.Scalar.ofPlain),
    Gen.const(Yaml.nullValue),
  )

  def node(depth: Int): Gen[Yaml] =
    if (depth == 0) scalar
    else
      Gen.frequency(
        2 -> scalar,
        1 -> Gen.listOfN(3, node(depth - 1)).flatMap(ns =>
          Gen.choose(0, 3).map(n => Yaml.Sequence.from(ns.take(n))),
        ),
        2 -> mapping(depth),
      )

  def mapping(depth: Int): Gen[Yaml] =
    Gen.choose(0, 3).flatMap(n => Gen.listOfN(n, Gen.zip(text, node(depth - 1))))
      .map(Yaml.Mapping.from(_))
}
