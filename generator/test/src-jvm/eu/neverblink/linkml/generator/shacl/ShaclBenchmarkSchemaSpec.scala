package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.BenchmarkSchemaSpec
import eu.neverblink.linkml.generator.importwarnings.RenamedTerm
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

/** Takes the SHACL of the real-world schemas in linkml-benchmark-schemas through the importer and
  * back, like [[ShaclRoundTripSpec]] does for the catalogue models.
  */
class ShaclBenchmarkSchemaSpec extends AnyWordSpec, Matchers {
  import ShaclRoundTripSpec.{canonical, inexpressible}
  import ShaclBenchmarkSchemaSpec.*

  for dataset <- BenchmarkSchemaSpec.datasets do
    val name = dataset.last
    s"The SHACL of the benchmark schema '$name'" when {
      lazy val sv =
        SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri((dataset / "main.yaml").toString))
      lazy val generated = ShaclGenerator(using sv).serializeWithWarnings()
      lazy val ttl = generated.document
      lazy val imported =
        ShaclImporter().importWithWarnings(ByteArrayInputStream(ttl.getBytes(UTF_8)))
      lazy val reimported = ShaclImporter().load(imported.schema) match {
        case Right(view) => view
        case Left(issues) => fail(s"The schema does not load: $issues")
      }

      "imported" should {
        "be read in full" in {
          skip.get((name, "read")).foreach(cancel(_))
          inexpressible(generated).foreach(cancel(_))
          imported.report.warnings.filterNot(_.isInstanceOf[RenamedTerm]).map(_.detail.get) shouldBe
            empty
        }

        "give a schema without new problems" in {
          skip.get((name, "problems")).foreach(cancel(_))
          val before = sv.validationProblems.map(_.getClass).toSet
          val added = reimported.validationProblems.filterNot(p => before(p.getClass))
          if added.nonEmpty then fail(added.take(10).mkString("\n"))
        }

        // With several parents that have the same slot, the second trip can use the property shape
        // of another parent, so the shapes are compared by what they check
        "give shapes that check the same on a second trip" in {
          skip.get((name, "second trip")).foreach(cancel(_))
          inexpressible(generated).foreach(cancel(_))
          val back = ShaclGenerator(using reimported).serialize()
          val (same, all) = (canonical(ttl) intersect canonical(back), canonical(ttl))
          info(s"${same.size} of ${all.size} triples are the same")
          val (original, again) = (canonical(ttl, byContent = true), canonical(back, true))
          val missing = (original -- again).toSeq.sorted
          val extra = (again -- original).toSeq.sorted
          if missing.nonEmpty || extra.nonEmpty then
            fail((missing.take(8).map("- " + _) ++ extra.take(8).map("+ " + _)).mkString("\n"))
        }
      }
    }
}

object ShaclBenchmarkSchemaSpec {

  private val sameClassUri =
    "Several classes have the same `class_uri`, so the generator writes them as one node shape, " +
      "which becomes one class"

  private val sameSlotUri =
    "A class has several slots with the same `slot_uri`, which become one slot with the " +
      "constraints of both"

  /** Tests of a schema that fail, by schema and test, with the reason. */
  private val skip: Map[(String, String), String] = Map(
    ("ai-atlas-nexus", "problems") -> sameClassUri,
    ("ai-atlas-nexus", "second trip") -> s"$sameClassUri. $sameSlotUri",
    ("chem-dcat-ap", "read") -> sameClassUri,
    ("chem-dcat-ap", "problems") -> sameClassUri,
    ("chem-dcat-ap", "second trip") -> sameClassUri,
    ("fluxnova-bpm", "second trip") -> sameSlotUri,
    ("nmdc_microbiome", "second trip") ->
      ("Some subclasses change the range of a slot to a class that isn't a subclass of the " +
        "inherited range. SHACL checks both ranges, so the importer keeps both, with `all_of`"),
  )
}
