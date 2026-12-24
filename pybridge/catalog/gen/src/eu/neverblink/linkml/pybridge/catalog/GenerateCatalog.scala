package eu.neverblink.linkml.pybridge.catalog

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.pybridge.{PyBridgeGenerator, PyBridgeOptions}
import eu.neverblink.linkml.generator.pydantic.PydanticRenamer
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.schemaview.SchemaView
import eu.neverblink.linkml.tests.ModelCatalogue

/** Generates the Python bridge of every model of the test model catalogue, for
  * `pybridge/catalog/tests`.
  *
  *   - `scala/<prefix>/`: the Scala classes and the Scala side of the bridge, in package
  *     `catalog.<prefix>`.
  *   - `python/` and `cext/`: the modules of both backends.
  *   - `manifest.json`: each model, whether it generated, the Python name of its tree root, and its
  *     instances, for the tests.
  *
  * @param out
  *   the output directory
  * @param library
  *   the file name of the shared library
  */
@main def generateCatalog(out: String, library: String): Unit = {
  val dir = os.Path(out, os.pwd)
  val entries = ModelCatalogue.all.map { entry =>
    val path = entry.path.stripPrefix("/models/").stripSuffix("/")
    val prefix = "cat_" + PyBridgeGenerator.cName(path)
    val pkg = s"catalog.$prefix"
    given SchemaView = entry.model
    val generated =
      try {
        val scala = ScalaGenerator().generate(ScalaGeneratorOptions(`package` = pkg))
        val options = PyBridgeOptions(pkg, library = Some(library), prefix = Some(prefix))
        val generator = PyBridgeGenerator()
        val ctypes = generator.generate(options)
        val cext = generator.generateCext(options)
        for (name, content) <- scala ++ ctypes.filter(_._1.endsWith(".scala")) do
          os.write.over(dir / "scala" / prefix / name, content, createFolders = true)
        for (name, content) <- ctypes.filter(_._1.endsWith(".py")) do
          os.write.over(dir / "python" / name, content, createFolders = true)
        for (name, content) <- cext do
          os.write.over(dir / "cext" / name, content, createFolders = true)
        None
      } catch {
        case e: Throwable => Some(s"${e.getClass.getSimpleName}: ${e.getMessage}")
      }
    val root = entry.model.treeRoot.map(PydanticRenamer.className)
    def instances(list: Seq[ModelCatalogue.InstanceInFormats]) =
      list.flatMap(i => i.json.map(j => s"{\"name\": ${json(i.name)}, \"data\": $j}")).mkString(
        "[",
        ", ",
        "]",
      )
    s"""{"path": ${json(path)}, "prefix": ${json(prefix)}, "error": ${generated
        .fold("null")(json)}, "root": ${root.fold("null")(
        json,
      )}, "functions": ${entry.model.root.functions.size}, "valid": ${instances(
        entry.validInstances,
      )}, "invalid": ${instances(entry.invalidInstances)}}"""
  }
  os.write.over(
    dir / "manifest.json",
    entries.mkString("[\n", ",\n", "\n]\n"),
    createFolders = true,
  )
}

private def json(s: String): String =
  "\"" + s.flatMap {
    case '"' => "\\\""
    case '\\' => "\\\\"
    case '\n' => "\\n"
    case '\r' => "\\r"
    case '\t' => "\\t"
    case c if c < ' ' => f"\\u${c.toInt}%04x"
    case c => c.toString
  } + "\""
