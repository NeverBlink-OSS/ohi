package eu.neverblink.linkml.generator.translation

import eu.neverblink.linkml.generator.options.TranslationGeneratorOptions
import com.github.plokhotnyuk.jsoniter_scala.core.{
  JsonReader,
  JsonValueCodec,
  JsonWriter,
  WriterConfig,
}
import com.github.plokhotnyuk.jsoniter_scala.macros.{CodecMakerConfig, JsonCodecMaker}
import eu.neverblink.linkml.generator.JsonDocumentGenerator
import eu.neverblink.linkml.generator.csharp.CSharpRenamer
import eu.neverblink.linkml.generator.docs.DocsRenamer
import eu.neverblink.linkml.generator.erdiagram.ErDiagramRenamer
import eu.neverblink.linkml.generator.frictionless.FrictionlessRenamer
import eu.neverblink.linkml.generator.graphql.GraphQlRenamer
import eu.neverblink.linkml.generator.jsonschema.JsonRenamer
import eu.neverblink.linkml.generator.neo4j.Neo4jRenamer
import eu.neverblink.linkml.generator.ossie.OssieRenamer
import eu.neverblink.linkml.generator.kotlin.KotlinRenamer
import eu.neverblink.linkml.generator.pydantic.PydanticRenamer
import eu.neverblink.linkml.generator.javagen.JavaRenamer
import eu.neverblink.linkml.generator.rust.RustRenamer
import eu.neverblink.linkml.generator.scala.ScalaRenamer
import eu.neverblink.linkml.generator.translation.TranslationGenerator.Translation
import eu.neverblink.linkml.generator.typescript.TypeScriptRenamer
import eu.neverblink.linkml.generator.util.Renamer
import eu.neverblink.linkml.schemaview.*
import eu.neverblink.linkml.metamodel.SlotDefinition

import scala.collection.immutable.ListMap

class TranslationGenerator(using sv: SchemaView)
    extends JsonDocumentGenerator[TranslationGeneratorOptions, Translation] {
  override final def generate(options: TranslationGeneratorOptions): Translation = {
    val renamer = resolveRenames(Case.base(options.target).filter(_ != '_'))
    Translation(
      sv.classes.values.map(el => el.name -> renamer.className(el)).toMap,
      sv.classes.values.map { el =>
        val attributes: Iterable[(String, SlotDefinition)] =
          if options.derivedAttributes then el.derivedAttributes.view.mapValues(_.slot)
          else el.cls.attributes
        el.name -> attributes.map { (name, attr) =>
          name -> renamer.classAttributeName(el, attr)
        }.toMap
      }.toMap,
      sv.types.values.map(el => el.name -> renamer.typeName(el)).toMap,
      sv.enums.values.map(el => el.name -> renamer.enumName(el)).toMap,
      sv.slotDefinitions.values.map(el => el.name -> renamer.slotName(el)).toMap,
      sv.enums.values.map { el =>
        el.name -> el.derivedValues.map { pvv =>
          // scalafix:off PermissibleValueName, the value itself, which the name translates
          pvv.pv.text -> renamer.permissibleValueName(el, pvv.pv)
          // scalafix:on PermissibleValueName
        }.toMap
      }.toMap,
      sv.functions.values.map(el => el.name -> renamer.functionName(el)).toMap,
    )
  }

  override protected def codec: JsonValueCodec[Translation] =
    JsonCodecMaker.make[Translation](CodecMakerConfig.withEncodingOnly(true))

  override protected def writerConfig(options: TranslationGeneratorOptions): WriterConfig =
    WriterConfig.withIndentionStep(options.indentationStep)

  override protected def defaultOptions: TranslationGeneratorOptions =
    TranslationGeneratorOptions()

  def resolveRenames(id: String): Renamer = TranslationGenerator.resolveRenames(id)
}

object TranslationGenerator {

  /** Makes the renamer of each target. */
  private val renamers: ListMap[String, SchemaView => Renamer] = ListMap(
    "base" -> (sv => BaseRenamer(using sv)),
    "uri" -> (sv => UriRenamer(using sv)),
    "scala" -> (sv => ScalaRenamer(using sv)),
    "graphql" -> (sv => GraphQlRenamer(using sv)),
    "frictionless" -> (sv => FrictionlessRenamer(using sv)),
    "neo4j" -> (sv => Neo4jRenamer()(using sv)),
    "ossie" -> (sv => OssieRenamer(using sv)),
    "erdiagram" -> (sv => ErDiagramRenamer(using sv)),
    "json" -> (sv => JsonRenamer(using sv)),
    "typescript" -> (sv => TypeScriptRenamer(using sv)),
    "pydantic" -> (sv => PydanticRenamer(using sv)),
    "java" -> (sv => JavaRenamer(using sv)),
    "kotlin" -> (sv => KotlinRenamer(using sv)),
    "csharp" -> (sv => CSharpRenamer(using sv)),
    "rust" -> (sv => RustRenamer(using sv)),
    "docs" -> (sv => DocsRenamer(using sv)),
  )

  /** The names of the translation targets. */
  val targets: Seq[String] = renamers.keys.toSeq

  def resolveRenames(id: String)(using sv: SchemaView): Renamer =
    renamers.getOrElse(id, throw IllegalArgumentException(s"Unknown translation target: '$id'"))(sv)

  final case class Translation(
      classes: Map[String, String],
      classAttributes: Map[String, Map[String, String]],
      types: Map[String, String],
      enums: Map[String, String],
      slots: Map[String, String],
      permissibleValues: Map[String, Map[String, String]],
      functions: Map[String, String],
  )
}
