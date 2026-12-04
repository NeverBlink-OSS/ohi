package eu.neverblink.linkml.generator.conformance

import eu.neverblink.linkml.generator.options.{JsonOutputFormat, LinkMlGeneratorOptions}
import org.scalatest.wordspec.AnyWordSpec
import org.virtuslab.yaml.parseYaml
import com.networknt.schema.{InputFormat, SchemaRegistry}
import com.networknt.schema.dialect.Dialects
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.linkml.LinkMlGenerator
import eu.neverblink.linkml.generator.util.JsonUtil
import eu.neverblink.linkml.schemaview.SchemaView
import io.circe.ACursor
import org.scalatest.matchers.should.Matchers
import io.circe.parser.parse as parseJson
import eu.neverblink.linkml.schemaview.yaml
import os.Path
import eu.neverblink.linkml.tests.TestEnvironment
import eu.neverblink.linkml.tests.conformance.*
import Codec.manifestCodec

class ConformanceSpec extends AnyWordSpec, Matchers {

  /** Set by Mill to `metamodel.conformanceSuite`. */
  val conformanceSuite: Option[Path] =
    sys.env.get("LINKML_CONFORMANCE_SUITE").filter(_.nonEmpty).map(os.Path(_))

  lazy val conformanceTestDir: Path = conformanceSuite.get

  lazy val mfStr: String = os.read(conformanceTestDir / "manifest.yaml")
  lazy val manifest: Manifest = manifestCodec.decode(
    parseYaml(mfStr).getOrElse(
      throw RuntimeException("invalid yaml in manifest"),
    ),
  )

  val sr: SchemaRegistry = SchemaRegistry.withDialect(Dialects.getDraft202012)

  // The tests are named after the entries of the suite's manifest, so without the suite there is
  // only this one, which is cancelled, or fails in CI.
  if conformanceSuite.isEmpty then
    "the conformance suite" should {
      "be there" in TestEnvironment.missing(
        "LINKML_CONFORMANCE_SUITE is not set. Run the tests with Mill, which sets it.",
      )
    }
  else
    s"test ${manifest.name}" should {
      for (test <- manifest.entries.values) {
        s"run ${test.name}" in {
          lazy val sv = SchemaView.loadSchemaViewFromUri(
            conformanceTestDir.toString + "/" + test.schema,
          ).getOrElse(fail("couldn't load schema"))

          val result = test.action match {
            case _: DeriveAction =>
              LinkMlGenerator(using sv).serialize(
                LinkMlGeneratorOptions(format = JsonOutputFormat.Json),
              )
            case _: JsonSchemaGenerate =>
              JsonSchemaGenerator(using sv).serialize()
            case _: LintAction =>
              sv.lint().getOrElse("")
            case _: LoadAction =>
              sv should not be null
              ""
          }

          test.assertion match {
            case assertion: JsonPointerAssertion =>
              val parsedSchema: ACursor = parseJson(result).toTry.get.hcursor
              val stepped = assertion.path.split('/').foldLeft(parsedSchema) { (schema, key) =>
                try {
                  schema.downN(key.toInt)
                } catch {
                  case _: NumberFormatException =>
                    schema.downField(key)
                }
              }
              if stepped.failed then fail(s"Could not access the value at ${assertion.path}")
              val resultValue = stepped.focus.get
              parseJson(
                JsonUtil.yamlToJson(assertion.value.yaml.toTry.get),
              ).toTry.get shouldBe resultValue
            case accepts: JsonSchemaAccepts =>
              sr.getSchema(result).validate(
                os.read(os.Path(conformanceTestDir.toString + "/" + accepts.instance)),
                InputFormat.JSON,
              ) shouldBe empty
            case rejects: JsonSchemaRejects =>
              sr.getSchema(result).validate(
                os.read(os.Path(conformanceTestDir.toString + "/" + rejects.instance)),
                InputFormat.JSON,
              ) should not be empty
            case _: LoadsAssertion =>
            case assertion: StringAssertion =>
              assertion.includes.foreach { part =>
                result should include(part)
              }
          }
        }
      }
    }
}
