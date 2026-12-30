package millbuild

import mill.*
import mill.api.TaskCtx

/** A module that is an npm project of its own, with its `package.json` in its [[moduleDir]], like
  * the playground (`ui`) and the docs sites. Requires Node.js and npm on the PATH.
  */
trait NpmModule extends Module {

  /** npm, from the PATH of the shell that runs `./mill`. */
  def npmTool: T[Tool] = Task.Input { Tools.npm }

  /** Environment variables for the npm scripts of this module, like the paths of Mill outputs that
    * they need. [[runNpm]] passes them to every script.
    */
  def npmEnv: T[Map[String, String]] = Task { Map.empty[String, String] }

  /** Install the npm dependencies with `npm ci` when they are missing, or older than
    * `package-lock.json`.
    */
  def npmInstall(npm: Tool)(using TaskCtx.Env): Unit = {
    // npm writes this file on every install
    val installed = moduleDir / "node_modules" / ".package-lock.json"
    val lockFile = moduleDir / "package-lock.json"
    if !os.exists(installed) || os.mtime(lockFile) > os.mtime(installed) then
      npm.call("ci", cwd = moduleDir, stdout = os.Inherit, stderr = os.Inherit)
  }

  /** Work to do before the npm scripts of this module run, like copying files into it. [[runNpm]]
    * calls it after installing the dependencies.
    */
  def beforeNpm(): Unit = ()

  /** Run npm scripts of this module, one after the other, with [[npmEnv]], after installing its
    * dependencies if needed and calling [[beforeNpm]]. Call it from a command, like
    * `runNpm("build", "preview")()`.
    *
    * Mill runs the tasks that a command uses before the command's own code, and may run them at the
    * same time. So pass all the scripts of a command in one call, rather than calling it once per
    * script, and do any other work they need first in [[beforeNpm]], not in the command.
    */
  def runNpm(scripts: String*): Task[Unit] = Task.Anon {
    val env = npmEnv()
    val npm = npmTool()
    npmInstall(npm)
    beforeNpm()
    for script <- scripts do
      npm.call(
        ("run", script),
        cwd = moduleDir,
        env = env,
        stdout = os.Inherit,
        stderr = os.Inherit,
      )
  }

  /** Run any npm script of this module, like `./mill ui.npm test:browser`. */
  def npm(@mainargs.arg(positional = true) script: String) = Task.Command() {
    runNpm(script)()
  }
}
