package eu.neverblink.linkml.optionsgen

import eu.neverblink.linkml.generator.neo4j.Neo4jOntologyGenerator
import eu.neverblink.linkml.generator.options.*
import eu.neverblink.linkml.generator.ossie.OssieGenerator
import eu.neverblink.linkml.schemaview.{FileSystemImporter, SchemaIssues, SchemaView}

/** The example schemas in `website/examples` and the output of the generators for each. The
  * `ModelExample` component of the docs site shows them.
  */
object ExamplesGen {

  /** A generator, with its id in the playground. */
  private final case class Target(
      id: String,
      label: String,
      lang: String,
      run: SchemaView => String,
  )

  private val neo4j = Target(
    "neo4jOntology",
    "Neo4j",
    "yaml",
    sv => Neo4jOntologyGenerator(using sv).serialize(Neo4jOntologyGeneratorOptions()),
  )
  private val ossie = Target(
    "ossie",
    "Ossie",
    "yaml",
    sv => OssieGenerator(using sv).serialize(OssieGeneratorOptions()),
  )

  /** The generators to run on each folder of examples. */
  private val folders = Seq("property-graphs" -> Seq(neo4j, ossie))

  def apply(examples: os.Path): String = {
    val json = ujson.Obj()
    for (folder, targets) <- folders; file <- os.list(examples / folder).filter(_.ext == "yaml")
    do {
      val sv = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromUri(file.toString, FileSystemImporter),
      )
      json(s"$folder/${file.baseName}") = ujson.Obj(
        "schema" -> os.read(file),
        "outputs" -> targets.map { t =>
          ujson.Obj("target" -> t.id, "label" -> t.label, "lang" -> t.lang, "code" -> t.run(sv))
        },
      )
    }
    ujson.write(json, indent = 2) + "\n"
  }
}
