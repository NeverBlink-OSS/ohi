package millbuild

/** Checks that the build starts processes only through the [[ToolboxModule]] tools, with
  * [[Tool.call]], so that every program is looked up on the PATH of the shell that runs `./mill`.
  *
  * Searches the `.mill` files and `mill-build/src` for `os.call`, `os.proc` and `os.spawn`, outside
  * comments. A line that must use one anyway says so with a `// toolbox: ok` comment.
  */
object ToolboxCheck {

  private val processCall = """\bos\s*\.\s*(call|proc|spawn)\b""".r

  private val allowed = "// toolbox: ok"

  /** Folders that hold no build files of this repository: outputs, dependencies, and the hidden
    * folders, which may hold other worktrees.
    */
  private val skipped = Set("out", "node_modules", "target", "dist")

  def check(repoRoot: os.Path): Unit = {
    val files = buildFiles(repoRoot)
    val found = for {
      file <- files
      (line, number) <- os.read.lines(file).zipWithIndex
      if !isComment(line) && !line.contains(allowed) && processCall.findFirstIn(line).isDefined
    } yield s"${file.relativeTo(repoRoot)}:${number + 1}: ${line.trim}"

    if found.nonEmpty then {
      println("Processes started without the toolbox:")
      found.foreach(f => println(s"  $f"))
      throw new Exception(
        "Run programs with a tool of build.toolbox, like `build.toolbox.git().call(...)`, so " +
          "that they are found on the PATH of the shell that runs ./mill. See " +
          "mill-build/src/Toolbox.scala.",
      )
    }
    println(s"toolbox: ${files.size} build files, no processes started without it")
  }

  private def buildFiles(repoRoot: os.Path): Seq[os.Path] = {
    val millFiles = os.walk(
      repoRoot,
      skip = path => os.isDir(path) && (skipped(path.last) || path.last.startsWith(".")),
    ).filter(path => path.ext == "mill" && os.isFile(path))
    val sources = repoRoot / "mill-build" / "src"
    val scalaFiles =
      if os.isDir(sources) then os.walk(sources).filter(path => path.ext == "scala") else Nil
    (millFiles ++ scalaFiles).sorted
  }

  private def isComment(line: String): Boolean = {
    val trimmed = line.trim
    trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
  }
}
