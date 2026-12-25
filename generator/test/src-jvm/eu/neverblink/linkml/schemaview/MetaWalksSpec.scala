package eu.neverblink.linkml.schemaview

import eu.neverblink.linkml.generator.scaladerive.GenerateMetaWalks
import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.nav.{Hit, MetaPathCollectors, PathCollector}
import eu.neverblink.linkml.runtime.Reference
import eu.neverblink.linkml.runtime.walk.ValueHandler
import eu.neverblink.linkml.schemaview.SchemaReachabilityQuery.TaggedReference
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Checks that the generated walks over metamodel values find what the macros find, in the same
  * order. The macros are `ReferenceCollector`, `MacroValidator` and the `PathCollector` of the
  * tests. Each is compared with
  *   - a walk with the actions in its generated code: [[MetaReferenceCollectors]],
  *     [[MetaValidators]] and [[MetaPathCollectors]],
  *   - [[MetaWalk]] with the actions copied in at compile time, from [[InlineWalks]].
  *
  * `PathCollector` is also compared with a [[MetaVisitor]] that runs lambdas.
  */
class MetaWalksSpec extends AnyWordSpec, Matchers {

  private val macroSlotRefs = ReferenceCollector.derived[SlotDefinition]()
  private val macroTypeRefs = ReferenceCollector.derived[TypeDefinition]()
  private val macroEnumRefs = ReferenceCollector.derived[EnumDefinition]()
  private val macroFunctionRefs = ReferenceCollector.derived[FunctionDefinition]()
  private val macroUnderivedClassRefs = ReferenceCollector.derived[ClassDefinition]("attributes")
  private val macroDerivedClassRefs = ReferenceCollector.derived[ClassDefinition](
    "is_a",
    "mixins",
    "slots",
    "attributes",
    "slot_usage",
  )
  private val macroValidator: MacroValidator[SchemaDefinition] = MacroValidator.derived
  private val macroPaths: PathCollector[SchemaDefinition] = PathCollector.derived[SchemaDefinition]

  /** (name, a way to load it) */
  private val sources: Seq[(String, () => SchemaView)] = {
    def files(env: String, keep: os.Path => Boolean): Seq[(String, () => SchemaView)] =
      sys.env.get(env).map(os.Path(_)).filter(os.exists).toSeq.flatMap { dir =>
        os.walk(dir).filter(p => os.isFile(p) && keep(p)).sortBy(_.toString).map { p =>
          s"$env/${p.relativeTo(dir)}" ->
            (() => SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri(p.toString)))
        }
      }
    val texts = eu.neverblink.linkml.tests.Resources.map.asScala.toSeq
      .filter((k, _) => k.endsWith(".yaml") || k.endsWith(".yml")).sortBy(_._1)
      .map { (k, text) =>
        s"catalogue/$k" -> (() => SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(text)))
      }
    Seq(
      "metamodel" -> (() => SchemaIssues.orThrow(SchemaView.loadSchemaViewFromUri("linkml:meta"))),
    ) ++
      texts ++
      files("LINKML_CONFORMANCE_SUITE", p => p.ext == "yaml" && p.last != "manifest.yaml") ++
      files("LINKML_BENCHMARK_SCHEMAS", _.last == "main.yaml")
  }

  private def collected[T](
      c: ReferenceCollector[T],
      t: T,
  )(using SchemaView): Seq[TaggedReference] = {
    val out = mutable.ArrayBuffer.empty[TaggedReference]
    c.collect(t, out)
    out.toSeq
  }

  private def paths(c: PathCollector[SchemaDefinition], s: SchemaDefinition): Seq[Hit] = {
    val out = mutable.ArrayBuffer.empty[Hit]
    c.collect(s, "", out)
    out.toSeq
  }

  /** Collects what [[InlineWalks]] finds in `t`. */
  private def inlined[T](t: T)(
      walk: (T, InlineWalks.References) => Unit,
  )(using sv: SchemaView): Seq[TaggedReference] = {
    val out = mutable.ArrayBuffer.empty[TaggedReference]
    walk(t, new InlineWalks.References(out, sv))
    out.toSeq
  }

  private def inlinePaths(s: SchemaDefinition): Seq[Hit] = {
    val out = mutable.ArrayBuffer.empty[Hit]
    InlineWalks.paths.walk(s, new InlineWalks.Paths("", out))
    out.toSeq
  }

  /** The paths found by lambdas. A visitor goes into every field, so this drops the fields that
    * `PathCollector` doesn't read.
    */
  private def lambdaPaths(s: SchemaDefinition): Seq[Hit] = {
    val out = mutable.ArrayBuffer.empty[Hit]
    def add[T](kind: String): ValueHandler[Reference[T]] = (r, path) => {
      val p = path.pointer
      if (!p.matches(".*/(owner|domain_of/\\d+)")) out += Hit(kind, r.value, p)
    }
    new MetaVisitor()
      .on(MetaValueKinds.classDefinitionReference, add("class"))
      .on(MetaValueKinds.typeDefinitionReference, add("type"))
      .on(MetaValueKinds.slotDefinitionReference, add("slot"))
      .on(MetaValueKinds.enumDefinitionReference, add("enum"))
      .on(MetaValueKinds.subsetDefinitionReference, add("subset"))
      .on(MetaValueKinds.elementReference, add("element"))
      .on(MetaValueKinds.definitionReference, add("element"))
      .walk(s)
    out.toSeq
  }

  private def inlineResult(
      s: SchemaDefinition,
  )(using sv: SchemaView, vc: ValidatorContext): ValidatorResult =
    InlineWalks.validator.walk(s, new InlineWalks.Validation(sv, vc))

  private val schemaHeader =
    """id: https://example.org/broken
      |name: broken
      |prefixes:
      |  linkml: https://w3id.org/linkml/
      |  ex: https://example.org/broken/
      |default_prefix: ex
      |imports:
      |  - linkml:types
      |""".stripMargin

  /** Loads without problems, so that it can be the schema view to check [[brokenSchema]] in. */
  private val validSchema = schemaHeader +
    """default_range: string
      |classes:
      |  Person:
      |    attributes:
      |      id:
      |        identifier: true
      |      name:
      |""".stripMargin

  /** The same schema with problems that the validator finds: unknown references in `is_a`, in
    * `range` and in a nested `any_of`, a CURIE with an undeclared prefix, and attributes without a
    * range or a `default_range`. It also refers to an attribute in `unique_key_slots`, which is
    * allowed.
    */
  private val brokenSchema = schemaHeader +
    """classes:
      |  Person:
      |    is_a: Nowhere
      |    class_uri: undeclared:person
      |    attributes:
      |      id:
      |        identifier: true
      |        range: string
      |      name:
      |      friend:
      |        range: Missing
      |      contact:
      |        any_of:
      |          - any_of:
      |              - range: AlsoMissing
      |    unique_keys:
      |      by_name:
      |        unique_key_slots:
      |          - name
      |""".stripMargin

  "The generated walks" should {
    "find schemas to check that load" in {
      // The tests below are cancelled for the schemas that don't
      sources.count((_, load) => Try(load()).isSuccess) should be > 50
    }

    "be up to date with the generator" in {
      val root = sys.env.get("MILL_WORKSPACE_ROOT").map(os.Path(_)).filter(os.exists)
        .getOrElse(cancel("MILL_WORKSPACE_ROOT is not set"))
      // The committed files are formatted, which changes white space, trailing commas and the line
      // breaks of comments
      def tokens(code: String): String = code.filterNot(c => c.isWhitespace || c == ',' || c == '*')
      GenerateMetaWalks.generated().foreach { (path, content) =>
        withClue(s"$path is out of date. See GenerateMetaWalks for how to write it again: ") {
          (tokens(os.read(root / path)) == tokens(content)) shouldBe true
        }
      }
    }

    "find the same problems as the macros in a broken schema" in {
      given sv: SchemaView = SchemaIssues.orThrow(SchemaView.loadSchemaViewFromString(validSchema))
      // Loading the broken schema would fail, so it is only parsed and checked in the valid view
      val schema = FileSystemImporter.parseSchema(brokenSchema) match {
        case Right(parsed) => parsed
        case Left(error) => fail(s"The broken schema doesn't parse: $error")
      }
      given ValidatorContext = ValidatorContext(false, schema.id, sv.getPrefixes(schema))
      val result = MetaValidators.schemaValidator.validate(schema)
      result.unknownReferences should not be empty
      result.undeclaredPrefixes should not be empty
      result.invalidDefaultRanges should not be empty
      result shouldBe macroValidator.validate(schema)
      inlineResult(schema) shouldBe result
      val found = paths(MetaPathCollectors.schemaPaths, schema)
      found should not be empty
      found shouldBe paths(macroPaths, schema)
      inlinePaths(schema) shouldBe found
      lambdaPaths(schema) shouldBe found
    }

    for (name, load) <- sources do
      s"find what the macros find in $name" in {
        given sv: SchemaView = Try(load()).getOrElse(cancel("does not load"))
        var checked = 0
        var problems = 0
        var references = 0
        var hits = 0
        for (schema <- sv.schemas) {
          // The same context as SchemaValidator builds
          val defaultRange = sv.root.defaultRange.isDefined || sv.types.contains("string")
          given ValidatorContext =
            ValidatorContext(defaultRange, schema.id, sv.getPrefixes(schema))
          val result = MetaValidators.schemaValidator.validate(schema)
          result shouldBe macroValidator.validate(schema)
          inlineResult(schema) shouldBe result
          problems += result.unknownReferences.size + result.invalidRanges.size +
            result.invalidDefaultRanges.size + result.invalidUriOrCuries.size +
            result.undeclaredPrefixes.size + result.unexpandedCuries.size +
            result.unwritableUris.size
          val found = paths(MetaPathCollectors.schemaPaths, schema)
          found shouldBe paths(macroPaths, schema)
          inlinePaths(schema) shouldBe found
          lambdaPaths(schema) shouldBe found
          hits += found.size

          val slots =
            schema.slotDefinitions.values ++ schema.classes.values.flatMap(_.attributes.values)
          for (slot <- slots) {
            val refs = collected(MetaReferenceCollectors.slotRefs, slot)
            refs shouldBe collected(macroSlotRefs, slot)
            inlined(slot)(InlineWalks.references.walk(_, _)) shouldBe refs
            references += refs.size
            checked += 1
          }
          for (c <- schema.classes.values) {
            collected(MetaReferenceCollectors.underivedClassRefs, c) shouldBe
              collected(macroUnderivedClassRefs, c)
            inlined(c)(InlineWalks.underivedClassReferences) shouldBe
              collected(macroUnderivedClassRefs, c)
            collected(MetaReferenceCollectors.derivedClassRefs, c) shouldBe
              collected(macroDerivedClassRefs, c)
            inlined(c)(InlineWalks.derivedClassReferences) shouldBe
              collected(macroDerivedClassRefs, c)
            checked += 1
          }
          for (t <- schema.types.values) {
            collected(MetaReferenceCollectors.typeRefs, t) shouldBe collected(macroTypeRefs, t)
            inlined(t)(InlineWalks.references.walk(_, _)) shouldBe collected(macroTypeRefs, t)
            checked += 1
          }
          for (e <- schema.enums.values) {
            collected(MetaReferenceCollectors.enumRefs, e) shouldBe collected(macroEnumRefs, e)
            inlined(e)(InlineWalks.references.walk(_, _)) shouldBe collected(macroEnumRefs, e)
            checked += 1
          }
          for (f <- schema.functions.values) {
            collected(MetaReferenceCollectors.functionRefs, f) shouldBe
              collected(macroFunctionRefs, f)
            inlined(f)(InlineWalks.references.walk(_, _)) shouldBe collected(macroFunctionRefs, f)
            checked += 1
          }
        }
        info(
          s"${sv.schemas.size} schemas, $checked elements, $problems problems, " +
            s"$references slot references, $hits paths",
        )
      }
  }
}
