package eu.neverblink.linkml.generator

import com.networknt.schema.dialect.Dialects
import com.networknt.schema.{InputFormat, Schema, SchemaRegistry}
import eu.neverblink.linkml.generator.jsonschema.JsonSchemaGenerator
import eu.neverblink.linkml.generator.options.JsonSchemaGeneratorOptions
import eu.neverblink.linkml.schemaview.SchemaView
import tools.jackson.databind.{JsonNode, ObjectMapper}

import _root_.scala.jdk.CollectionConverters.*

/** Checks of the JSON that generated code dumps after loading a document: it must be valid against
  * the JSON Schema of the model, and have the same content as the document.
  */
object DumpChecks {
  private val registry: SchemaRegistry = SchemaRegistry.withDialect(Dialects.getDraft202012)

  val trees: ObjectMapper = ObjectMapper()

  /** The JSON Schema that [[JsonSchemaGenerator]] generates for a model. */
  def jsonSchema(
      sv: SchemaView,
      options: JsonSchemaGeneratorOptions = JsonSchemaGeneratorOptions(),
  ): Schema = registry.getSchema(JsonSchemaGenerator(using sv).serialize(options))

  /** The errors of [[json]] against [[schema]]. */
  def schemaErrors(schema: Schema, json: String): Seq[String] =
    schema.validate(json, InputFormat.JSON).asScala.map(_.toString).toSeq

  /** Whether two JSON texts have the same content, with numbers compared by value, as `1` and `1.0`
    * are the same number.
    */
  def sameJson(a: String, b: String): Boolean = {
    def same(x: JsonNode, y: JsonNode): Boolean =
      if x.isNumber && y.isNumber then x.decimalValue.compareTo(y.decimalValue) == 0
      else if x.isObject && y.isObject then
        x.propertyNames.asScala.toSet == y.propertyNames.asScala.toSet &&
        x.propertyNames.asScala.forall(k => same(x.get(k), y.get(k)))
      else if x.isArray && y.isArray then
        x.size == y.size && (0 until x.size).forall(i => same(x.get(i), y.get(i)))
      else x == y
    same(trees.readTree(a), trees.readTree(b))
  }
}
