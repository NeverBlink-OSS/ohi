package eu.neverblink.linkml.generator.scaladerive

import java.net.URLClassLoader

/** Calls a generated CSV codec that a test has compiled, through a small driver in its package. */
final class CsvDriver(loader: URLClassLoader, pkg: String) {
  private val module = loader.loadClass(s"$pkg.CsvDriver$$").getField("MODULE$").get(null)

  private def call[A](name: String, argument: AnyRef, tpe: Class[?]): A =
    try module.getClass.getMethod(name, tpe).invoke(module, argument).asInstanceOf[A]
    // Reflection wraps what the codec throws
    catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }

  /** Reads JSON or YAML with the macro's codec. */
  def fromJson(text: String): AnyRef = call("fromJson", text, classOf[String])
  def toCsv(x: AnyRef): Seq[(String, String)] = call("toCsv", x, classOf[AnyRef])
  def fromCsv(files: Map[String, String]): AnyRef = call("fromCsv", files, classOf[Map[?, ?]])
  lazy val rootFile: String = call("rootFile", "", classOf[String])
}

object CsvDriver {

  /** Returns the source of the driver.
    *
    * @param root
    *   the type of a document
    * @param codec
    *   the name of the object with the CSV codec
    * @param json
    *   whether the macro can derive a codec for the document, to read JSON with
    */
  def source(pkg: String, root: String, codec: String, json: Boolean): (String, String) = {
    val fromJson =
      if json then
        s"LinkmlYamlCodec.derived[$root].decode(parseYaml(text).toOption.get).asInstanceOf[AnyRef]"
      else "throw UnsupportedOperationException()"
    "CsvDriver.scala" ->
      s"""package $pkg
         |
         |import eu.neverblink.linkml.yaml.LinkmlYamlCodec
         |import org.virtuslab.yaml.{NodeOps, parseYaml}
         |
         |object CsvDriver {
         |  def fromJson(text: String): AnyRef = $fromJson
         |  def toCsv(x: AnyRef): Seq[(String, String)] =
         |    $codec.rootCodec.encode(x.asInstanceOf[$root])
         |  def fromCsv(files: Map[String, String]): AnyRef =
         |    $codec.rootCodec.decode(files).asInstanceOf[AnyRef]
         |  def rootFile(unused: String): String = $codec.tables.head.fileName
         |}
         |""".stripMargin
  }
}
