package eu.neverblink.linkml.benchmark

import eu.neverblink.yaml.Yaml
import zio.blocks.schema.yaml.YamlReader
import org.openjdk.jmh.annotations.{Benchmark, Param, Setup}

import scala.compiletime.uninitialized
import scala.io.Source
import scala.util.Using

class YamlParsingBench extends CommonParams {
  @Param(Array("cgmes-core.yml", "cgmes-dynamics.yml", "TC57CIM.yml"))
  var schema: String = uninitialized

  private var yaml: String = uninitialized

  @Setup
  def setup(): Unit =
    yaml = Using.resource(getClass.getResourceAsStream(s"/schemas/$schema")) { in =>
      Source.fromInputStream(in, "UTF-8").mkString
    }

  @Benchmark
  def neverblinkYaml: Yaml = Yaml.read(yaml)

  @Benchmark
  def zioBlocks: zio.blocks.schema.yaml.Yaml = YamlReader.read(yaml)
}
