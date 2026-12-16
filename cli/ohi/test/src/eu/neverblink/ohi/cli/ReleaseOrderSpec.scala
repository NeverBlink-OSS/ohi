package eu.neverblink.ohi.cli

import eu.neverblink.linkml.runtime.{LinkmlDateTime, Uri}
import eu.neverblink.ohi.model.generated.{Agent, SearchHit}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class ReleaseOrderSpec extends AnyWordSpec, Matchers {
  private def release(
      version: String,
      previous: Option[String] = None,
      original: Option[String] = None,
      day: Int = 1,
  ): SearchHit =
    SearchHit(
      baseUrl = Uri(s"https://example.org/release/$version/"),
      description = "Synthetic release",
      formats = Seq.empty,
      keywords = Seq.empty,
      licenses = Seq.empty,
      name = "example",
      namespace = "test",
      authors = Seq(Agent(name = "Example author")),
      publishers = Seq(Agent(name = "Example publisher")),
      originalSources = Seq(Uri("https://example.org/source/")),
      publishedAt = LinkmlDateTime(f"2026-10-$day%02dT00:00:00Z"),
      title = "Example ontology",
      version = version,
      originalVersion = original,
      previous = previous,
    )

  private def versions(releases: Seq[SearchHit], latest: Option[String] = None) =
    ReleaseOrder.newestFirst(releases, latest).map(_.version)

  "ReleaseOrder.newestFirst" should {
    "follow previous, not the labels" in {
      versions(Seq(release("10.0"), release("2.0", previous = Some("10.0")))) shouldBe Seq(
        "2.0",
        "10.0",
      )
    }

    "keep the revisions of a version together, the newest published first" in {
      val releases = Seq(
        release("1.0", day = 1),
        release("2.0", previous = Some("1.0"), day = 2),
        release("1.0-revision-b", original = Some("1.0"), day = 4),
        release("1.0-revision-a", original = Some("1.0"), day = 3),
      )
      versions(releases) shouldBe Seq("2.0", "1.0-revision-b", "1.0-revision-a", "1.0")
    }

    "put versions without previous after the chain, the newest published first" in {
      val releases = Seq(
        release("old", day = 2),
        release("older", day = 1),
        release("a", day = 3),
        release("b", previous = Some("a"), day = 4),
      )
      versions(releases, latest = Some("b")) shouldBe Seq("b", "a", "old", "older")
    }

    "list a branch of the chain as a chain of its own, the newest published first" in {
      val releases = Seq(
        release("a", day = 1),
        release("b", previous = Some("a"), day = 2),
        release("c", previous = Some("a"), day = 3),
      )
      versions(releases) shouldBe Seq("c", "a", "b")
    }

    "take previous from a revision when the release it revises has none" in {
      val releases = Seq(
        release("1.0", day = 1),
        release("0.5", day = 2),
        release("2.0", day = 3),
        release("2.0-revision-a", previous = Some("1.0"), original = Some("2.0"), day = 4),
      )
      versions(releases) shouldBe Seq("2.0-revision-a", "2.0", "1.0", "0.5")
    }

    "start at the latest version" in {
      val releases = Seq(release("x", day = 5), release("y", day = 1))
      versions(releases, latest = Some("y")) shouldBe Seq("y", "x")
    }
  }
}
