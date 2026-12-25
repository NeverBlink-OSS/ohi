package eu.neverblink.linkml.javabridge.catalog

import catalog.Catalog
import org.scalatest.wordspec.AnyWordSpec

/** Runs the checks that `GenerateCatalog` writes for each class of the test model catalogue. */
class CatalogSpec extends AnyWordSpec {
  for (model <- Catalog.all) do
    s"The Java bridge of ${model.path}" should {
      for (name, check) <- model.checks do s"convert $name" in check()

      "have the getters and setters of the Java generator" in {
        assert(model.differences == known.getOrElse(model.path, Nil))
      }
    }

  /** The accessors of the Java generator that the bridge has differently, by model. */
  private lazy val known: Map[String, Seq[String]] = Map(
    // The Scala classes have the type of the `range`, and don't look at `any_of`
    "/models/booleanExpressions/anyOf/" -> both("Item", "Value: Object"),
    "/models/booleanExpressions/anyOfChain/" -> both("Base", "Value: Object"),
    "/models/booleanExpressions/anyOfClassRanges/" -> both("Base", "Target: Object"),
    "/models/booleanExpressions/anyOfEnums/" -> both("Shirt", "Size: Object"),
    "/models/booleanExpressions/anyOfInlinedList/" -> both("Robot", "Messages: List<Object>"),
    "/models/booleanExpressions/anyOfMixins/" ->
      (both("Base", "Value: Object") ++ both("Mixin", "Value: Object")),
    "/models/booleanExpressions/anyOfMultivalued/" -> both("Bag", "Values: List<Object>"),
    "/models/booleanExpressions/anyOfNarrowing/" -> both("Base", "Value: Object"),
    "/models/booleanExpressions/anyOfTypeOrClass/" -> both("Book", "Author: Object"),
    "/models/booleanExpressions/anyOfWidening/" -> both("Base", "Value: Object"),
    "/models/booleanExpressions/memberCardinality/" -> both("Bag", "Values: List<Object>"),
    "/models/booleanExpressions/nestedExpressions/" -> both("Item", "Size: Object"),
    // A class or mixin can give a slot another alias. The Scala field keeps its name.
    "/models/slotUsage/importedOverride/" -> both("Item", "DisplayLabel: String"),
    "/models/slotUsage/mixinFacets/" ->
      (both("Thing", "Number: Long") ++ both("WithAlias", "Number: Long")),
    // The bridge has no functions and no document classes
    "/models/functions/basic/" -> Seq("NotFoundError.getError: NotFound"),
    "/models/functions/returns/" ->
      Seq("ClosedError.getError: Closed", "UnavailableError.getError: Unavailable"),
    "/models/treeRootAs/compactDict/" ->
      Seq("TreeRootAsCompactDictDocument.getRoot: Map<String, SomeClass>"),
    "/models/treeRootAs/list/" -> Seq("TreeRootAsListDocument.getRoot: List<SomeClass>"),
    "/models/treeRootAs/simpleDict/" ->
      Seq("TreeRootAsSimpleDictDocument.getRoot: Map<String, SomeClass>"),
  )

  /** The getter and the setter of a field. */
  private def both(cls: String, field: String): Seq[String] =
    Seq(s"$cls.get$field", s"$cls.set$field")
}
