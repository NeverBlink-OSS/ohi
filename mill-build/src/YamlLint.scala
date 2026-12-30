package millbuild

import mill.api.TaskCtx

/** Runs https://github.com/adrienverge/yamllint with the rules in `.yamllint.yaml`.
  */
object YamlLint {
  val version = "1.38.0"

  /** @param git
    *   lists the YAML files when `files` is empty
    * @param python
    *   an interpreter with yamllint installed
    * @param files
    *   list of files to check, relative to `repoRoot`. When empty, every YAML file in the
    *   repository.
    */
  def run(repoRoot: os.Path, git: Tool, python: Tool, files: Seq[String])(using
      TaskCtx.Env,
  ): Unit = {
    val toCheck = if files.nonEmpty then files else allYamlFiles(repoRoot, git)
    val result = python.call(
      Seq("-m", "yamllint", "--strict", "--config-file", ".yamllint.yaml") ++
        toCheck,
      cwd = repoRoot,
      stdout = os.Inherit,
      stderr = os.Inherit,
      check = false,
    )
    if result.exitCode != 0 then throw new Exception("yamllint found problems")
    println(s"yamllint: ${toCheck.size} files OK")
  }

  /** Tracked files and new files git doesn't ignore, so out/, .venv/ and node_modules/ are skipped.
    * Files deleted in the working tree are still listed by git, hence the `exists` check.
    */
  private def allYamlFiles(repoRoot: os.Path, git: Tool)(using TaskCtx.Env): Seq[String] =
    git.call(
      ("ls-files", "--cached", "--others", "--exclude-standard", "--", "*.yml", "*.yaml"),
      cwd = repoRoot,
    ).out.lines().filter(file => os.exists(repoRoot / os.RelPath(file)))
}
