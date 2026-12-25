package eu.neverblink.linkml.rdf.codec

import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.*
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

/** How single values become RDF terms and back. The catalogue tests check whole objects. */
class RdfDataSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {

  private val context =
    RdfContext(Seq("ex" -> "https://example.org/"), Some("https://example.org/data/file"))
  private val s = Iri("https://example.org/s")
  private val p = Iri("https://example.org/p")

  private def reader(values: Node*): RdfDataReader =
    RdfDataReader(Graph(values.map(Triple(s, p, _)).toVector), context)

  private val in = reader()
  private val out = RdfDataWriter(CollectingRdfSink(), context)

  "An identifier" should {
    "be resolved against the base" in {
      out.resolved("shelf/1") shouldBe Iri("https://example.org/data/shelf/1")
      out.resolved("42") shouldBe Iri("https://example.org/data/42")
      out.resolved("a b%") shouldBe Iri("https://example.org/data/a%20b%25")
      out.resolved("urn:isbn:1") shouldBe Iri("urn:isbn:1")
    }

    "read back as itself, or fail to be written" in {
      forAll { (id: String) =>
        // A surrogate without its partner has no UTF-8 form
        whenever(new String(id.getBytes("UTF-8"), "UTF-8") == id) {
          try in.relative(out.resolved(id)) shouldBe id
          catch { case _: RdfEncodeError => }
        }
      }
    }

    "fail if its IRI stands for another identifier" in {
      for id <- Seq("a/../b", "/x", "https://example.org/data/x", "note: with spaces") do
        withClue(id)(an[RdfEncodeError] should be thrownBy out.resolved(id))
    }

    "need a base" in {
      val noBase = RdfDataWriter(CollectingRdfSink(), RdfContext())
      an[RdfEncodeError] should be thrownBy noBase.resolved("x")
      noBase.resolved("urn:x") shouldBe Iri("urn:x")
    }

    "keep any text after an implicit prefix" in {
      forAll { (id: String) =>
        whenever(new String(id.getBytes("UTF-8"), "UTF-8") == id) {
          in.prefixed("https://example.org/", out.prefixed("https://example.org/", id)) shouldBe id
        }
      }
    }
  }

  "A CURIE" should {
    "be expanded and compacted" in {
      out.curie("ex:a") shouldBe Iri("https://example.org/a")
      in.curie(Iri("https://example.org/a")) shouldBe "ex:a"
      out.uriOrCurie("ex:a") shouldBe Iri("https://example.org/a")
      out.uriOrCurie("urn:a") shouldBe Iri("urn:a")
    }

    "need a declared prefix" in {
      an[RdfEncodeError] should be thrownBy out.curie("other:a")
      an[RdfDecodeError] should be thrownBy in.curie(Iri("https://other.org/a"))
    }
  }

  "A number" should {
    val double = XmlSchema.double
    "have its XSD form" in {
      RdfDataWriter.floating(Double.PositiveInfinity, "Infinity") shouldBe "INF"
      RdfDataWriter.floating(Double.NegativeInfinity, "-Infinity") shouldBe "-INF"
      RdfDataWriter.floating(Double.NaN, "NaN") shouldBe "NaN"
      in.double(Literal("INF", double), double) shouldBe Double.PositiveInfinity
      in.double(Literal("-INF", double), double) shouldBe Double.NegativeInfinity
      in.double(Literal("NaN", double), double).isNaN shouldBe true
      in.double(Literal("1.5E3", double), double) shouldBe 1500.0
      for text <- Seq("Infinity", "1f", "0x1p3", "") do
        withClue(text)(
          an[RdfDecodeError] should be thrownBy in.double(Literal(text, double), double),
        )
    }

    "read back as itself" in {
      forAll { (x: Double) =>
        in.double(Literal(RdfDataWriter.floating(x, x.toString), double), double) shouldBe x
      }
    }

    "have the expected datatype and range" in {
      val integer = XmlSchema.integer
      in.int(Literal("-7", integer), integer) shouldBe -7
      an[RdfDecodeError] should be thrownBy in.int(Literal("7"), integer)
      an[RdfDecodeError] should be thrownBy in.int(Literal("3000000000", integer), integer)
      an[RdfDecodeError] should be thrownBy
        in.decimal(Literal("1E3", XmlSchema.decimal), XmlSchema.decimal)
    }
  }

  "Localized text" should {
    val en = LanguageLiteral("tale", "en")
    val de = LanguageLiteral("Geschichte", "de")

    "be grouped into texts whose languages differ" in {
      reader(Literal("novel"), en, de, LanguageLiteral("story", "en")).manyTexts(
        s,
        p,
        false,
      ) shouldBe
        Seq(
          PlainText("novel"),
          MultilingualText(Map("en" -> "tale", "de" -> "Geschichte")),
          MultilingualText(Map("en" -> "story")),
        )
    }

    "be one text in a slot with one value" in {
      reader(en, de).oneText(s, p) shouldBe
        MultilingualText(Map("en" -> "tale", "de" -> "Geschichte"))
      an[RdfDecodeError] should be thrownBy reader(Literal("novel"), en).oneText(s, p)
      an[RdfDecodeError] should be thrownBy reader().oneText(s, p)
    }
  }

  "A linkml:Any value" should {
    "be a string, or an object as JSON" in {
      out.any(LinkmlAny.text("yes")) shouldBe Literal("yes")
      out.any(LinkmlAny("a: 1\nb: [x, true]\n")) shouldBe Literal(
        "{\"a\": 1, \"b\": [\"x\", true]}",
      )
      for text <- Seq("plain", "true", "12", "{\"a\": 1}", "{not json") do
        withClue(text)(out.any(in.any(Literal(text))) shouldBe Literal(text))
    }

    "not be anything else" in {
      for value <- Seq("12\n", "true\n", "[1, 2]\n") do
        withClue(value)(an[RdfEncodeError] should be thrownBy out.any(LinkmlAny(value)))
    }
  }

  "A dict" should {
    "not have two objects with one key" in {
      an[RdfDecodeError] should be thrownBy in.byKey(Seq("a", "a"))(identity)
    }
  }

  "An object" should {
    "not be inlined in itself" in {
      an[RdfDecodeError] should be thrownBy in.inside(s)(in.inside(s)(()))
    }
  }

  "An error" should {
    "say where the value is" in {
      val e = the[RdfDecodeError] thrownBy
        reader(Literal("x")).one(s, p)(n => in.int(n, XmlSchema.integer))
      e.getMessage should endWith(", in https://example.org/p of <https://example.org/s>")
    }
  }
}
