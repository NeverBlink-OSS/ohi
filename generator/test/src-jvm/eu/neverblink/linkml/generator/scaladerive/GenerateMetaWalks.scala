package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.options.ScalaGeneratorOptions
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}

/** Writes the generated walks over the metamodel into the test sources, where `MetaWalksSpec`
  * compares them with the `ReferenceCollector` and `MacroValidator` macros of schemaview and with
  * the `PathCollector` macro of the tests. Run from the root of the repository:
  * `./mill generator.jvm.test.runMain eu.neverblink.linkml.generator.scaladerive.GenerateMetaWalks`,
  * then `./mill generator.jvm.test.reformat`.
  */
object GenerateMetaWalks {

  /** (directory, derivations to write there) */
  val targets: Seq[(String, Seq[Derivation])] = Seq(
    "generator/test/src-jvm/eu/neverblink/linkml/schemaview" -> Seq(
      ReferenceCollectorDerivation(
        Seq(
          ("slotRefs", "SlotDefinition", Nil),
          ("typeRefs", "TypeDefinition", Nil),
          ("enumRefs", "EnumDefinition", Nil),
          ("functionRefs", "FunctionDefinition", Nil),
          ("underivedClassRefs", "ClassDefinition", Seq("attributes")),
          (
            "derivedClassRefs",
            "ClassDefinition",
            Seq("is_a", "mixins", "slots", "attributes", "slot_usage"),
          ),
        ),
      ),
      MacroValidatorDerivation(Seq(("schemaValidator", "SchemaDefinition"))),
    ),
    "generator/test/src-jvm/eu/neverblink/linkml/nav" ->
      Seq(PathCollectorDerivation(Seq(("schemaPaths", "SchemaDefinition")))),
    "generator/test/src-jvm/eu/neverblink/linkml/metamodel" -> Seq(ModelWalkDerivation),
  )

  /** Returns the path of each file, relative to the root of the repository, and its content before
    * formatting.
    */
  def generated(): Seq[(os.RelPath, String)] = {
    given SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))
    val options = ScalaGeneratorOptions(`package` = "eu.neverblink.linkml.metamodel")
    targets.flatMap { (to, derivations) =>
      ScalaDeriveGenerator().generate(options, derivations)
        .map((file, content) => os.RelPath(to) / file -> content)
    }
  }

  def main(args: Array[String]): Unit =
    generated().foreach { (path, content) =>
      os.write.over(os.pwd / path, content, createFolders = true)
      println(os.pwd / path)
    }
}
