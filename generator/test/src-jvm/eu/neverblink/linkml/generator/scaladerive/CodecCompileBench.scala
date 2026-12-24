package eu.neverblink.linkml.generator.scaladerive

import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.interfaces.Diagnostic.ERROR
import dotty.tools.dotc.reporting.{AbstractReporter, Diagnostic}
import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}

/** Compares the cost of the codec macro with that of the generated codecs: compile time and the
  * size of the class files.
  *
  * For each schema it generates the Scala classes, and compiles them in a warm compiler:
  *   - alone, as the baseline,
  *   - with `LinkmlYamlCodec.derived` for the tree root (`macro-root`),
  *   - with the generated codec of the tree root (`gen-root`),
  *   - with `LinkmlYamlCodec.derived` for each type that the generated object has a codec for, as
  *     implicit values of one object, so that each derivation uses the others (`macro-all`),
  *   - with the generated codecs of all types (`gen-all`).
  *
  * Arguments: the CSV file to write, the number of timed runs, then schemas as `name=uri`, where
  * `synthetic:N` is a [[SyntheticSchema]] of N classes. `./mill generator.jvm.test.runMain` runs
  * with a small heap, so run it with `java` and the test class path.
  */
object CodecCompileBench {

  def main(args: Array[String]): Unit = {
    val csv = os.Path(args(0), os.pwd)
    val runs = args(1).toInt
    val schemas = args.drop(2).map { a =>
      val i = a.indexOf('=')
      a.take(i) -> a.drop(i + 1)
    }
    val options = Seq("-Wunused:all", "-Xcheck-macros")
    os.write.over(
      csv,
      "schema,variant,classes,median_ms,min_ms,class_files,class_bytes,tasty_bytes\n",
    )
    for ((name, uri) <- schemas) {
      given SchemaView = SchemaIssues.orThrow(
        if uri.startsWith("synthetic:") then
          SchemaView.loadSchemaViewFromString(SyntheticSchema(uri.stripPrefix("synthetic:").toInt))
        else SchemaView.loadSchemaViewFromUri(uri),
      )
      val pkg = s"bench.${name.filter(_.isLetterOrDigit).toLowerCase}"
      val opts = ScalaGeneratorOptions(`package` = pkg)
      val classes = ScalaGenerator().generate(opts).toSeq
      def generated(rootOnly: Boolean) =
        ScalaDeriveGenerator().generate(opts, Seq(YamlCodecDerivation(rootOnly))).toSeq
      val genAll = generated(rootOnly = false)
      val genRoot = generated(rootOnly = true)
      // The types that the generated object has codecs for, from its `implicit lazy val`s
      val codecLine = raw"\s*implicit lazy val (\w+): YCodec\[(.+)\] =".r
      val typed = genAll.flatMap(_._2.linesIterator.collect { case codecLine(n, t) => n -> t })
      def macroFile(vals: Seq[(String, String)], implicitly: Boolean) =
        "MacroCodecs.scala" ->
          s"""package $pkg
             |
             |import eu.neverblink.linkml.yaml.LinkmlYamlCodec
             |
             |object MacroCodecs {
             |${vals.map { (n, t) =>
              s"  ${if implicitly then "implicit " else ""}lazy val $n: LinkmlYamlCodec[$t] = " +
                "LinkmlYamlCodec.derived"
            }.mkString("\n")}
             |}
             |""".stripMargin
      val rootType = raw"\s*def rootCodec: YCodec\[(.+)\] = .*".r
      val rootVal = raw"\s*implicit lazy val rootCodec: YCodec\[(.+)\] =".r
      val root = genRoot.flatMap(_._2.linesIterator.collect {
        case rootType(t) => t
        case rootVal(t) => t
      }).headOption
      val variants = Seq("baseline" -> classes) ++
        root.toSeq.flatMap(t =>
          Seq(
            "macro-root" -> (classes :+ macroFile(Seq("rootCodec" -> t), implicitly = false)),
            "gen-root" -> (classes ++ genRoot),
          ),
        ) ++ Seq(
          "macro-all" -> (classes :+ macroFile(typed, implicitly = true)),
          "gen-all" -> (classes ++ genAll),
        )
      println(
        s"$name: ${classes.size} files, ${typed.size} codecs, root: ${root.getOrElse("none")}",
      )
      // `-Dvariants=baseline,gen-root` runs only those
      val only = sys.props.get("variants").map(_.split(',').toSet)
      for ((variant, files) <- variants if only.forall(_.contains(variant))) {
        val src = os.temp.dir(prefix = "codec-bench-src")
        var out: os.Path = null
        try {
          files.foreach((f, text) => os.write(src / f, text))
          var times = Vector.empty[Long]
          for (run <- 0 to runs) {
            out = os.temp.dir(prefix = "codec-bench-out")
            val start = System.nanoTime()
            val errors = compile(src, out, options)
            val ms = (System.nanoTime() - start) / 1000000
            if (errors.nonEmpty) {
              println(s"  $variant: ${errors.size} errors, first:\n${errors.head}")
              times = Vector(-1L)
            } else if (run > 0) times :+= ms // The first run warms the compiler up
            if (run < runs) os.remove.all(out)
          }
          val all = os.walk(out).filter(os.isFile)
          val classFiles = all.filter(_.ext == "class")
          val sorted = times.sorted
          val row = Seq(
            name,
            variant,
            classes.size.toString,
            sorted(sorted.size / 2).toString,
            sorted.head.toString,
            classFiles.size.toString,
            classFiles.map(os.size).sum.toString,
            all.filter(_.ext == "tasty").map(os.size).sum.toString,
          ).mkString(",")
          println(s"  $row")
          os.write.append(csv, row + "\n")
        } finally {
          if (out ne null) os.remove.all(out)
          os.remove.all(src)
        }
      }
    }
  }

  private def compile(src: os.Path, out: os.Path, options: Seq[String]): Seq[String] = {
    val reporter = Errors()
    val args = options ++ Seq(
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
