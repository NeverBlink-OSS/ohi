package eu.neverblink.linkml.rdf.codec

import eu.neverblink.linkml.rdf.io.StringSink
import eu.neverblink.linkml.rdf.{Graph, TurtleParser, TurtleWriter}
import generated.rdf.{Case, CatalogueCases}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Runs the RDF codecs of the catalogue's classes on this platform: the JVM, Scala.js or Scala
  * Native. The cases come from the generator tests on the JVM; see `WriteRdfCatalogueSources`
  * there.
  */
class CatalogueSpec extends AnyWordSpec, Matchers {

  private def decode[A](codec: RdfCodec[A], turtle: String): A = {
    val graph = Graph.Builder()
    TurtleParser.parse(turtle, graph, Some(CatalogueCases.base))
    codec.decode(graph.result(), codec.context.copy(base = Some(CatalogueCases.base)))
  }

  private def encode[A](codec: RdfCodec[A], value: A): String = {
    val out = StringSink()
    codec.encode(value, TurtleWriter(out), codec.context.copy(base = Some(CatalogueCases.base)))
    out.result
  }

  /** Checks a valid instance: the codec reads it, and writes what the JVM does. */
  private def checkValid[A](c: Case[A], written: String): Unit = {
    val value = decode(c.codec, c.turtle)
    decode(c.codec, written) shouldBe value
    // Scala.js writes the float 1.0 as `1`
    if c.model != "constraints" then encode(c.codec, value) shouldBe written
    decode(c.codec, encode(c.codec, value)) shouldBe value
  }

  "The RDF codecs" should {
    "have cases" in {
      CatalogueCases.all.size should be > 100
    }
    for c <- CatalogueCases.all do
      c.written match {
        case Some(written) =>
          s"read and write the valid instance '${c.instance}' of the model '${c.model}'" in {
            checkValid(c, written)
          }
        case None =>
          s"reject the invalid instance '${c.instance}' of the model '${c.model}'" in {
            an[RdfDecodeError] should be thrownBy decode(c.codec, c.turtle)
          }
      }
  }
}
