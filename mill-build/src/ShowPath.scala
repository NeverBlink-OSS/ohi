// In a package under `mill`, so that it can call Logger.withRedirectOutToErr, which is
// private[mill]. That is how `show` keeps the output of the tasks it runs off stdout. If a Mill
// upgrade changes it, this stops compiling: see MainModule.show0 in Mill for what replaced it.
package mill.ohibuild

import mill.api.{Evaluator, Logger, PathRef, Result, SelectMode}

/** Runs a task and returns the file or folder it returns, for `./mill showPath`. */
object ShowPath {

  /** Run the task in `args`, its name and then its arguments, with its output on stderr, and
    * return the path that it returns.
    */
  def apply(ev: Evaluator, args: Seq[String], log: Logger): Result[os.Path] =
    ev.withBaseLogger(log.withRedirectOutToErr().asInstanceOf[Logger])
      .evaluate(args, SelectMode.Separated)
      .flatMap(_.values)
      .flatMap {
        case Seq(ref: PathRef) => Result.Success(ref.path)
        case Seq(path: os.Path) => Result.Success(path)
        case values =>
          Result.Failure(s"Expected ${args.mkString(" ")} to return one path, got $values")
      }
}
