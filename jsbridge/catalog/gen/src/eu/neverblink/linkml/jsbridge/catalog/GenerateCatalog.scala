package eu.neverblink.linkml.jsbridge.catalog

import eu.neverblink.linkml.generator.jsbridge.{JsBridgeGenerator, JsBridgeOptions, JsBridgeRenamer}
import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.ScalaGenerator
import eu.neverblink.linkml.generator.util.JsonUtil
import eu.neverblink.linkml.schemaview.{InlineType, SchemaView}
import eu.neverblink.linkml.tests.ModelCatalogue
import eu.neverblink.linkml.yaml.LinkmlYamlCodec

import scala.util.{Failure, Success, Try}

/** What the tests need to know about the models.
  *
  * @param models
  *   the models of the catalogue
  */
final case class Manifest(models: Seq[ManifestModel])

/** A model of the catalogue.
  *
  * @param path
  *   the directory of the model in the catalogue
  * @param module
  *   the name of its JS module
  * @param error
  *   why the generators failed, if they did
  * @param root
  *   the JS name of the class of the tree root, if there is one
  * @param form
  *   how a document holds the instances of the tree root: `single`, `list` or `dict`
  * @param key
  *   the key of the identifier in JSON, for `dict`
  * @param instances
  *   valid documents, as JSON text
  */
final case class ManifestModel(
    path: String,
    module: String,
    error: Option[String],
    root: Option[String],
    form: String,
    key: Option[String],
    instances: Seq[String],
)

/** Generates the JS bridge of every model of the test model catalogue, for
  * `jsbridge/catalog/tests`: the Scala code in `scala/<module>`, the TypeScript declarations in
  * `js`, and `manifest.json`, which is a [[Manifest]].
  *
  * @param out
  *   the output directory
  */
@main def generateCatalog(out: String): Unit = {
  val dir = os.Path(out, os.pwd)
  val models = ModelCatalogue.all.map { entry =>
    val path = entry.path.stripPrefix("/models/").stripSuffix("/")
    // The prefix keeps it from being a Scala keyword, such as `enum`
    val module = "model_" + path.map(c => if c.isLetterOrDigit then c else '_')
    given sv: SchemaView = entry.model
    val generated = Try {
      val pkg = s"catalog.$module"
      ScalaGenerator().generate(ScalaGeneratorOptions(`package` = pkg)) ++
        JsBridgeGenerator().generate(JsBridgeOptions(pkg, module = Some(module)))
    }
    val error = generated match {
      case Success(files) =>
        for (name, content) <- files do {
          val to = if name.endsWith(".d.ts") then dir / "js" else dir / "scala" / module
          os.write.over(to / name, content, createFolders = true)
        }
        None
      case Failure(e) => Some(s"${e.getClass.getSimpleName}: ${e.getMessage}")
    }
    val root = sv.treeRoot.filterNot(_.isAny)
    val (form, key) = root.map(_.treeRootInlineType(None)) match {
      case Some(InlineType.list) => ("list", None)
      case Some(InlineType.dict(form)) =>
        ("dict", root.map(_.derivedAttributes(form.key).aliasedName))
      case _ => ("single", None)
    }
    ManifestModel(
      path = path,
      module = module,
      error = error,
      root = root.map(JsBridgeRenamer.className),
      form = form,
      key = key,
      instances = entry.validInstances.flatMap(_.json),
    )
  }
  val manifest = LinkmlYamlCodec.derivedEncoder[Manifest].encode(Manifest(models))
  os.write.over(dir / "manifest.json", JsonUtil.yamlToJson(manifest), createFolders = true)
}
