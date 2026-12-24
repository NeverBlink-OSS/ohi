package eu.neverblink.linkml.generator.protobuf

import eu.neverblink.linkml.generator.BenchmarkSchemaSpec
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** The protobuf generator on large real schemas: the metamodel and linkml-benchmark-schemas. Each
  * `.proto` file must compile with protoc. What protobuf can't hold is left out and listed at the
  * top of the file; this prints how much, for each schema.
  */
class ProtobufSchemasSpec extends AnyWordSpec, Matchers {
  import ProtobufCatalogue.*

  private def check(load: () => SchemaView): Unit = {
    requireProtoc()
    given sv: SchemaView = load()
    val generator = ProtobufGenerator()
    val model = generator.model()
    val text = generator.serialize()
    val dir = os.temp.dir(prefix = "linkml-proto-schema")
    os.write(dir / generator.fileName, text)
    val r = os.call(
      (
        requireProtoc(),
        s"-I$dir",
        s"-I$wellKnownTypes",
        s"--descriptor_set_out=${dir / "set.pb"}",
        generator.fileName,
      ),
      cwd = dir,
      check = false,
      stderr = os.Pipe,
      mergeErrIntoOut = true,
    )
    withClue(s"protoc failed:\n${r.out.text().linesIterator.take(20).mkString("\n")}\n")(
      r.exitCode shouldBe 0,
    )
    val classes = sv.classes.size
    info(
      s"${model.messages.size} messages for $classes classes, " +
        s"${model.enums.count(_.protoName.isDefined)} of ${model.enums.size} enums as protobuf " +
        s"enums, ${model.notExpressible.size} left out" +
        model.notExpressible.headOption.fold("")((what, why) => s", such as $what: $why"),
    )
    info(
      model.ranksIgnored.fold("Ranks are field numbers")(why =>
        s"Ranks are not field numbers: $why",
      ),
    )
  }

  "The protobuf generator" should {
    "write a schema that protoc compiles for the metamodel" in
      check(() => SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta")))
    for dataset <- BenchmarkSchemaSpec.datasets do
      s"write a schema that protoc compiles for '${dataset.last}'" in
        check(() =>
          SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri((dataset / "main.yaml").toString)),
        )
  }
}
