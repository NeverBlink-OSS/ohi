package millbuild

import mill.*
import mill.api.TaskCtx

/** A program the build runs, like git, cargo or clang. The tasks of [[ToolboxModule]] find them,
  * and every external program goes through one: `checkToolbox` fails the build on a bare
  * `os.call`, `os.proc` or `os.spawn` anywhere else.
  *
  * Tools are looked up on the PATH of the shell that runs `./mill`, not on the PATH of the Mill
  * daemon, which keeps the environment it was started with. Java looks a program name up on the
  * PATH of its own process, even when given another PATH for the child, so a tool is always run
  * by its absolute path.
  *
  * Only the name, the path and the modification time of the program are kept, so that tasks built
  * with a tool run again when the tool changes, but not when the PATH changes around it.
  *
  * @param exe
  *   the absolute path of the program, if found
  * @param stamp
  *   the modification time of the program, so that upgrading it changes the tool
  * @param hint
  *   how to install it, for the message when it is missing
  */
final case class Tool(name: String, exe: Option[String], stamp: Long, hint: String)
    derives upickle.default.ReadWriter {

  def available: Boolean = exe.isDefined

  /** The program, or an exception that says how to install it. */
  def path: os.Path = exe.map(os.Path(_)).getOrElse(throw new Exception(missing))

  def missing: String = {
    val install = if hint.isEmpty then "" else s" $hint."
    s"$name is not on the PATH of the shell that runs ./mill.$install"
  }

  /** Run the tool, like `os.call`, with `args` after the program. The child gets the PATH of the
    * shell that runs `./mill`, unless `env` sets one, so that the programs it starts are found the
    * same way.
    */
  def call(
      args: os.Shellable = os.Shellable(Nil),
      cwd: os.Path = null,
      env: Map[String, String] = Map.empty,
      stdin: os.ProcessInput = os.Pipe,
      stdout: os.ProcessOutput = os.Pipe,
      stderr: os.ProcessOutput = os.Inherit,
      check: Boolean = true,
  )(using TaskCtx.Env): os.CommandResult =
    // The one place where the build may start a process. See `checkToolbox`.
    os.call( // toolbox: ok
      os.Shellable(path.toString +: args.value),
      env = Toolbox.withShellPath(env),
      cwd = cwd,
      stdin = stdin,
      stdout = stdout,
      stderr = stderr,
      check = check,
    )

  /** The same tool at another path, like the python of a virtualenv made with this python. */
  def at(program: os.Path): Tool = Tool.at(program)
}

object Tool {

  /** A program at a known path, like one that another task built. */
  def at(program: os.Path): Tool =
    Tool(program.last, Some(program.toString), Toolbox.stamp(program), "")
}

/** Finds the tools on the PATH of the shell that runs `./mill`. */
object Toolbox {

  /** The PATH of the shell that runs `./mill`. Windows does not keep the case of the name. */
  def shellPath(env: Map[String, String]): String =
    env.collectFirst { case (name, value) if name.equalsIgnoreCase("PATH") => value }.getOrElse("")

  /** `env` with the PATH of the shell that runs `./mill`, unless it sets one already. */
  def withShellPath(env: Map[String, String])(using TaskCtx.Env): Map[String, String] =
    if env.keys.exists(_.equalsIgnoreCase("PATH")) then env
    else env + ("PATH" -> shellPath(Task.env))

  /** Find `name` in `dirs`, then on the PATH of the shell that runs `./mill`. */
  def find(name: String, hint: String = "", dirs: Seq[os.Path] = Nil)(using TaskCtx.Env): Tool = {
    val onPath = shellPath(Task.env).split(java.io.File.pathSeparator).iterator
      .filter(_.nonEmpty)
      .flatMap(dir => scala.util.Try(os.Path(dir)).toOption)
    val found = (dirs.iterator ++ onPath).flatMap(dir => candidates(name).map(dir / _))
      .find(isProgram)
    Tool(name, found.map(_.toString), found.map(stamp).getOrElse(0L), hint)
  }

  /** The names `name` may have on disk: on Windows, with each of the extensions of PATHEXT. */
  private def candidates(name: String): Seq[String] =
    if !scala.util.Properties.isWin || name.contains('.') then Seq(name)
    else Seq(".exe", ".cmd", ".bat", ".com").map(name + _)

  private def isProgram(path: os.Path): Boolean =
    os.isFile(path) && (scala.util.Properties.isWin || path.toIO.canExecute)

  def stamp(program: os.Path): Long =
    if os.exists(program) then os.mtime(program) else 0L
}

/** How to find each tool of the build. [[ToolboxModule]] makes a task of each, which is what a
  * task should ask for. Helpers that run inside a task without being given the tool, like
  * [[GitVersionPublishModule]], call these directly.
  */
object Tools {
  def git(using TaskCtx.Env) = Toolbox.find("git", "Install git")

  def tar(using TaskCtx.Env) = Toolbox.find("tar")

  def bash(using TaskCtx.Env) = Toolbox.find("bash")

  def node(using TaskCtx.Env) = Toolbox.find("node", nodeHint)

  def npm(using TaskCtx.Env) = Toolbox.find("npm", nodeHint)

  /** cargo, also in `~/.cargo/bin`, where rustup puts it without adding it to the PATH. */
  def cargo(using TaskCtx.Env) = {
    val home = os.Path(System.getProperty("user.home")) / ".cargo" / "bin"
    Toolbox.find("cargo", "Install Rust with rustup: https://rustup.rs", dirs = Seq(home))
  }

  /** The C compiler: cl on Windows, with the MSVC environment set up, and cc elsewhere. */
  def cc(using TaskCtx.Env) =
    if scala.util.Properties.isWin then
      Toolbox.find("cl", "Run from a Developer prompt of Visual Studio, which puts cl on the PATH")
    else Toolbox.find("cc", ccHint)

  /** clang for Scala Native, also in `LLVM_BIN`, where Scala Native looks first. */
  def clang(using TaskCtx.Env) = Toolbox.find("clang", clangHint, llvmBin)

  def clangPP(using TaskCtx.Env) = Toolbox.find("clang++", clangHint, llvmBin)

  /** The Python of `PYTHON`, or python3 (python on Windows). For the Python packaging of
    * `nativelib`, which builds with the interpreter CI sets up, not with one Mill downloads.
    */
  def python(using TaskCtx.Env) = {
    val default = if scala.util.Properties.isWin then "python" else "python3"
    mill.Task.env.get("PYTHON") match {
      case Some(path) if path.contains('/') || path.contains('\\') =>
        Tool.at(os.Path(path, mill.api.BuildCtx.workspaceRoot))
      case named => Toolbox.find(named.getOrElse(default), "Install Python 3, or set PYTHON")
    }
  }

  def otool(using TaskCtx.Env) = Toolbox.find("otool", "Install the Xcode command line tools")

  def vhs(using TaskCtx.Env) = Toolbox.find("vhs", "See https://github.com/charmbracelet/vhs")

  def ttyd(using TaskCtx.Env) = Toolbox.find("ttyd")

  def ffmpeg(using TaskCtx.Env) = Toolbox.find("ffmpeg")

  def tmux(using TaskCtx.Env) = Toolbox.find("tmux")

  private def llvmBin(using TaskCtx.Env) = mill.Task.env.get("LLVM_BIN").map(os.Path(_)).toSeq

  private def nodeHint = "Install Node.js, which comes with npm"

  private def clangHint =
    if scala.util.Properties.isMac then "Install the Xcode command line tools"
    else if scala.util.Properties.isWin then "Install LLVM, or set LLVM_BIN"
    else "Install clang, like `apt install clang libc6-dev`, or set LLVM_BIN"

  private def ccHint =
    if scala.util.Properties.isMac then "Install the Xcode command line tools"
    else "Install a C compiler, like `apt install build-essential`"
}

/** The tools of the build, each looked up again on every run. A task that runs a tool asks for
  * it, like `build.toolbox.git().call("status")`, which makes the tool one of its inputs: when the
  * tool is upgraded, the task runs again. Helpers outside a task take the [[Tool]] as a parameter.
  */
trait ToolboxModule extends Module {
  def git = Task.Input { Tools.git }

  def tar = Task.Input { Tools.tar }

  def bash = Task.Input { Tools.bash }

  def node = Task.Input { Tools.node }

  def npm = Task.Input { Tools.npm }

  def cargo = Task.Input { Tools.cargo }

  def cc = Task.Input { Tools.cc }

  def clang = Task.Input { Tools.clang }

  def clangPP = Task.Input { Tools.clangPP }

  def python = Task.Input { Tools.python }

  def otool = Task.Input { Tools.otool }

  def vhs = Task.Input { Tools.vhs }

  def ttyd = Task.Input { Tools.ttyd }

  def ffmpeg = Task.Input { Tools.ffmpeg }

  def tmux = Task.Input { Tools.tmux }
}
