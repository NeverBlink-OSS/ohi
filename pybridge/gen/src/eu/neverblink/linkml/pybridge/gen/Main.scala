package eu.neverblink.linkml.pybridge.gen

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.pybridge.{PyBridgeGenerator, PyBridgeOptions}
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.schemaview.{FileSystemImporter, SchemaIssues, SchemaView}

/** Generates the Scala classes of a schema, with [[ScalaGenerator]], and its Python bridge.
  *
  * @param schema
  *   the LinkML schema
  * @param scalaOut
  *   where the Scala classes and the Scala side of the bridge go
  * @param pythonOut
  *   where the Python module goes
  * @param pkg
  *   the Scala package
  * @param implementation
  *   the Scala object that implements the functions of the schema, or `-` for none
  * @param library
  *   the file name of the shared library, or `-` for `lib<schema>_bridge.so`
  * @param cextOut
  *   where the C extension and the Python module that uses it go, or `-` for none
  *
  * Every parameter must be given: a Scala 3 `@main` doesn't fill in defaults, and on a missing
  * argument it prints the usage and exits with status 0, so the callers check the output exists.
  * @param existing
  *   a directory of Scala classes that another module already has, in the same package, such as
  *   those of the metamodel for a schema that imports `linkml:meta`: the classes of the same file
  *   name are not written, or `-` to write them all
  */
@main def generateBridge(
    schema: String,
    scalaOut: String,
    pythonOut: String,
    pkg: String,
    implementation: String,
    library: String,
    cextOut: String,
    existing: String,
): Unit = {
  given SchemaView = SchemaIssues.orThrow(
    SchemaView.loadSchemaViewFromUri(schema, FileSystemImporter),
  )
  val scalaDir = os.Path(scalaOut, os.pwd)
  val pythonDir = os.Path(pythonOut, os.pwd)
  val skip =
    if existing == "-" then Set.empty[String]
    else os.list(os.Path(existing, os.pwd)).map(_.last).toSet
  for (name, content) <- ScalaGenerator().generate(ScalaGeneratorOptions(`package` = pkg))
  do if !skip.contains(name) then os.write.over(scalaDir / name, content, createFolders = true)
  val options = PyBridgeOptions(
    pkg,
    Option.when(implementation != "-")(implementation),
    Option.when(library != "-")(library),
  )
  for (name, content) <- PyBridgeGenerator().generate(options) do {
    val dir = if name.endsWith(".py") then pythonDir else scalaDir
    os.write.over(dir / name, content, createFolders = true)
  }
  if cextOut != "-" then
    for (name, content) <- PyBridgeGenerator().generateCext(options) do
      os.write.over(os.Path(cextOut, os.pwd) / name, content, createFolders = true)
}
