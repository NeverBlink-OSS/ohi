package eu.neverblink.linkml.generator.ossie

import com.networknt.schema.dialect.Dialects
import com.networknt.schema.resource.{MapResourceLoader, ResourceLoaders, SchemaLoader}
import com.networknt.schema.serialization.DefaultNodeReader
import com.networknt.schema.{InputFormat, Schema, SchemaRegistry}
import eu.neverblink.linkml.generator.options.OssieVersion
import org.snakeyaml.engine.v2.api.LoadSettings
import tools.jackson.dataformat.yaml.{YAMLFactory, YAMLMapper}

import java.util.function.Consumer
import scala.jdk.CollectionConverters.*

/** Apache Ossie's JSON Schemas for ontology definitions, as vendored under
  * `generator/test/resources/ossie`, one for each [[OssieVersion]]. See the README next to them.
  */
object OssieSchema {

  private val yamlSizeLimit = 256 * 1024 * 1024
  private val coreSpecUri =
    "https://raw.githubusercontent.com/apache/ossie/main/core-spec/ossie-schema.json"

  /** The vendored file `name` of `version`. */
  private def vendored(version: OssieVersion, name: String): String = {
    val dir = version match {
      case OssieVersion.V0_3_0Dev0 => "/ossie"
      case OssieVersion.V0_3_0Dev0_2 => "/ossie/v0_3_0_dev0_2"
    }
    val url = Option(getClass.getResource(s"$dir/$name")).getOrElse(
      sys.error(s"The vendored Apache Ossie $dir/$name is not on the test classpath"),
    )
    os.read(os.Path(java.nio.file.Paths.get(url.toURI)))
  }

  private lazy val v0_3_0_dev0 = load(OssieVersion.V0_3_0Dev0)
  private lazy val v0_3_0_dev0_2 = load(OssieVersion.V0_3_0Dev0_2)

  private def load(version: OssieVersion): Schema = {
    val yaml = YAMLMapper.builder(
      YAMLFactory.builder()
        .loadSettings(LoadSettings.builder().setCodePointLimit(yamlSizeLimit).build())
        .build(),
    ).build()

    val useYamlMapper: Consumer[DefaultNodeReader.Builder] = reader => {
      reader.yamlMapper(yaml)
      ()
    }
    val serveCoreSpec: Consumer[ResourceLoaders.Builder] = loaders => {
      loaders.add(
        MapResourceLoader(java.util.Map.of(coreSpecUri, vendored(version, "ossie-schema.json"))),
      )
      ()
    }
    val loadLocally: Consumer[SchemaLoader.Builder] = loader => {
      loader.resourceLoaders(serveCoreSpec)
      loader.fetchRemoteResources(false)
      ()
    }
    val configure: Consumer[SchemaRegistry.Builder] = registry => {
      registry.nodeReader(useYamlMapper)
      registry.schemaLoader(loadLocally)
      ()
    }

    SchemaRegistry.withDialect(Dialects.getDraft202012, configure)
      .getSchema(vendored(version, "ontology.json"))
  }

  /** Validation messages for `document`, empty when it is a valid Ossie ontology of `version`. */
  def validate(
      document: String,
      format: InputFormat,
      version: OssieVersion = OssieVersion.V0_3_0Dev0,
  ): Set[String] =
    val schema = version match {
      case OssieVersion.V0_3_0Dev0 => v0_3_0_dev0
      case OssieVersion.V0_3_0Dev0_2 => v0_3_0_dev0_2
    }
    schema.validate(document, format).asScala.map(_.toString).toSet
}
