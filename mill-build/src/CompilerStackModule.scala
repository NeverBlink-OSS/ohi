package millbuild

import mill.*
import mill.javalib.JavaModule

/** Gives the compiler a larger thread stack.
  *
  * Every module compiles with its own JDK (`jvmVersion`), not the one Mill runs on, so Mill
  * compiles in a separate JVM, the zinc worker. That JVM doesn't get `mill-jvm-opts`, so its
  * compiler threads had the default 1 MB stack, and scalac overflowed it now and then on a deep
  * tree, such as `metamodel.js` in the PrepJSInterop phase of Scala.js. Mill starts that JVM with
  * the `-J` options of `javacOptions`.
  *
  * Mill starts one worker JVM for each set of options, so every module must end up with the same
  * ones: a test module gets its outer module's `javacOptions` and mixes this in again, so options
  * already there are not added twice.
  */
trait CompilerStackModule extends JavaModule {
  override def javacOptions = Task {
    val options = super.javacOptions()
    options ++ CompilerStackModule.options.filterNot(options.contains)
  }
}

object CompilerStackModule {

  /** 16 MB, 16 times the default. Not Mill's own 256 MB: with that, compiling metamodel.js took
    * minutes instead of seconds.
    */
  val options = Seq("-J-Xss16m")
}
