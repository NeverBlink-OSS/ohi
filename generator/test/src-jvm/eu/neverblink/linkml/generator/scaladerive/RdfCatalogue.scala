package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.tests.ModelCatalogue

import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader

/** The model catalogue's classes and RDF codecs, generated and compiled together. */
object RdfCatalogue {

  /** The base IRI of the instance files that have relative IRIs. */
  val Base = "https://neverblink.eu/linkml/tests/instances/"

  /** A model of the catalogue.
    *
    * @param codecs
    *   the name of the object with the RDF codecs
    * @param sources
    *   the files with the classes and codecs
    * @param problem
    *   why there is no codec for whole documents, if there is none
    */
  final case class CatalogueModel(
      entry: ModelCatalogue.Entry,
      pkg: String,
      codecs: String,
      sources: Seq[(String, String)],
      problem: Option[String],
  )

  val models: Seq[CatalogueModel] = ModelCatalogue.all.zipWithIndex.map { (entry, i) =>
    val options = ScalaGeneratorOptions(`package` = s"generated.rdf.m$i")
    val generator = ScalaGenerator(using entry.model)
    val codecs = ScalaDeriveGenerator(using entry.model)
      .generate(options, Seq(RdfCodecDerivation(using entry.model))).toSeq
    val text = codecs.head._2
    val problem = Option.unless(text.contains("lazy val rootCodec"))(
      text.linesIterator.find(_.contains("// No codec for the document type"))
        .fold("The model has no tree root")(_.trim.stripPrefix("// ")),
    )
    CatalogueModel(
      entry,
      options.`package`,
      RdfCodecDerivation.objectName(generator.model(options)),
      generator.generate(options).toSeq ++ codecs,
      problem,
    )
  }

  /** The codec of a model's whole documents, called by reflection. */
  final class Driver(module: AnyRef) {
    private def call(name: String, arg: AnyRef): AnyRef =
      try module.getClass.getMethods.find(_.getName == name).get.invoke(module, arg)
      // Reflection wraps what the codec throws
      catch { case e: InvocationTargetException => throw e.getCause }

    def decode(turtle: String): AnyRef = call("decode", turtle)

    /** Returns Turtle. */
    def encode(x: AnyRef): String = call("encode", x).toString

    /** Reads JSON with the codec that the YAML macro derives, if it can derive one. */
    def fromJson(json: String): Option[AnyRef] =
      Option.when(module.getClass.getMethods.exists(_.getName == "fromJson"))(
        call("fromJson", json),
      )
  }

  private def driver(m: CatalogueModel): (String, String) = {
    val json =
      if (withoutYaml(m.entry.name)) ""
      else
        s"""  private lazy val yaml = yamlOf(${m.codecs}.rootCodec)
           |  private inline def yamlOf[A](codec: RdfCodec[A]): LinkmlYamlCodec[A] =
           |    LinkmlYamlCodec.derived
           |  def fromJson(json: String): AnyRef =
           |    yaml.decode(parseYaml(json).toOption.get, None, context.prefixMap)
           |      .asInstanceOf[AnyRef]
           |""".stripMargin
    "RdfDriver.scala" ->
      s"""package ${m.pkg}
         |
         |import eu.neverblink.linkml.rdf.{Graph, TurtleParser, TurtleWriter}
         |import eu.neverblink.linkml.rdf.codec.RdfCodec
         |import eu.neverblink.linkml.rdf.io.StringSink
         |import eu.neverblink.linkml.yaml.LinkmlYamlCodec
         |import org.virtuslab.yaml.parseYaml
         |
         |object RdfDriver {
         |  private val context = ${m.codecs}.rootCodec.context.copy(base = Some("$Base"))
         |  def decode(turtle: String): AnyRef = {
         |    val graph = Graph.Builder()
         |    TurtleParser.parse(turtle, graph, Some("$Base"))
         |    ${m.codecs}.rootCodec.decode(graph.result(), context).asInstanceOf[AnyRef]
         |  }
         |  def encode(x: AnyRef): String = write(${m.codecs}.rootCodec, x)
         |  private def write[A](codec: RdfCodec[A], x: AnyRef): String = {
         |    val out = StringSink()
         |    codec.encode(x.asInstanceOf[A], TurtleWriter(out), context)
         |    out.result
         |  }
         |$json}
         |""".stripMargin
  }

  /** Models with slots of types that the YAML macro has no codec for. */
  private val withoutYaml = Set("typed", "constraints", "constraintsOnTypes")

  private lazy val compiled = ScalaBatchCompiler.compile(
    models.map(m => m.entry.name -> (m.sources ++ Option.when(m.problem.isEmpty)(driver(m)))),
  )

  private lazy val loader =
    URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader)

  def compilerErrors(m: CatalogueModel): Option[String] = compiled.errors.get(m.entry.name)

  def driverOf(m: CatalogueModel): Driver = {
    compilerErrors(m).foreach(e => throw IllegalStateException(s"Compiler output:\n$e"))
    Driver(loader.loadClass(s"${m.pkg}.RdfDriver$$").getField("MODULE$").get(null))
  }
}
