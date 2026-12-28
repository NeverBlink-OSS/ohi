package eu.neverblink.linkml.schemaview

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

class CaseSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  def checkRoundTrip(base: String, rename: String => String): Unit = {
    val tf = rename(base)
    Case.base(tf) shouldBe base
  }

  "Case" should {
    "convert to base" in {
      Case.base("") shouldBe ""
      Case.base("abc") shouldBe "abc"
      Case.base("abc_def") shouldBe "abc_def"
      Case.base("abc_def1") shouldBe "abc_def1"
      Case.base("abc_def_1") shouldBe "abc_def1"
      Case.base("abc def") shouldBe "abc_def"
      Case.base("AbcDef") shouldBe "abc_def"
      Case.base("abcDef") shouldBe "abc_def"
      Case.base("abcDef_1") shouldBe "abc_def1"
      Case.base("abc-def") shouldBe "abc_def"
      Case.base("abc-def-1") shouldBe "abc_def1"
      Case.base("abc-def-v1") shouldBe "abc_def_v1"
      Case.base("ABC_DEF") shouldBe "abc_def"
      Case.base("ABC-DEF") shouldBe "abc_def"
      Case.base("ABC DEF") shouldBe "abc_def"
      Case.base("iName") shouldBe "i_name"
      Case.base("IName") shouldBe "i_name"

      // falling edge
      Case.base("HTTPHandler") shouldBe "http_handler"
      // rising edge
      Case.base("httpHandler") shouldBe "http_handler"
      Case.base("HandlerHTTP") shouldBe "handler_http"
      // both edges
      Case.base("HandlerHTTPSpecial") shouldBe "handler_http_special"
      Case.base("VoIP_MODE") shouldBe "vo_ip_mode"

      // leading separator stripped
      Case.base("_lead") shouldBe "lead"
      Case.base("[][]lead") shouldBe "lead"
      // trailing separator stripped
      Case.base("trail_") shouldBe "trail"
      Case.base("trail[][]") shouldBe "trail"
      // non-standard separators replaced and folded
      Case.base("abc->def") shouldBe "abc_def"
      // numbers allowed
      Case.base("123") shouldBe "123"
      // letters and digits stay together
      Case.base("neo4j") shouldBe "neo4j"
      Case.base("Neo4jOntology") shouldBe "neo4j_ontology"
      Case.base("NEO4J_ONTOLOGY") shouldBe "neo4j_ontology"
      Case.base("is11am") shouldBe "is11am"
      Case.base("Int32Array") shouldBe "int32_array"
      Case.base("HTTP2Server") shouldBe "http2_server"
      Case.base("Type4bIEC") shouldBe "type4b_iec"
      // a number joins the word before it only if that ends in a letter
      Case.base("CWE_440") shouldBe "cwe440"
      Case.base("line_1Ab") shouldBe "line1_ab"
      Case.base("line_1a") shouldBe "line_1a"
      Case.base("x86_64") shouldBe "x86_64"
      Case.base("1_2") shouldBe "1_2"
      // screaming snake not split
      Case.base("SCREAMING_SNAKE") shouldBe "screaming_snake"
      // non-ASCII replaced
      Case.base("snake🐍case") shouldBe "snake_case"
      Case.base("oto🪲chrabąszcz") shouldBe "oto_chrab_szcz"
      // results in empty name
      Case.base("!") shouldBe ""
      Case.base("żółć") shouldBe ""
    }

    "allow only printable ASCII" in {
      Case.isAllowedAscii(' ') shouldBe true
      Case.isAllowedAscii('a') shouldBe true
      Case.isAllowedAscii('~') shouldBe true
      Case.isAllowedAscii('\t') shouldBe false
      Case.isAllowedAscii('\u007f') shouldBe false
      Case.isAllowedAscii('ą') shouldBe false
      Case.isAllowedAscii("🐍".head) shouldBe false
    }

    "convert base to pascal" in {
      val f = (base: String) => Case.baseToPascal(BaseName.unchecked(base))
      f("abc_def") shouldBe "AbcDef"
      f("abc") shouldBe "Abc"
      f("123") shouldBe "123"
      f("123_abc") shouldBe "123Abc"
      f("def123") shouldBe "Def123"
      f("abc_4b_def") shouldBe "Abc_4bDef"
    }

    "convert base to camel" in {
      val f = (base: String) => Case.baseToCamel(BaseName.unchecked(base))
      f("abc_def") shouldBe "abcDef"
      f("abc") shouldBe "abc"
      f("123") shouldBe "123"
      f("123_abc") shouldBe "123Abc"
      f("def123") shouldBe "def123"
      f("abc_4b_def") shouldBe "abc_4bDef"
    }

    "convert base to screaming snake" in {
      val f = (base: String) => Case.baseToScreamingSnake(BaseName.unchecked(base))
      f("abc_def") shouldBe "ABC_DEF"
      f("abc") shouldBe "ABC"
      f("123") shouldBe "123"
      f("123_abc") shouldBe "123_ABC"
      f("def123") shouldBe "DEF123"
      f("abc_4b_def") shouldBe "ABC_4B_DEF"
    }

    "round trip base via pascal" in {
      val f = (base: String) => Case.baseToPascal(BaseName.unchecked(base))
      checkRoundTrip("abc_def", f)
      checkRoundTrip("abc", f)
      checkRoundTrip("123", f)
      checkRoundTrip("123_abc", f)
      checkRoundTrip("def123", f)
      checkRoundTrip("abc_4b_def", f)
    }

    "round trip base via camel" in {
      val f = (base: String) => Case.baseToCamel(BaseName.unchecked(base))
      checkRoundTrip("abc_def", f)
      checkRoundTrip("abc", f)
      checkRoundTrip("123", f)
      checkRoundTrip("123_abc", f)
      checkRoundTrip("def123", f)
      checkRoundTrip("abc_4b_def", f)
    }

    "round trip base via screaming snake" in {
      val f = (base: String) => Case.baseToScreamingSnake(BaseName.unchecked(base))
      checkRoundTrip("abc_def", f)
      checkRoundTrip("abc", f)
      checkRoundTrip("123", f)
      checkRoundTrip("123_abc", f)
      checkRoundTrip("def123", f)
      checkRoundTrip("abc_4b_def", f)
    }

    "round trip base via itself" in {
      val f = Case.base
      checkRoundTrip("abc_def", f)
      checkRoundTrip("abc", f)
      checkRoundTrip("123", f)
      checkRoundTrip("123_abc", f)
      checkRoundTrip("def123", f)
      checkRoundTrip("abc_4b_def", f)
    }
  }
}
