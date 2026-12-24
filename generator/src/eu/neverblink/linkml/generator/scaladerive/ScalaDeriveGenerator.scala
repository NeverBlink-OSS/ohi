package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.util.GeneratedHeader
import eu.neverblink.linkml.schemaview.SchemaView

/** Writes code to go with the classes of [[ScalaGenerator]], in place of the runtime's macros.
  *
  * It reads the classes from a [[ScalaModel]] built from the schema, not from the compiled classes.
  * Each [[Derivation]] makes the code of one macro, such as `LinkmlYamlCodec.derived`.
  *
  * Give it the same options as the [[ScalaGenerator]] whose classes the code goes with.
  *
  * This is a new, experimental approach. LinkML is a good framework for generating code, so the
  * code that macros or outside tools such as protoc make today can be generated from the schema
  * instead, and ohi doesn't have to depend on them. Nothing uses the derivations yet: the macros
  * stay in place until the generated code has been checked against them.
  */
final class ScalaDeriveGenerator(using sv: SchemaView) {

  /** Returns the files of each derivation, with the generated header, as (file name, file content)
    * pairs.
    */
  def generate(
      options: ScalaGeneratorOptions,
      derivations: Seq[Derivation],
  ): Iterable[(String, String)] = {
    val model = ScalaGenerator().model(options)
    val header = GeneratedHeader("//") + "\n"
    derivations.flatMap(_.files(model)).map((name, content) => name -> header.concat(content))
  }
}

/** Code that a macro would make for the classes of a [[ScalaModel]]. */
trait Derivation {

  /** Returns the files of this derivation, without the generated header, as (file name, file
    * content) pairs.
    */
  def files(model: ScalaModel): Seq[(String, String)]
}
