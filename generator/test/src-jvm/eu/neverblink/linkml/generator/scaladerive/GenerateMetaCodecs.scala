package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}

/** Regenerates `MetaCodecs`, the generated codecs of the metamodel, which [[MetaCodecsSpec]]
  * compares with the macro. Run from the root of the repository:
  * `./mill generator.jvm.test.runMain eu.neverblink.linkml.generator.scaladerive.GenerateMetaCodecs`,
  * then `./mill generator.jvm.test.reformat`.
  */
object GenerateMetaCodecs {
  val target = "generator/test/src-jvm/eu/neverblink/linkml/metamodel"

  def main(args: Array[String]): Unit = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))
    val options = ScalaGeneratorOptions(`package` = "eu.neverblink.linkml.metamodel")
    val dir = os.Path(target, os.pwd)
    ScalaDeriveGenerator().generate(options, Seq(YamlCodecDerivation())).foreach {
      (file, content) =>
        os.write.over(dir / file, content, createFolders = true)
        println(dir / file)
    }
  }
}
