package millbuild

import mill.*
import mill.scalanativelib.ScalaNativeModule

/** Builds without multithreading, like the shared library (see `nativelib`). Test modules don't
  * take this from their outer module, so each mixes it in. With multithreading, the test binaries
  * of Scala Native 0.5.14 crash with SIGSEGV.
  */
trait SingleThreadedNative extends ScalaNativeModule {
  override def nativeMultithreading: T[Option[Boolean]] = Task { Some(false) }
}
