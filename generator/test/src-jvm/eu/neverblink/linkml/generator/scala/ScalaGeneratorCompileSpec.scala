package eu.neverblink.linkml.generator.scala

import eu.neverblink.linkml.generator.ClashingNames
import eu.neverblink.linkml.generator.options.{ScalaErrorHandling, ScalaGeneratorOptions}
import eu.neverblink.linkml.schemaview.{SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.collection.mutable
import scala.util.{Success, Try}

/** Checks that the code emitted by [[ScalaGenerator]] actually compiles, by running the Scala 3
  * compiler over it. JVM-only, as it needs the compiler and the file system.
  *
  * The code of all tests is compiled in one run, on first use, each test's in its own package.
  */
class ScalaGeneratorCompileSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {

  /** The schema of each test and its generator options, by the test's name. */
  private val cases = mutable.LinkedHashMap.empty[String, (() => SchemaView, ScalaGeneratorOptions)]

  private lazy val generated: Map[String, Try[Iterable[(String, String)]]] =
    cases.toMap.map { case (name, (sv, options)) =>
      name -> Try(ScalaGenerator(using sv()).generate(options))
    }

  private lazy val compiled = ScalaBatchCompiler.compile(
    generated.collect { case (name, Success(files)) if files.nonEmpty => name -> files }.toSeq,
  )

  /** All methods of a case class, plus the generated `infer`. */
  private val caseClassMembers: Seq[String] =
    classOf[Member].getMethods.iterator.map(_.getName).filter(_.matches("[a-z]\\w*"))
      .concat(Seq("infer", "clone", "finalize", "eq", "ne")).toSeq.distinct.sorted

  /** Registers a test that [[sv]] generated with [[options]] compiles. The package of [[options]]
    * is replaced by one of its own, unless [[ownPackage]].
    */
  private def compiles(
      name: String,
      sv: => SchemaView,
      options: ScalaGeneratorOptions,
      ownPackage: Boolean = false,
      before: () => Unit = () => (),
  ): Unit = {
    val pkg = if ownPackage then options.`package` else s"generated.c${cases.size}"
    cases(name) = (() => sv, options.copy(`package` = pkg))
    name in {
      before()
      generated(name).get should not be empty
      compiled.errors.get(name).foreach(e => fail(s"compiler output:\n$e"))
    }
  }

  "ScalaGenerator" should {
    for
      entry <- ModelCatalogue.all :+ ModelCatalogue.kitchenSink
      skipLeafInterfaces <- Seq(true, false)
    do
      val variant = if skipLeafInterfaces then "" else " with leaf interfaces"
      compiles(
        s"generate compilable code for model '${entry.name}'$variant",
        entry.model,
        ScalaGeneratorOptions(skipLeafInterfaces = skipLeafInterfaces),
        before = () => processSkip(entry.name, ""),
      )

    // Only the models with functions
    for entry <- ModelCatalogue.all.filter(_.model.root.functions.nonEmpty) do
      compiles(
        s"generate compilable code for model '${entry.name}' with errors as Either",
        entry.model,
        ScalaGeneratorOptions(errorHandling = ScalaErrorHandling.Either),
        before = () => processSkip(entry.name, ""),
      )

    compiles(
      "generate compilable code in a package with backticked parts",
      ModelCatalogue.kitchenSink.model,
      ScalaGeneratorOptions(`package` = "generated.`type`.`my-schema`"),
      ownPackage = true,
    )

    // A subclass, a mixin, cardinality, and an inlined class range
    for skipLeafInterfaces <- Seq(true, false) do
      val variant = if skipLeafInterfaces then "" else " with leaf interfaces"
      lazy val sv = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromString(
          """id: https://example.org/narrowing/
              |name: narrowing
              |default_prefix: https://example.org/narrowing/
              |imports:
              |  - linkml:types
              |classes:
              |  Other:
              |    attributes:
              |      id:
              |        identifier: true
              |  Unrelated:
              |    attributes:
              |      id:
              |        identifier: true
              |  Part: {}
              |  Base:
              |    slots:
              |      - count
              |      - label
              |      - ref
              |  Named:
              |    mixin: true
              |    slots:
              |      - label
              |  Middle:
              |    is_a: Base
              |    slot_usage:
              |      count:
              |        range: string
              |      label:
              |        range: Kind
              |        multivalued: true
              |      ref:
              |        range: Part
              |  Leaf:
              |    is_a: Middle
              |  Tagged:
              |    is_a: Base
              |    mixins:
              |      - Named
              |    slot_usage:
              |      label:
              |        range: Kind
              |      ref:
              |        range: Unrelated
              |enums:
              |  Kind:
              |    permissible_values:
              |      a: {}
              |slots:
              |  count:
              |    range: integer
              |  label:
              |    range: string
              |  ref:
              |    range: Other
              |""".stripMargin,
        ),
      )
      compiles(
        s"generate compilable code for slots that don't narrow the parent's$variant",
        sv,
        ScalaGeneratorOptions(skipLeafInterfaces = skipLeafInterfaces),
        before = () => sv.validationProblems should not be empty,
      )

    compiles(
      "generate compilable code for slots named like members of a case class",
      SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromString(
          s"""id: https://example.org/members/
             |name: members
             |default_prefix: https://example.org/members/
             |imports: [linkml:types]
             |default_range: string
             |classes:
             |${caseClassMembers.map(n =>
              s"  With_$n:\n    attributes:\n      $n: {}\n      same: {equals_expression: '{$n}'}\n",
            ).mkString}""".stripMargin,
        ),
      ),
      ScalaGeneratorOptions(),
    )

    // Names that clash with the runtime or with types used in generated code
    for errorHandling <- Seq(ScalaErrorHandling.Annotation, ScalaErrorHandling.Either) do {
      val options = ScalaGeneratorOptions(errorHandling = errorHandling)
      val models = ClashingNames.catalogue(
        sv => ScalaGenerator(using sv).generate(options).map(_._2),
        ScalaWords.runtimeTypes,
        // Two generated types can't have the same name
        generated = Set("Prefixes"),
        types = true,
      )
      // The error handling only matters for functions
      for
        model <- models
        if errorHandling == ScalaErrorHandling.Annotation || model.sv.functions.nonEmpty
      do
        compiles(
          s"generate compilable code for '${model.name}' ($errorHandling)",
          model.sv,
          options,
        )
    }

    // Text from the schema that would end a comment or a string. If any of it got out, the code
    // would call `pwned`, which doesn't exist, or have a comment that never ends.
    for skipLeafInterfaces <- Seq(true, false) do
      val variant = if skipLeafInterfaces then "" else " with leaf interfaces"
      lazy val sv = SchemaIssues.orThrow(
        SchemaView.loadSchemaViewFromString(
          """id: https://example.org/text/
              |name: text
              |default_prefix: https://example.org/text/
              |imports:
              |  - linkml:types
              |classes:
              |  Thing:
              |    description: 'Ends here */ val a = pwned() /* and opens /* another'
              |    comments:
              |      - 'A comment */ val b = pwned() /*'
              |    aliases:
              |      - 'An alias */ val c = pwned() /*'
              |    attributes:
              |      id:
              |        identifier: true
              |      count:
              |        range: integer
              |        description: 'How many */ val d = pwned() /*'
              |        examples:
              |          - value: '1 */ val e = pwned() /*'
              |            description: 'One */ val f = pwned() /*'
              |      'part"+pwned()+"':
              |        range: Part
              |        inlined: true
              |      label:
              |        equals_expression: '{part"+pwned()+".name}'
              |      status:
              |        range: Status
              |  Kid:
              |    is_a: Thing
              |  Part:
              |    attributes:
              |      name:
              |enums:
              |  Status:
              |    permissible_values:
              |      'a"+pwned()+"':
              |        description: 'A value */ val g = pwned() /*'
              |""".stripMargin,
        ),
      )
      compiles(
        s"keep schema text in comments and strings$variant",
        sv,
        ScalaGeneratorOptions(skipLeafInterfaces = skipLeafInterfaces),
      )
  }
}

private final case class Member(a: Int)
