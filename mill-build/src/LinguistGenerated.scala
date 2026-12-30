package millbuild

import java.nio.charset.StandardCharsets.UTF_8

import mill.api.TaskCtx

/** Checks that `.gitattributes` marks exactly the generated files as `linguist-generated`, so
  * GitHub collapses them in pull request diffs and shows the hand-written files in full.
  *
  * A file counts as generated when one of its first [[headerLines]] lines is a comment saying "do
  * not edit", in any case. The comment has to start the line, so the generators that write these
  * comments in strings don't count. JSON has no comments, so the generated JSON files are in
  * [[generatedJson]].
  */
object LinguistGenerated {

  private val headerLines = 15

  /** Generated JSON files, relative to the repository root. */
  private val generatedJson = Seq(
    "website/src/generated/converters.json",
    "website/src/generated/examples.json",
  )

  private val marker = """(?i)\s*(//|#|/\*|\*|<!--)[^"]*do not edit.*""".r

  def check(repoRoot: os.Path, git: Tool)(using TaskCtx.Env): Unit = {
    val files = trackedFiles(repoRoot, git)
    val generated = files.filter(file => isGenerated(repoRoot / os.RelPath(file))).toSet ++
      generatedJson.filter(files.contains)
    val marked = markedFiles(repoRoot, git, files)

    val unmarked = (generated -- marked).toSeq.sorted
    val wronglyMarked = (marked -- generated).toSeq.sorted
    if unmarked.nonEmpty then
      println("Generated files not marked linguist-generated in .gitattributes:")
      unmarked.foreach(file => println(s"  $file"))
    if wronglyMarked.nonEmpty then
      println("Files marked linguist-generated in .gitattributes that are not generated:")
      wronglyMarked.foreach(file => println(s"  $file"))
    if unmarked.nonEmpty || wronglyMarked.nonEmpty then
      throw new Exception(
        "Generated files and .gitattributes don't match. See \"Hiding generated files in pull " +
          "requests\" in CONTRIBUTING.md.",
      )
    println(s"linguist-generated: ${generated.size} generated files, all marked")
  }

  /** Tracked files and new files git doesn't ignore, so a new file is checked before `git add`.
    * Files deleted in the working tree are still listed by git, hence the `isFile` check.
    */
  private def trackedFiles(repoRoot: os.Path, git: Tool)(using TaskCtx.Env): Seq[String] =
    git.call(("ls-files", "--cached", "--others", "--exclude-standard"), cwd = repoRoot)
      .out
      .lines()
      .distinct
      .filter(file => os.isFile(repoRoot / os.RelPath(file)))

  /** Reads only the start of the file, and replaces bytes that aren't UTF-8, so binary files are
    * fine too.
    */
  private def isGenerated(file: os.Path): Boolean = {
    val start = os.read.bytes(file, offset = 0, count = math.min(os.size(file), 16384).toInt)
    new String(start, UTF_8).linesIterator.take(headerLines).exists(marker.matches)
  }

  private def markedFiles(repoRoot: os.Path, git: Tool, files: Seq[String])(using
      TaskCtx.Env,
  ): Set[String] =
    git.call(
      ("check-attr", "-z", "--stdin", "linguist-generated"),
      cwd = repoRoot,
      stdin = files.map(_ + "\u0000").mkString,
    ).out
      .text()
      .split('\u0000')
      .grouped(3)
      .collect { case Array(file, _, "set") => file }
      .toSet
}
