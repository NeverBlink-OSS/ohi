package eu.neverblink.linkml.proto

import generated.proto.{Case, CatalogueCases}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.util.Base64

/** Runs the protobuf codecs of the catalogue's classes on this platform: the JVM, Scala.js or Scala
  * Native. The cases come from the generator tests on the JVM, which check them against
  * protobuf-java; see `WriteCatalogueSources` there.
  */
class CatalogueSpec extends AnyWordSpec, Matchers {

  private def bytes(b64: String): Array[Byte] = Base64.getDecoder.decode(b64)

  /** Checks a valid document: the codec reads it, writes the JVM's bytes and reads them back. */
  private def checkValid[A](c: Case[A], encoded: String): Unit = {
    val value = c.codec.decode(bytes(c.bytes))
    c.yaml.foreach(y => withClue("The YAML codec reads: ")(y(c.json) shouldBe value))
    val written = c.codec.encode(value)
    withClue("The bytes differ from the JVM's: ")(
      Base64.getEncoder.encodeToString(written) shouldBe encoded,
    )
    c.codec.decode(written) shouldBe value
  }

  "The protobuf codecs" should {
    "have cases" in {
      CatalogueCases.all.size should be > 100
    }
    for c <- CatalogueCases.all do
      c.encoded match {
        case Some(encoded) =>
          s"read and write valid document '${c.document}' of model '${c.model}'" in {
            checkValid(c, encoded)
          }
        case None =>
          s"reject invalid document '${c.document}' of model '${c.model}'" in {
            an[ProtoDecodeError] should be thrownBy c.codec.decode(bytes(c.bytes))
          }
      }
  }
}
