package eu.neverblink.linkml.generator.protobuf

import eu.neverblink.linkml.proto.ProtoDecodeError

import java.util.Base64
import scala.util.{Failure, Try}

/** Writes the catalogue's generated classes and codecs, with test cases, as Scala sources for the
  * `proto` module's catalogue tests, which run them on the JVM, Scala.js and Scala Native. Mill
  * runs it to make the sources of those tests.
  *
  * Each case has the bytes that protobuf-java makes from a document, and, for a valid document, the
  * bytes that the codec writes on the JVM. On each platform, the codec must read protobuf-java's
  * bytes as the value that the YAML codec reads from the JSON, and write the same bytes as on the
  * JVM. An invalid document is in the cases if protobuf-java reads its JSON and the codec rejects
  * the bytes on the JVM, and it must be rejected on every platform.
  *
  * Usage: `WriteCatalogueSources <output directory>`
  */
object WriteCatalogueSources {
  import ProtobufCatalogue.*

  private def lit(s: String): String = {
    val sb = new StringBuilder("\"")
    s.foreach {
      case '"' => sb.append("\\\"")
      case '\\' => sb.append("\\\\")
      case '\n' => sb.append("\\n")
      case '\r' => sb.append("\\r")
      case '\t' => sb.append("\\t")
      case c if c < ' ' || (c >= 0x7f && c < 0xa0) => sb.append(f"\\u${c.toInt}%04x")
      case c => sb.append(c)
    }
    sb.append('"').toString
  }

  private def b64(b: Array[Byte]): String = Base64.getEncoder.encodeToString(b)

  def main(args: Array[String]): Unit = {
    val out = os.Path(args(0), os.pwd)
    os.remove.all(out)
    val cases = new StringBuilder
    var count = 0
    for e <- entries do
      (e.scalaSources, driver(e), e.descriptor) match {
        case (Right(sources), Right(d), Right(_)) =>
          sources.filterNot(_._1 == "ProtoDriver.scala").foreach { (file, text) =>
            os.write(
              out / os.SubPath(e.scalaPackage.replace('.', '/')) / file,
              text,
              createFolders = true,
            )
          }
          val protoObject = sources.collectFirst {
            case (f, _) if f.endsWith("ProtoCodecs.scala") => f.stripSuffix(".scala")
          }.get
          val yamlObject = sources.collectFirst {
            case (f, text)
                if f.endsWith("Codecs.scala") && !f.endsWith("ProtoCodecs.scala") &&
                  (text.contains("def rootCodec") || text.contains("val rootCodec")) =>
              f.stripSuffix(".scala")
          }
          val codec = s"${e.scalaPackage}.$protoObject.rootCodec"
          def yaml(json: String, value: AnyRef) = yamlObject.filter { _ =>
            Try(d.yamlDecode(json)).toOption.contains(value)
          }.fold("None") { y =>
            s"Some((s: String) => ${e.scalaPackage}.$y.rootCodec.decode(" +
              "org.virtuslab.yaml.parseYaml(s).toOption.get))"
          }
          for (name, json) <- e.model.valid.distinct do
            Try(e.officialFromJson(ProtoJson.fromLinkml(e.protoModel, json))).foreach { bytes =>
              val value = d.decode(bytes)
              val encoded = d.encode(value)
              cases.append(
                s"    Case(${lit(e.name)}, ${lit(name)}, ${lit(json)}, ${lit(b64(bytes))}, " +
                  s"Some(${lit(b64(encoded))}), $codec, ${yaml(json, value)}),\n",
              )
              count += 1
            }
          for (name, json) <- e.model.invalid.distinct do
            Try(e.officialFromJson(ProtoJson.fromLinkml(e.protoModel, json))).foreach { bytes =>
              Try(d.decode(bytes)) match {
                case Failure(_: ProtoDecodeError) =>
                  cases.append(
                    s"    Case(${lit(e.name)}, ${lit(name)}, ${lit(json)}, ${lit(b64(bytes))}, " +
                      s"None, $codec, None),\n",
                  )
                  count += 1
                case _ =>
              }
            }
        case _ =>
      }
    os.write(
      out / "generated" / "proto" / "CatalogueCases.scala",
      s"""package generated.proto
         |
         |import eu.neverblink.linkml.proto.ProtoCodec
         |
         |/** A document of the catalogue, with its protobuf bytes.
         |  *
         |  * @param bytes
         |  *   what protobuf-java makes of the document's protobuf JSON, in base64
         |  * @param encoded
         |  *   for a valid document, the bytes that the codec writes on the JVM, in base64; None for
         |  *   an invalid one, which the codec must reject
         |  * @param yaml
         |  *   the YAML codec's decoder, set only where it reads the same value as the protobuf codec
         |  *   on the JVM
         |  */
         |final case class Case[A](
         |    model: String,
         |    document: String,
         |    json: String,
         |    bytes: String,
         |    encoded: Option[String],
         |    codec: ProtoCodec[A],
         |    yaml: Option[String => Any],
         |)
         |
         |object CatalogueCases {
         |  lazy val all: Seq[Case[?]] = Seq(
         |$cases  )
         |}
         |""".stripMargin,
      createFolders = true,
    )
    println(s"Wrote $count cases to $out")
  }
}
