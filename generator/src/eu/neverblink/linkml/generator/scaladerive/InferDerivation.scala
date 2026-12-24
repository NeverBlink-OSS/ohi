package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*

/** Writes one `Infer` instance for all classes of a model, in an object named `<Schema>Inference`.
  * It replaces the `infer()` methods, so generate the classes with `inferMethods = false`.
  *
  * Unlike `infer()`, which fills in only the slots of its own class, the instance also infers the
  * values nested in a value, at any depth. Nested values are inferred first, so an expression that
  * reads a nested slot sees its inferred value.
  *
  * Experimental, like the rest of [[ScalaDeriveGenerator]], and not used yet.
  */
final case class InferDerivation() extends Derivation {

  def files(model: ScalaModel): Seq[(String, String)] = {
    val objectName = Derivation.objectName(model, "Inference")
    val rewrite = Rewrite(
      model,
      new RewriteRules {
        def prefix = "i"
        def rewriteClass(c: ClassDef, x: String): Option[String] =
          Option.when(c.inferred.nonEmpty) {
            // The expressions read the value as `x`, whose fields are already rewritten.
            // `inferOptional` and `inferRequired` return the current value when it agrees, so `x`
            // is copied only if a field changes.
            val locals = c.inferred.zipWithIndex.map { (f, i) =>
              val fn = if f.optional then "inferOptional" else "inferRequired"
              val local = s"v_$i"
              (
                f,
                local,
                s"val $local = $fn(${ScalaGenerator.scalaStringLiteral(f.slotName)}, x.${f.scalaName}, ${f.expression})",
              )
            }
            val same = locals.map((f, local, _) => s"($local eq x.${f.scalaName})").mkString(" && ")
            val copy = locals.map((f, local, _) => s"${f.scalaName} = $local").mkString(", ")
            val lines = locals.map(_._3) :+ s"if ($same) x else x.copy($copy)"
            // Binds the rewritten value to `x` in a new block, because the expressions read `x`
            if x == "x" then lines.mkString("\n    ")
            else (s"val x = $x" +: lines).mkString("{\n      ", "\n      ", "\n    }")
          }
      },
    )
    // One instance for the union of the root classes, so that every class, and every union of
    // classes, resolves to this one instance
    val roots = model.classes.filter(_.ancestors.isEmpty).map(_.name)
    val tpe = if roots.isEmpty then "Nothing" else roots.mkString(" | ")
    // Qualified, so that a schema class named `Infer` doesn't hide it
    val infer = "_root_.eu.neverblink.linkml.runtime.Infer"
    val instance = rewrite.anyClass().fold(s"  given inference: $infer[$tpe] = $infer.identity\n") {
      f =>
        s"  given inference: $infer[$tpe] = $infer[$tpe] {\n  $f\n  }\n"
    }
    val content =
      s"""package ${model.pkg}
         |
         |import eu.neverblink.linkml.runtime.*
         |
         |/** Holds the `Infer` instance for the classes of ${model.schemaName}, which replaces their
         |  * `infer()` methods. Import it with `import $objectName.given`.
         |  */
         |object $objectName {
         |
         |$instance
         |${rewrite.methods()}}
         |""".stripMargin
    Seq(s"$objectName.scala" -> content)
  }
}
