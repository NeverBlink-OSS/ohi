package eu.neverblink.linkml.generator.scala

import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.interfaces.Diagnostic.ERROR
import dotty.tools.dotc.reporting.{AbstractReporter, Diagnostic}

import scala.annotation.tailrec
import scala.collection.mutable

/** Compiles many independent sets of Scala sources in one compiler run, as a run for each is much
  * slower. Each set needs its own package.
  */
object ScalaBatchCompiler {

  /** The compiler errors of each set that doesn't compile, and the class files of the others. */
  final case class Result(errors: Map[String, String], classes: os.Path)

  /** Compiles the sources of each set, by its name. The test classpath is reused, so the code is
    * checked against the real `runtime` module it depends on.
    */
  def compile(sets: Seq[(String, Iterable[(String, String)])]): Result = {
    val dir = os.temp.dir(prefix = "linkml-scala-src")
    val files = sets.zipWithIndex.map { case ((name, sources), i) =>
      name -> sources.map { (file, text) =>
        os.write(dir / i.toString / file, text, createFolders = true)
        dir / i.toString / file
      }
    }.toMap
    val setOfDir = sets.zipWithIndex.map((set, i) => s"${dir / i.toString}/" -> set._1)

    // Errors in one set can stop the compiler before the phases that would find errors in others.
    // So the others are compiled again, until a run has no errors.
    @tailrec def run(files: Map[String, Iterable[os.Path]], errors: Map[String, String]): Result = {
      val out = os.temp.dir(prefix = "linkml-scala-out")
      val reporter = ErrorsByFile()
      val args = Array(
        "-color:never",
        "-classpath",
        System.getProperty("java.class.path"),
        "-d",
        out.toString,
      ) ++
        files.values.flatten.map(_.toString)
      if files.nonEmpty then dotty.tools.dotc.Driver().process(args, reporter)
      if !reporter.hasErrors then Result(errors, out)
      else {
        val failed = reporter.errors.toSeq
          .flatMap((path, messages) =>
            setOfDir.collectFirst { case (d, set) if path.startsWith(d) => set -> messages },
          )
          .groupMapReduce(_._1)(_._2)(_ ++ _)
        // An error outside all sets fails them all, so that the loop ends
        val all =
          if failed.isEmpty then files.keys.map(_ -> reporter.errors.values.flatten.toVector).toMap
          else failed
        run(files -- all.keys, errors ++ all.map((set, messages) => set -> messages.mkString("\n")))
      }
    }
    run(files, Map.empty)
  }

  /** Collects the error messages by the path of their file, or "" without one. */
  private class ErrorsByFile extends AbstractReporter {
    val errors = mutable.LinkedHashMap.empty[String, Vector[String]]

    def doReport(dia: Diagnostic)(using Context): Unit =
      if dia.level == ERROR then {
        val path = if dia.pos.exists then dia.pos.source.file.path else ""
        errors(path) = errors.getOrElse(path, Vector.empty) :+ messageAndPos(dia)
      }
  }
}
