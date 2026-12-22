package eu.neverblink.linkml.generator.kotlin

import eu.neverblink.linkml.tests.TestEnvironment

import java.io.{ByteArrayOutputStream, File, PrintStream}
import java.net.URLClassLoader

/** The Kotlin compiler with the kotlinx.serialization plugin, from the paths in `LINKML_KOTLIN_*`.
  * It runs in its own class loader, so its Kotlin standard library stays apart from the tests.
  */
object KotlinCompiler {

  private def paths(variable: String): Seq[String] =
    sys.env.get(variable).toSeq.flatMap(_.split(File.pathSeparator)).filter(_.nonEmpty) match {
      case Seq() => TestEnvironment.missing(s"$variable is not set. Run the tests with Mill.")
      case found => found
    }

  private lazy val compilerLoader = URLClassLoader(
    paths("LINKML_KOTLIN_COMPILER").map(p => File(p).toURI.toURL).toArray,
    ClassLoader.getPlatformClassLoader,
  )

  /** The jars that the compiled classes need on the JVM: the standard library and kotlinx. */
  lazy val jvmLibraries: Seq[String] = paths("LINKML_KOTLIN_JVM_LIBRARIES")

  private def plugin: String = "-Xplugin=" + paths("LINKML_KOTLIN_PLUGIN").mkString(",")

  /** Compiles `sources` to classes in `out` for Java 11 and Kotlin 2.2, the oldest version the
    * compiler accepts. Kotlin 2.2 gives a deprecation warning, so only [[js]] checks warnings.
    * Returns the messages on failure.
    */
  def jvm(sources: Seq[os.Path], out: os.Path): Option[String] =
    run(
      "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
      Seq(
        plugin,
        "-language-version",
        "2.2",
        "-api-version",
        "2.2",
        "-d",
        out.toString,
        "-classpath",
        jvmLibraries.mkString(File.pathSeparator),
        "-jvm-target",
        "11",
        "-no-stdlib",
        "-no-reflect",
      ) ++ sources.map(_.toString),
    )

  /** Compiles `sources` to a JS klib in `out`. Fails on JVM-only code or any warning. Returns the
    * messages on failure.
    */
  def js(sources: Seq[os.Path], out: os.Path): Option[String] =
    run(
      "org.jetbrains.kotlin.cli.js.K2JSCompiler",
      Seq(
        plugin,
        "-Werror",
        "-nopack",
        "-ir-output-dir",
        out.toString,
        "-ir-output-name",
        "model",
        "-libraries",
        paths("LINKML_KOTLIN_JS_LIBRARIES").mkString(File.pathSeparator),
      ) ++ sources.map(_.toString),
    )

  private def run(compiler: String, args: Seq[String]): Option[String] = {
    val messages = ByteArrayOutputStream()
    val instance = compilerLoader.loadClass(compiler).getDeclaredConstructor().newInstance()
    val exec = instance.getClass.getMethod("exec", classOf[PrintStream], classOf[Array[String]])
    val code = exec.invoke(instance, PrintStream(messages, true, "UTF-8"), args.toArray)
    Option.unless(code.toString == "OK")(messages.toString("UTF-8"))
  }

  /** A class loader for the classes in `classes`, with [[jvmLibraries]]. */
  def loader(classes: os.Path): ClassLoader = URLClassLoader(
    (classes.toString +: jvmLibraries).map(p => File(p).toURI.toURL).toArray,
    ClassLoader.getPlatformClassLoader,
  )
}
