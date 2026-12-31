package eu.neverblink.linkml.cli

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.file.Path
import scala.util.Try

/** Compares [[CliPath]] with os-lib, which the CLI used before. */
class CliPathSpec extends AnyWordSpec, Matchers {

  private val ups = "../" * 40

  private val paths = Seq(
    "",
    ".",
    "..",
    "a",
    "./a//b/",
    "a/../b",
    "a/../../b",
    "../a",
    "..a/b..",
    s"${ups}a",
    "/",
    "/a/../b",
    "/../a",
    "/..",
    "/../../a",
    "/a/b/../..",
    "~/a",
    // On Windows, these name a drive or a network share
    "C:\\a\\..\\b",
    "C:/a",
    "C:a",
    "D:a\\b",
    "\\a",
    "\\\\server\\share\\a",
  )

  /** The path, or the message of the error. */
  private def result(path: => Path): Either[String, Path] =
    Try(path).toEither.left.map(_.getMessage)

  "CliPath" should {
    for path <- paths do {
      s"resolve '$path' against the current directory" in {
        result(CliPath.absolute(path)) shouldBe result(os.Path(path, os.pwd).toNIO)
      }

      s"only resolve '$path' in a directory if it stays inside" in {
        val dir = os.pwd / "dir"
        result(CliPath.inside(dir.toNIO, path)) shouldBe result((dir / os.SubPath(path)).toNIO)
      }
    }

    "write text as UTF-8, also with half of a surrogate pair" in {
      val file = os.temp.dir(prefix = "linkml-path") / "a" / "b.txt"
      val emoji = "x" + "\ud83d\ude00" * 10000
      CliPath.write(file.toNIO, emoji)
      os.read(file) shouldBe emoji
      CliPath.write(file.toNIO, "a\ud83d")
      os.read(file) shouldBe "a?"
    }

    "list files sorted by name, without folders" in {
      val dir = os.temp.dir(prefix = "linkml-path")
      Seq("b", "a", "C").foreach(name => os.write(dir / name, ""))
      os.makeDir(dir / "d")
      CliPath.filesIn(dir.toNIO).map(_.getFileName.toString) shouldBe Seq("C", "a", "b")
    }
  }
}
