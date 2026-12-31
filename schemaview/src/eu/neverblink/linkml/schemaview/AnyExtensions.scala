package eu.neverblink.linkml.schemaview

import eu.neverblink.linkml.runtime.LinkmlAny
import eu.neverblink.linkml.yaml.{DecodeError, LinkmlYamlCodec, LinkmlYamlDecoder, YamlInput}
import eu.neverblink.yaml.{Yaml, YamlError}

import scala.compiletime.summonFrom

extension (any: LinkmlAny) {

  /** Interpret the value of linkml:Any as YAML and return it.
    */
  def yaml: Either[YamlError, Yaml] = YamlInput.parse(any.value)

  /** Interpret the value of linkml:Any as YAML and then also decode it as [[T]], with a given
    * decoder or else a derived one.
    */
  inline def yamlAs[T]: Either[YamlError | DecodeError, T] =
    any.yamlWith(summonFrom {
      case decoder: LinkmlYamlDecoder[T] => decoder
      case _ => LinkmlYamlCodec.derivedDecoder[T]
    })

  /** Interpret the value of linkml:Any as YAML and then also decode it with `decoder`. */
  def yamlWith[T](decoder: LinkmlYamlDecoder[T]): Either[YamlError | DecodeError, T] =
    any.yaml.flatMap { node =>
      try new Right(decoder.decode(node))
      catch { case e: DecodeError => new Left(e) }
    }
}
