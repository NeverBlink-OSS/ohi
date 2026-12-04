package millbuild

/** Helpers for the tasks that stage the files of a package before it is built or published. */
object PackageFiles {

  /** The version in the checked-in package manifests (pyproject.toml, Cargo.toml), which the
    * package tasks replace.
    */
  val developmentVersion = "0.0.0"

  /** Replace the one `version = "0.0.0"` line of `manifest` with `version`. */
  def setVersion(manifest: os.Path, version: String): Unit = {
    val development = s"""version = "$developmentVersion""""
    val lines = os.read.lines(manifest)
    if lines.count(_ == development) != 1 then
      sys.error(s"Expected one $development line in $manifest")
    os.write.over(
      manifest,
      lines.map(line => if line == development then s"""version = "$version"""" else line)
        .mkString("", "\n", "\n"),
    )
  }

  /** A path given to a command, relative to `base` unless it is absolute. Commands pass the root
    * of the repository, `build.moduleDir`.
    */
  def argumentPath(path: String, base: os.Path): os.Path = os.Path(path, base)
}
