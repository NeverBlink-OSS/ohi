package eu.neverblink.linkml.javabridge.gen

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.scaladerive.{JavaBridgeDerivation, ScalaDeriveGenerator}
import eu.neverblink.linkml.schemaview.{FileSystemImporter, SchemaIssues, SchemaView}

/** Generates the Java bridge of a schema.
  *
  * @param schema
  *   the LinkML schema
  * @param pkg
  *   the package of the Scala classes and the bridge
  * @param withClasses
  *   whether to generate the Scala classes too, or only the bridge
  * @param out
  *   the output directory
  */
@main def generateJavaBridge(
    schema: String,
    pkg: String,
    withClasses: Boolean,
    out: String,
): Unit = {
  given SchemaView = SchemaIssues.orThrow(
    SchemaView.loadSchemaViewFromUri(schema, FileSystemImporter),
  )
  val options = ScalaGeneratorOptions(`package` = pkg)
  val classes = if withClasses then ScalaGenerator().generate(options) else Nil
  val bridge = ScalaDeriveGenerator().generate(options, Seq(JavaBridgeDerivation))
  for (name, content) <- classes ++ bridge do
    os.write(os.Path(out) / os.SubPath(name), content, createFolders = true)
}
