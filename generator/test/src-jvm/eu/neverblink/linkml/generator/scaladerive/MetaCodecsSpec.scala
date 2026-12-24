package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.metamodel.{MetaCodecs, SchemaDefinition}
import eu.neverblink.linkml.runtime.PrefixMap
import eu.neverblink.linkml.schemaview.SchemaCodec
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, NodeJson}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.virtuslab.yaml.parseYaml

import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}

/** Checks that [[MetaCodecs]], the generated codecs of the metamodel, read and write schemas as the
  * macro does: the same checks, the same values and the same output. The schemas come from the test
  * resources and from the folders in `LINKML_CONFORMANCE_SUITE` and `LINKML_BENCHMARK_SCHEMAS`.
  *
  * It compares the error messages too. Generated messages can name types by their short Scala
  * names, such as `String`, where the macro prints full names, such as `java.lang.String`, but the
  * metamodel's codecs can't reach those messages.
  */
class MetaCodecsSpec extends AnyWordSpec, Matchers {
  private val macroCodec: LinkmlYamlCodec[SchemaDefinition] = LinkmlYamlCodec.derived
  private val generated: LinkmlYamlCodec[SchemaDefinition] = MetaCodecs.schemaDefinitionCodec

  private def yamlFiles(env: String): Seq[(String, String)] =
    sys.env.get(env).map(os.Path(_)).filter(os.exists).toSeq.flatMap { dir =>
      os.walk(dir)
        .filter(p => os.isFile(p) && (p.ext == "yaml" || p.ext == "yml"))
        .sortBy(_.toString)
        .map(p => p.relativeTo(dir).toString -> os.read(p))
    }

  private def resources(map: java.util.Map[String, String]): Seq[(String, String)] =
    map.asScala.toSeq.filter((k, _) => k.endsWith(".yaml") || k.endsWith(".yml")).sortBy(_._1)

  private val schemas: Seq[(String, String)] =
    resources(eu.neverblink.linkml.tests.Resources.map).map((k, v) => s"catalogue/$k" -> v) ++
      resources(eu.neverblink.linkml.metamodel.Resources.map).map((k, v) => s"metamodel/$k" -> v) ++
      yamlFiles("LINKML_CONFORMANCE_SUITE").map((k, v) => s"conformance/$k" -> v) ++
      yamlFiles("LINKML_BENCHMARK_SCHEMAS").map((k, v) => s"benchmark/$k" -> v)

  private def outcome[T](t: => T): Either[String, T] =
    Try(t) match {
      case Success(v) => Right(v)
      case Failure(e) => Left(s"${e.getClass.getName}: ${e.getMessage}")
    }

  "MetaCodecs" should {
    "find schemas to check" in {
      schemas.size should be > 100
    }

    for (name, text) <- schemas do
      s"read and write $name as the macro does" in {
        parseYaml(text) match {
          case Left(_) => cancel("not YAML that scala-yaml reads")
          case Right(node) =>
            val plain = outcome(macroCodec.decode(node))
            outcome(generated.decode(node)) shouldBe plain
            // Again with the schema's own prefixes, as SchemaCodec decodes a schema
            val prefixes = plain.toOption.map(SchemaCodec.prefixMap).getOrElse(PrefixMap.empty)
            val expanded = outcome(macroCodec.decode(node, prefixes = prefixes))
            outcome(generated.decode(node, prefixes = prefixes)) shouldBe expanded
            for (value <- plain.toSeq ++ expanded.toSeq; p <- Seq(PrefixMap.empty, prefixes)) {
              outcome(NodeJson.write(generated.encode(value, prefixes = p))) shouldBe
                outcome(NodeJson.write(macroCodec.encode(value, prefixes = p)))
              outcome(generated.encode(value, skipId = true, prefixes = p)) shouldBe
                outcome(macroCodec.encode(value, skipId = true, prefixes = p))
            }
            if (plain.isLeft) cancel(s"Both reject it: ${plain.left.toOption.get.take(200)}")
        }
      }
  }
}
