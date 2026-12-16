package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.BenchmarkCorpus
import eu.neverblink.linkml.generator.importwarnings.{NonShaclRdf, UnreadShacl}
import eu.neverblink.linkml.generator.options.{RdfFormat, ShaclImporterOptions}
import org.eclipse.rdf4j.rio.RDFFormat
import org.eclipse.rdf4j.sail.shacl.ShaclValidator
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.charset.StandardCharsets.UTF_8

/** Imports the real-world SHACL shapes in the `shacl` folder of linkml-benchmark-schemas. */
class ShaclCorpusSpec extends AnyWordSpec, Matchers {
  import ShaclCorpusSpec.*

  for (name, minimumRead) <- shapes do
    s"The SHACL shapes $name" when {
      lazy val nt = text(name)
      lazy val imported = ShaclImporter().importWithWarnings(
        java.io.ByteArrayInputStream(nt.getBytes(UTF_8)),
        ShaclImporterOptions(inputFormat = RdfFormat.Nt),
      )
      lazy val view = ShaclImporter().load(imported.schema) match {
        case Right(sv) => sv
        case Left(issues) => fail(s"The schema does not load: $issues")
      }

      "imported" should {
        "give a schema without validation problems" in {
          val problems = view.validationProblems
          if problems.nonEmpty then fail(problems.take(10).mkString("\n"))
        }

        s"read at least $minimumRead% of the triples" in {
          val triples = nt.linesIterator.count(_.nonEmpty)
          val unread = imported.report.warnings.collect {
            case w: UnreadShacl => w.tripleCount
            case w: NonShaclRdf => w.tripleCount
          }.sum
          val read = 100 * (triples - unread) / triples
          info(s"Read $read% of $triples triples")
          imported.warnings.foreach(info(_))
          if read < minimumRead then fail(s"Read $read%")
        }

        "give a schema whose SHACL RDF4J reads" in {
          val ttl = ShaclGenerator(using view).serialize()
          noException should be thrownBy
            ShaclValidator.builder().withShapes(ttl, RDFFormat.TURTLE).build()
        }
      }
    }
}

object ShaclCorpusSpec {

  /** Each shapes graph with the minimum percent of its triples that the importer must read, set a
    * little below the current result. Much of the rest is `sh:message`, `sh:nodeKind` without a
    * range, and metadata about the shapes graph.
    */
  val shapes: Seq[(String, Int)] = Seq(
    "dcat-ap-3" -> 80,
    "dcat-ap-hvd" -> 88,
    "geodcat-ap-3" -> 88,
    "mobilitydcat-ap" -> 82,
    "qudt" -> 65,
    "shacl-shacl" -> 64,
    // Most of Brick is SHACL rules and annotations of tags, which LinkML has no place for
    "brick" -> 19,
  )

  /** The `shacl` folder of linkml-benchmark-schemas. */
  private val corpus = BenchmarkCorpus("`shacl` folder", "main.nt.gz", "LINKML_SHACL_CORPUS")

  /** The N-Triples of a shapes graph. Cancels the test if the corpus is missing, and fails it in
    * CI.
    */
  def text(name: String): String = corpus.text(name)
}
