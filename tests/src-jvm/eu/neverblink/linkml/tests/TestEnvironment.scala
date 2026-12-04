package eu.neverblink.linkml.tests

import org.scalatest.Assertions

/** For tests that need something from outside the build, like a compiler, a downloaded corpus or a
  * path that Mill passes in an environment variable.
  */
object TestEnvironment {

  /** Whether the tests run in CI, which sets `CI`. */
  val inCi: Boolean = Option(System.getenv("CI")).exists(_.nonEmpty)

  /** Stops the test because something it needs is missing. On a developer's machine, where it may
    * not be set up, the test is cancelled. In CI, where it always should be, the test fails.
    *
    * @param message
    *   what is missing, and how to set it up
    */
  def missing(message: String): Nothing =
    if inCi then Assertions.fail(message) else Assertions.cancel(message)
}
