package eu.neverblink.linkml.benchmark

import eu.neverblink.linkml.generator.neo4j.{Neo4jOntologyGenerator, Neo4jOntologyImporter}
import eu.neverblink.linkml.generator.ossie.{OssieGenerator, OssieImporter}
import eu.neverblink.linkml.generator.owl.{OwlGenerator, OwlImporter}
import eu.neverblink.linkml.generator.shacl.{ShaclGenerator, ShaclImporter}
import eu.neverblink.linkml.metamodel.SchemaDefinition
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import org.openjdk.jmh.annotations.{Benchmark, Param, Setup}

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

import scala.compiletime.uninitialized
import scala.io.Source
import scala.util.Using

/** Importers on what their generators write from the same schema. */
class ConverterImportBench extends CommonParams {
  @Param(Array("cgmes-core.yml", "TC57CIM.yml"))
  var schema: String = uninitialized

  private var ossie: Array[Byte] = uninitialized
  private var neo4j: Array[Byte] = uninitialized
  private var shacl: Array[Byte] = uninitialized
  private var owl: Array[Byte] = uninitialized

  @Setup
  def setup(): Unit = {
    val yaml = Using.resource(getClass.getResourceAsStream(s"/schemas/$schema")) { in =>
      Source.fromInputStream(in, "UTF-8").mkString
    }
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(yaml))
    ossie = OssieGenerator().serialize().getBytes(UTF_8)
    neo4j = Neo4jOntologyGenerator().serialize().getBytes(UTF_8)
    shacl = ShaclGenerator().serialize().getBytes(UTF_8)
    owl = OwlGenerator().serialize().getBytes(UTF_8)
  }

  @Benchmark
  def ossieSchemaFromYaml: SchemaDefinition =
    OssieImporter().importSchema(ByteArrayInputStream(ossie))

  @Benchmark
  def neo4jOntologySchemaFromYaml: SchemaDefinition =
    Neo4jOntologyImporter().importSchema(ByteArrayInputStream(neo4j))

  @Benchmark
  def owlSchemaFromTurtle: SchemaDefinition =
    OwlImporter().importSchema(ByteArrayInputStream(owl))

  @Benchmark
  def shaclSchemaFromTurtle: SchemaDefinition =
    ShaclImporter().importSchema(ByteArrayInputStream(shacl))
}
