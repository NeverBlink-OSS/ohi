package millbuild

import mill.*
import mill.scalanativelib.ScalaNativeModule

/** Scala Native with the clang and clang++ of the toolbox. Scala Native's own lookup reads the PATH
  * of the Mill daemon, and Mill keeps what it found, so a clang installed or upgraded later is not
  * seen. These are looked up again on every run.
  */
trait NativeToolchain extends ScalaNativeModule {
  def clangTool: T[Tool] = Task.Input { Tools.clang }

  def clangPPTool: T[Tool] = Task.Input { Tools.clangPP }

  override def nativeClang = Task { PathRef(clangTool().path, quick = true) }

  override def nativeClangPP = Task { PathRef(clangPPTool().path, quick = true) }
}
