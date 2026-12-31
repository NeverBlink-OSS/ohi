package eu.neverblink.linkml.cli

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Paths from the command line, and the files at them. */
private[cli] object CliPath {

  /** The absolute, normalized path of `file`. A relative `file` is relative to the current
    * directory. On Windows, a `file` that starts with a slash is on the current drive.
    */
  def absolute(file: String): Path = {
    // Not a val: the native executable would keep the directory it was built in
    val current = Path.of("").toAbsolutePath.normalize()
    val path =
      if (isOnCurrentDrive(file)) Path.of(current.getRoot.toString.take(2) + file)
      else Path.of(file)
    if (path.isAbsolute) {
      if (path.iterator.asScala.count(_.toString == "..") > path.getNameCount / 2) outsideRoot()
      path.normalize()
    } else {
      val names = relativeNames(path)
      if (names.count(_ == "..") > current.getNameCount) outsideRoot()
      current.resolve(names.mkString("/")).normalize()
    }
  }

  /** The path of the file `name` in `dir`. Fails if it is outside of `dir`. */
  def inside(dir: Path, name: String): Path = {
    val path = Path.of(name)
    require(!path.isAbsolute && !isOnCurrentDrive(name), s"$path is not a relative path")
    val names = relativeNames(path)
    val file = names.mkString("/")
    val ups = names.count(_ == "..")
    require(ups == 0, s"ups must be zero, but it is $ups in $file")
    dir.resolve(file)
  }

  /** The directory that `path` is in. Fails for the root directory. */
  def parent(path: Path): Path = {
    val dir = path.getParent
    if (dir eq null) outsideRoot() else dir
  }

  /** Makes `dir` and its parents, unless it is a directory or a link to one. */
  def makeDirectories(dir: Path): Unit =
    if (!Files.isDirectory(dir)) Files.createDirectories(dir)

  /** The regular files in `dir`, and links to them, sorted by name. */
  def filesIn(dir: Path): Seq[Path] =
    Using.resource(Files.newDirectoryStream(dir)) { files =>
      files.asScala.toSeq.sortBy(_.getFileName.toString).filter(Files.isRegularFile(_))
    }

  /** Up to `count` lines from the start of `file`. */
  def firstLines(file: Path, count: Int): Seq[String] =
    Using.resource(Files.newBufferedReader(file)) { reader =>
      Iterator.continually(reader.readLine()).takeWhile(_ ne null).take(count).toVector
    }

  /** Writes `text` to `file`, over any previous content, and makes the directories it is in. */
  def write(file: Path, text: String): Unit = {
    makeDirectories(parent(file))
    // Not Files.writeString, which fails on text with half of a surrogate pair
    Files.write(file, text.getBytes(StandardCharsets.UTF_8))
  }

  /** Whether `file` is a Windows path that starts with a slash, so it doesn't name a drive. */
  private def isOnCurrentDrive(file: String): Boolean =
    File.separatorChar == '\\' && (file.startsWith("/") || file.startsWith("\\"))

  /** The names in the relative `path`, normalized, so any `..` come first. */
  private def relativeNames(path: Path): Seq[String] =
    path.normalize().iterator.asScala.map(_.toString).filter(_.nonEmpty).toSeq

  private def outsideRoot(): Nothing =
    throw IllegalArgumentException(
      "The path created has enough ..s that it would start outside the root directory",
    )
}
