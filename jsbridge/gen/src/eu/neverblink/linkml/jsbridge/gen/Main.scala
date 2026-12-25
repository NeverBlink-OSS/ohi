package eu.neverblink.linkml.jsbridge.gen

import eu.neverblink.linkml.generator.jsbridge.{JsBridgeGenerator, JsBridgeOptions}
import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.schemaview.{FileSystemImporter, SchemaIssues, SchemaView}

/** Generates the Scala classes of a schema, with [[ScalaGenerator]], and its JS bridge.
  *
  * Every parameter must be given: a Scala 3 `@main` doesn't fill in defaults, and on a missing
  * argument it prints the usage and exits with status 0, so callers check that output exists.
  *
  * @param schema
  *   the LinkML schema: a file, or a name such as `linkml:meta`
  * @param out
  *   the output directory. The Scala code goes to `scala/<module>` and the TypeScript declarations
  *   to `js`.
  * @param pkg
  *   the Scala package
  * @param module
  *   the name of the JS module
  * @param implementation
  *   the Scala object that implements the functions of the schema, or `-` for none
  * @param classes
  *   `generate` to write the Scala classes too, or `existing` if another module already has them
  */
@main def generateJsBridge(
    schema: String,
    out: String,
    pkg: String,
    module: String,
    implementation: String,
    classes: String,
): Unit = {
  given SchemaView = SchemaIssues.orThrow(
    SchemaView.loadSchemaViewFromUri(schema, FileSystemImporter),
  )
  val dir = os.Path(out, os.pwd)
  val scalaFiles =
    if classes == "existing" then Nil
    else ScalaGenerator().generate(ScalaGeneratorOptions(`package` = pkg))
  val options =
    JsBridgeOptions(pkg, Option.when(implementation != "-")(implementation), Some(module))
  for (name, content) <- scalaFiles ++ JsBridgeGenerator().generate(options) do {
    val to = if name.endsWith(".d.ts") then dir / "js" else dir / "scala" / module
    os.write.over(to / name, content, createFolders = true)
  }
}
