package eu.neverblink.linkml.generator.scaladerive

import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.interfaces.Diagnostic.ERROR
import dotty.tools.dotc.reporting.{AbstractReporter, Diagnostic}

/** Compares the cost of the walk macros over the metamodel with that of the generated walks:
  * compile time and the size of the class files.
  *
  * It compiles, in a warm compiler, against the test class path:
  *   - an empty object, as the baseline,
  *   - the macros as schemaview uses them, six `ReferenceCollector.derived` and one
  *     `MacroValidator.derived` (`macro-schemaview`), and the generated `MetaReferenceCollectors`
  *     and `MetaValidators` (`gen-schemaview`),
  *   - the `PathCollector.derived[SchemaDefinition]` macro of the tests (`macro-paths`), and the
  *     generated `MetaPathCollectors` (`gen-paths`),
  *   - all of these walks as actions for the generated `MetaWalk` (`inline`), and `MetaWalk` itself
  *     with its lambda visitor (`walk`).
  *
  * Compiled with `-Wunused:all`, but not `-Xcheck-macros`.
  *
  * Arguments: the CSV file to write, the number of timed runs. Set the system property `variants`
  * to a comma-separated list to run only those. Run it from the root of the repository:
  * `./mill generator.jvm.test.runMain eu.neverblink.linkml.generator.scaladerive.WalkCompileBench walk-bench.csv 10`.
  */
object WalkCompileBench {

  private val macroSchemaview =
    """package eu.neverblink.linkml.schemaview
      |
      |import eu.neverblink.linkml.metamodel.*
      |
      |object MacroWalks {
      |  val slotRefs: ReferenceCollector[SlotDefinition] = ReferenceCollector.derived[SlotDefinition]()
      |  val typeRefs: ReferenceCollector[TypeDefinition] = ReferenceCollector.derived[TypeDefinition]()
      |  val enumRefs: ReferenceCollector[EnumDefinition] = ReferenceCollector.derived[EnumDefinition]()
      |  val functionRefs: ReferenceCollector[FunctionDefinition] =
      |    ReferenceCollector.derived[FunctionDefinition]()
      |  val underivedClassRefs: ReferenceCollector[ClassDefinition] =
      |    ReferenceCollector.derived[ClassDefinition]("attributes")
      |  val derivedClassRefs: ReferenceCollector[ClassDefinition] =
      |    ReferenceCollector.derived[ClassDefinition]("is_a", "mixins", "slots", "attributes", "slot_usage")
      |  val schemaValidator: MacroValidator[SchemaDefinition] = MacroValidator.derived
      |}
      |""".stripMargin

  private val macroPaths =
    """package eu.neverblink.linkml.nav
      |
      |import eu.neverblink.linkml.metamodel.*
      |
      |object MacroPaths {
      |  val schemaPaths: PathCollector[SchemaDefinition] = PathCollector.derived[SchemaDefinition]
      |}
      |""".stripMargin

  def main(args: Array[String]): Unit = {
    val csv = os.Path(args(0), os.pwd)
    val runs = args(1).toInt
    require(runs >= 1, s"The number of timed runs must be at least 1, not $runs")
    def source(path: String) = os.Path(path, os.pwd).last -> os.read(os.Path(path, os.pwd))
    val variants = Seq(
      "baseline" -> Seq("Empty.scala" -> "package bench\n\nobject Empty\n"),
      "macro-schemaview" -> Seq("MacroWalks.scala" -> macroSchemaview),
      "gen-schemaview" -> Seq(
        source(
          "generator/test/src-jvm/eu/neverblink/linkml/schemaview/MetaReferenceCollectors.scala",
        ),
        source("generator/test/src-jvm/eu/neverblink/linkml/schemaview/MetaValidators.scala"),
      ),
      "macro-paths" -> Seq("MacroPaths.scala" -> macroPaths),
      "gen-paths" ->
        Seq(source("generator/test/src-jvm/eu/neverblink/linkml/nav/MetaPathCollectors.scala")),
      "inline" ->
        Seq(source("generator/test/src-jvm/eu/neverblink/linkml/schemaview/InlineWalks.scala")),
      "walk" -> Seq("MetaValueKinds.scala", "MetaWalk.scala", "MetaVisitor.scala").map { f =>
        source(s"generator/test/src-jvm/eu/neverblink/linkml/metamodel/$f")
      },
    )
    os.write.over(csv, "variant,median_ms,min_ms,class_files,class_bytes,tasty_bytes\n")
    val only = sys.props.get("variants").map(_.split(',').toSet)
    for ((variant, files) <- variants if only.forall(_.contains(variant))) {
      val src = os.temp.dir(prefix = "walk-bench-src")
      try {
        files.foreach((f, text) => os.write(src / f, text))
        measure(variant, src, runs).foreach { row =>
          println(row)
          os.write.append(csv, row + "\n")
        }
      } finally os.remove.all(src)
    }
  }

  /** Compiles `src` once to warm the compiler up, then `runs` times. Returns the CSV row, or None
    * if the code doesn't compile.
    */
  private def measure(variant: String, src: os.Path, runs: Int): Option[String] = {
    var times = Vector.empty[Long]
    var row: Option[String] = None
    var failed = false
    var run = 0
    while (!failed && run <= runs) {
      val out = os.temp.dir(prefix = "walk-bench-out")
      try {
        val start = System.nanoTime()
        val errors = compile(src, out)
        val ms = (System.nanoTime() - start) / 1000000
        if (errors.nonEmpty) {
          println(s"  $variant: ${errors.size} errors, first:\n${errors.head}")
          failed = true
        } else {
          if (run > 0) times :+= ms
          if (run == runs) {
            val all = os.walk(out).filter(os.isFile)
            val classFiles = all.filter(_.ext == "class")
            val sorted = times.sorted
            row = Some(
              Seq(
                variant,
                sorted(sorted.size / 2).toString,
                sorted.head.toString,
                classFiles.size.toString,
                classFiles.map(os.size).sum.toString,
                all.filter(_.ext == "tasty").map(os.size).sum.toString,
              ).mkString(","),
            )
          }
        }
      } finally os.remove.all(out)
      run += 1
    }
    row
  }

  private def compile(src: os.Path, out: os.Path): Seq[String] = {
    val reporter = Errors()
    // Not `-Xcheck-macros`: all three macros fail with it. The generator and schemaview modules turn
    // it off too.
    val args = Seq(
      "-Wunused:all",
      "-Xmax-inlines:256",
      "-color:never",
      "-classpath",
      System.getProperty("java.class.path"),
      "-d",
      out.toString,
    ) ++ os.list(src).map(_.toString)
    dotty.tools.dotc.Driver().process(args.toArray, reporter)
    reporter.errors.result()
  }

  private class Errors extends AbstractReporter {
    val errors = Vector.newBuilder[String]

    def doReport(dia: Diagnostic)(using Context): Unit =
      if dia.level == ERROR then errors += messageAndPos(dia)
  }
}
