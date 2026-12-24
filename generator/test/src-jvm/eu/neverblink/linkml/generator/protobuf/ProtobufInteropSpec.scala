package eu.neverblink.linkml.generator.protobuf

import com.google.protobuf.Message
import com.google.protobuf.util.JsonFormat
import eu.neverblink.linkml.generator.DumpChecks.{sameJson, trees}
import eu.neverblink.linkml.tests.TestEnvironment
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.net.URLClassLoader
import java.util.Base64
import javax.tools.ToolProvider
import scala.util.Try

import _root_.scala.jdk.CollectionConverters.*

/** Checks that the classes that protobuf's own generators make from the generated `.proto` files
  * read and write the messages of the Scala codecs: Java classes from protoc, and JavaScript
  * classes from protobuf-es.
  *
  * For each valid document of the catalogue, the Scala codec writes its value. The generated class
  * reads those bytes, writes them again, and writes its JSON, which must be the JSON that
  * protobuf-java reads from the same bytes. (`ProtobufRoundTripSpec` checks that against the
  * document.) The Scala codec must read the class's bytes, and the bytes of the class read back
  * from its JSON, as the same value.
  */
class ProtobufInteropSpec extends AnyWordSpec, Matchers {
  import ProtobufCatalogue.*

  /** A valid document, with its value and the bytes of the Scala codec. */
  private final case class Doc(
      e: Entry,
      name: String,
      json: String,
      value: AnyRef,
      bytes: Array[Byte],
  ) {
    def id: String = s"${e.name}/$name"
  }

  private lazy val docs: Seq[Doc] = entries.flatMap { e =>
    (e.scalaSources, driver(e), e.descriptor) match {
      case (Right(_), Right(d), Right(_)) =>
        e.model.valid.distinct.flatMap { (name, json) =>
          Try {
            val protoJson = ProtoJson.fromLinkml(e.protoModel, json)
            val value = d.decode(e.officialFromJson(protoJson))
            val bytes = d.encode(value)
            Doc(e, name, e.officialToJson(bytes), value, bytes)
          }.toOption
        }
      case _ => Nil
    }
  }

  /** The `.proto` files of all models with documents, in one directory. */
  private lazy val protoDir: os.Path = {
    val dir = os.temp.dir(prefix = "linkml-proto-all")
    docs.map(_.e).distinct.foreach(e => os.write(dir / e.protoFile, e.protoText.get))
    dir
  }

  private def protoc(args: String*): Unit = {
    val files = docs.map(_.e.protoFile).distinct
    val r = os.call(
      Seq(requireProtoc().toString, s"-I$protoDir", s"-I$wellKnownTypes") ++ args ++ files,
      cwd = protoDir,
      check = false,
      stderr = os.Pipe,
      mergeErrIntoOut = true,
    )
    if r.exitCode != 0 then fail(s"protoc failed:\n${r.out.text()}")
  }

  // --- Java ---

  /** The Java classes that protoc generates, compiled with javac. */
  private lazy val javaClasses: ClassLoader = {
    val src = os.temp.dir(prefix = "linkml-proto-java")
    protoc(s"--java_out=$src")
    val out = os.temp.dir(prefix = "linkml-proto-classes")
    val javac = ToolProvider.getSystemJavaCompiler
    val sources = os.walk(src).filter(_.ext == "java").map(_.toString)
    val errors = new java.io.ByteArrayOutputStream
    val result = javac.run(
      null,
      null,
      errors,
      (Seq("-nowarn", "-classpath", System.getProperty("java.class.path"), "-d", out.toString) ++
        sources)*,
    )
    if result != 0 then fail(s"javac failed on the classes of protoc:\n$errors")
    URLClassLoader(Array(out.toNIO.toUri.toURL), getClass.getClassLoader)
  }

  private def checkJava(doc: Doc): Unit = {
    val d = driver(doc.e).toOption.get
    val cls = javaClasses.loadClass(s"${doc.e.protoPackage}.${doc.e.protoModel.root.get}")
    val message =
      cls.getMethod("parseFrom", classOf[Array[Byte]]).invoke(null, doc.bytes).asInstanceOf[Message]
    withClue("Reading the bytes of the Java class: ")(
      d.decode(message.toByteArray) shouldBe doc.value,
    )
    val json = JsonFormat.printer().print(message)
    withClue(s"The Java class writes the JSON\n$json\nnot\n${doc.json}\n")(
      sameJson(json, doc.json) shouldBe true,
    )
    val builder = cls.getMethod("newBuilder").invoke(null).asInstanceOf[Message.Builder]
    JsonFormat.parser().merge(json, builder)
    withClue("Reading the bytes of the Java class from its JSON: ")(
      d.decode(builder.build().toByteArray) shouldBe doc.value,
    )
  }

  // --- JavaScript ---

  /** protobuf-es, which Mill installs and passes in `LINKML_PROTOBUF_ES`. */
  private lazy val protobufEs: os.Path =
    Option(System.getenv("LINKML_PROTOBUF_ES")).filter(_.nonEmpty).map(os.Path(_))
      .filter(p => os.exists(p / "node_modules" / ".bin" / "protoc-gen-es"))
      .getOrElse(
        TestEnvironment.missing(
          "LINKML_PROTOBUF_ES is not set, or protobuf-es is not installed: run the tests with " +
            "Mill, with npm on the PATH",
        ),
      )

  /** What `roundtrip.mjs` writes for each document, by its id. */
  private lazy val jsResults: Map[String, tools.jackson.databind.JsonNode] = {
    val dir = os.temp.dir(prefix = "linkml-proto-es")
    // The generated modules import @bufbuild/protobuf, which Node.js looks up next to them
    os.symlink(dir / "node_modules", protobufEs / "node_modules")
    os.write(dir / "package.json", """{"type": "module"}""")
    protoc(
      s"--plugin=protoc-gen-es=${protobufEs / "node_modules" / ".bin" / "protoc-gen-es"}",
      s"--es_out=$dir",
      "--es_opt=target=js",
    )
    val cases = trees.createArrayNode()
    docs.foreach { doc =>
      val c = cases.addObject()
      c.put("id", doc.id)
      c.put("module", (dir / s"${doc.e.protoFile.stripSuffix(".proto")}_pb.js").toString)
      c.put("schema", s"${doc.e.protoModel.root.get}Schema")
      c.put("binary", Base64.getEncoder.encodeToString(doc.bytes))
    }
    os.write(dir / "cases.json", trees.writeValueAsString(cases))
    val r = os.call(
      ("node", protobufEs / "roundtrip.mjs", dir / "cases.json", dir / "results.json"),
      cwd = protobufEs,
      check = false,
      stderr = os.Pipe,
      mergeErrIntoOut = true,
    )
    if r.exitCode != 0 then fail(s"roundtrip.mjs failed:\n${r.out.text()}")
    trees.readTree(os.read(dir / "results.json")).values.asScala
      .map(n => n.get("id").asString -> n).toMap
  }

  /** Whether two JSON texts have the same content, where numbers may also be the same `float`:
    * protobuf-es writes a `float` as the double it is in JavaScript, such as `1.2000000476837158`
    * for `1.2`, and protobuf-java as the shortest text of the float.
    */
  private def sameNumbersAsFloats(a: String, b: String): Boolean = {
    def same(x: tools.jackson.databind.JsonNode, y: tools.jackson.databind.JsonNode): Boolean =
      if x.isNumber && y.isNumber then
        x.decimalValue.compareTo(y.decimalValue) == 0 || x.floatValue == y.floatValue
      else if x.isObject && y.isObject then
        x.propertyNames.asScala.toSet == y.propertyNames.asScala.toSet &&
        x.propertyNames.asScala.forall(k => same(x.get(k), y.get(k)))
      else if x.isArray && y.isArray then
        x.size == y.size && (0 until x.size).forall(i => same(x.get(i), y.get(i)))
      else x == y
    same(trees.readTree(a), trees.readTree(b))
  }

  private def checkJs(doc: Doc): Unit = {
    val d = driver(doc.e).toOption.get
    val r = jsResults(doc.id)
    Option(r.get("error")).foreach(e => fail(s"protobuf-es failed: ${e.asString}"))
    def decoded(key: String) = d.decode(Base64.getDecoder.decode(r.get(key).asString))
    withClue("Reading the bytes of protobuf-es: ")(decoded("binary") shouldBe doc.value)
    val json = trees.writeValueAsString(r.get("json"))
    withClue(s"protobuf-es writes the JSON\n$json\nnot\n${doc.json}\n")(
      sameNumbersAsFloats(json, doc.json) shouldBe true,
    )
    withClue("Reading the bytes of protobuf-es from its JSON: ")(
      decoded("jsonBinary") shouldBe doc.value,
    )
  }

  private lazy val docById: Map[String, Doc] = docs.map(d => d.id -> d).toMap

  /** The document, if the Scala codec reads it: the round-trip spec states why when it doesn't. */
  private def docOf(e: Entry, name: String): Doc = {
    requireProtoc()
    docById.getOrElse(s"${e.name}/$name", cancel("The Scala codec doesn't read this document"))
  }

  "The classes that protoc generates for Java" should {
    for e <- entries; (name, _) <- e.model.valid.distinct do
      s"read and write document '$name' of model '${e.name}'" in checkJava(docOf(e, name))
  }

  "The classes that protobuf-es generates for JavaScript" should {
    for e <- entries; (name, _) <- e.model.valid.distinct do
      s"read and write document '$name' of model '${e.name}'" in checkJs(docOf(e, name))
  }
}
