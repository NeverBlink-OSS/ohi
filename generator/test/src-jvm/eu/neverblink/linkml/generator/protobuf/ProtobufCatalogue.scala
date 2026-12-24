package eu.neverblink.linkml.generator.protobuf

import com.google.protobuf.Descriptors.{Descriptor, FileDescriptor}
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.util.JsonFormat
import com.google.protobuf.{DynamicMessage, StructProto}
import eu.neverblink.linkml.generator.DocumentModels
import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaBatchCompiler, ScalaGenerator}
import eu.neverblink.linkml.generator.scaladerive.{
  ProtoCodecDerivation,
  ScalaDeriveGenerator,
  YamlCodecDerivation,
}
import eu.neverblink.linkml.tests.TestEnvironment

import java.net.URLClassLoader
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The catalogue's models with their protobuf schemas and the compiled Scala classes and codecs,
  * shared by the protobuf specs: made once, as compiling takes a while.
  *
  * For each model with JSON documents, this generates the `.proto` file, runs protoc on it, and
  * loads the result into protobuf-java. It also generates the Scala classes with their YAML codecs
  * and protobuf codecs, and compiles all models in one run, each in its own package, with a small
  * driver that exposes the root codecs.
  */
object ProtobufCatalogue {

  /** protoc from Maven Central, which Mill passes in `LINKML_PROTOC`. */
  lazy val protoc: Option[os.Path] =
    Option(System.getenv("LINKML_PROTOC")).filter(_.nonEmpty).map(os.Path(_)).filter(os.exists)

  def requireProtoc(): os.Path =
    protoc.getOrElse(TestEnvironment.missing("LINKML_PROTOC is not set. Run the tests with Mill."))

  /** The well-known types, from the protobuf-java jar, for protoc's include path. */
  lazy val wellKnownTypes: os.Path = {
    val dir = os.temp.dir(prefix = "linkml-proto-wkt")
    val file = "google/protobuf/struct.proto"
    val in = getClass.getClassLoader.getResourceAsStream(file)
    os.write(dir / os.SubPath(file), in, createFolders = true)
    dir
  }

  /** One model of the catalogue. */
  final case class Entry(index: Int, model: DocumentModels.Model) {
    def name: String = model.name

    /** The protobuf package and file of the model, unique across models. */
    val protoPackage: String = s"m$index"
    val protoFile: String = s"m$index.proto"

    /** The Scala package of the classes and codecs. */
    val scalaPackage: String = s"generated.proto.m$index"

    lazy val protoModel: ProtoModel = ProtobufGenerator(using model.sv).model(protoPackage)

    lazy val protoText: Try[String] =
      Try(ProtobufGenerator(using model.sv).serialize(protoPackage))

    /** The file descriptor that protoc makes of [[protoText]], or protoc's errors. */
    lazy val descriptor: Either[String, FileDescriptor] = {
      val dir = os.temp.dir(prefix = "linkml-proto")
      os.write(dir / protoFile, protoText.get)
      val out = dir / "set.pb"
      val r = os.call(
        (
          requireProtoc(),
          s"-I$dir",
          s"-I$wellKnownTypes",
          "--include_imports",
          s"--descriptor_set_out=$out",
          protoFile,
        ),
        cwd = dir,
        check = false,
        stderr = os.Pipe,
        mergeErrIntoOut = true,
      )
      if r.exitCode != 0 then Left(r.out.text())
      else {
        val set = FileDescriptorSet.parseFrom(os.read.bytes(out))
        var built = Map("google/protobuf/struct.proto" -> StructProto.getDescriptor)
        set.getFileList.forEach { fdp =>
          if !built.contains(fdp.getName) then
            built += fdp.getName -> FileDescriptor.buildFrom(
              fdp,
              fdp.getDependencyList.asScala.map(built).toArray,
            )
        }
        Right(built(protoFile))
      }
    }

    /** The descriptor of the message of a whole document. */
    def rootDescriptor: Option[Descriptor] =
      protoModel.root.flatMap(r => descriptor.toOption.map(_.findMessageTypeByName(r)))

    /** The bytes of a message from its protobuf JSON, with protobuf-java, which rejects unknown
      * keys.
      */
    def officialFromJson(json: String): Array[Byte] = {
      val b = DynamicMessage.newBuilder(rootDescriptor.get)
      JsonFormat.parser().merge(json, b)
      b.build().toByteArray
    }

    /** The protobuf JSON of a message, with protobuf-java. */
    def officialToJson(bytes: Array[Byte]): String =
      JsonFormat.printer().print(DynamicMessage.parseFrom(rootDescriptor.get, bytes))

    /** The Scala sources: classes, YAML codecs, protobuf codecs and the driver. Left with the
      * reason to skip.
      */
    lazy val scalaSources: Either[String, Seq[(String, String)]] = {
      val sv = model.sv
      val options = ScalaGeneratorOptions(`package` = scalaPackage)
      val classes = ScalaGenerator(using sv).generate(options).toSeq
      val derived = ScalaDeriveGenerator(using sv)
        .generate(options, Seq(YamlCodecDerivation(), ProtoCodecDerivation(Some(protoPackage))))
        .toSeq
      val scalaModel = ScalaGenerator(using sv).model(options)
      val protoObject = ProtoCodecDerivation.objectName(scalaModel)
      val yamlObject = YamlCodecDerivation.objectName(scalaModel)
      val protoFile = derived.find(_._1 == s"$protoObject.scala").get._2
      val yamlFile = derived.find(_._1 == s"$yamlObject.scala").get._2
      if !protoFile.contains("def rootCodec") then
        Left(s"no protobuf codec of a whole document: ${protoModel.notExpressible.mkString("; ")}")
      else {
        val hasYaml = yamlFile.contains("def rootCodec") || yamlFile.contains("val rootCodec")
        val yamlDecode =
          if hasYaml then
            s"$yamlObject.rootCodec.decode(parseYaml(input).toOption.get).asInstanceOf[AnyRef]"
          else "throw UnsupportedOperationException(\"no YAML codec\")"
        val driver =
          s"""package $scalaPackage
             |
             |import eu.neverblink.linkml.proto.ProtoCodec
             |import org.virtuslab.yaml.parseYaml
             |
             |object ProtoDriver {
             |  private def enc[A](c: ProtoCodec[A], x: AnyRef): Array[Byte] = c.encode(x.asInstanceOf[A])
             |
             |  def protoDecode(bytes: Array[Byte]): AnyRef =
             |    $protoObject.rootCodec.decode(bytes).asInstanceOf[AnyRef]
             |
             |  def protoEncode(x: AnyRef): Array[Byte] = enc($protoObject.rootCodec, x)
             |
             |  def hasYaml: Boolean = $hasYaml
             |
             |  def yamlDecode(input: String): AnyRef = $yamlDecode
             |}
             |""".stripMargin
        Right(classes ++ derived :+ ("ProtoDriver.scala" -> driver))
      }
    }
  }

  lazy val entries: Seq[Entry] =
    (DocumentModels.catalogue ++ DocumentModels.documentForms)
      .filter(m => m.valid.nonEmpty || m.invalid.nonEmpty)
      .zipWithIndex
      .map((m, i) => Entry(i, m))

  /** Each model's sources, compiled in one run. */
  lazy val compiled: ScalaBatchCompiler.Result = ScalaBatchCompiler.compile(
    entries.flatMap(e => Try(e.scalaSources).toOption.flatMap(_.toOption).map(e.name -> _)),
  )

  private lazy val loader =
    URLClassLoader(Array(compiled.classes.toNIO.toUri.toURL), getClass.getClassLoader)

  /** The driver of a compiled model. */
  final class Driver(module: AnyRef) {
    private def call(name: String, argType: Class[?], arg: AnyRef): AnyRef =
      try module.getClass.getMethod(name, argType).invoke(module, arg)
      catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }

    def decode(bytes: Array[Byte]): AnyRef = call("protoDecode", classOf[Array[Byte]], bytes)

    def encode(x: AnyRef): Array[Byte] =
      call("protoEncode", classOf[AnyRef], x).asInstanceOf[Array[Byte]]

    def hasYaml: Boolean = module.getClass.getMethod("hasYaml").invoke(module) == true

    def yamlDecode(json: String): AnyRef = call("yamlDecode", classOf[String], json)
  }

  /** The driver of a model, or the compiler's errors. */
  def driver(e: Entry): Either[String, Driver] =
    compiled.errors.get(e.name) match {
      case Some(errors) => Left(errors)
      case None =>
        Right(
          Driver(
            loader.loadClass(s"${e.scalaPackage}.ProtoDriver$$").getField("MODULE$").get(null),
          ),
        )
    }
}
