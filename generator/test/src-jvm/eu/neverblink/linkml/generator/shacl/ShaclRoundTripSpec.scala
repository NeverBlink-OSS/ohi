package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.importwarnings.RenamedTerm
import eu.neverblink.linkml.generator.owl.OwlCorpusSpec
import eu.neverblink.linkml.generator.rdfs.RdfsGenerator
import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.schemaview.*
import eu.neverblink.linkml.tests.{ModelCatalogue, ModelCatalogueSpec}
import org.eclipse.rdf4j.rio.RDFFormat
import org.eclipse.rdf4j.sail.shacl.ShaclValidator
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

/** Takes the SHACL of every catalogue model through the importer and back, to see what survives the
  * trip.
  */
class ShaclRoundTripSpec extends AnyWordSpec, Matchers, ModelCatalogueSpec {
  import ShaclRoundTripSpec.*

  override val skipInstances: Map[(String, String), String] = ShaclRoundTripSpec.skipTests

  "ShaclImporter" should {
    for entry <- ModelCatalogue.all :+ ModelCatalogue.kitchenSink do
      s"read back the SHACL of '${entry.name}'" when {
        lazy val ttl = ShaclGenerator(using entry.model).serialize()
        lazy val imported =
          ShaclImporter().importWithWarnings(ByteArrayInputStream(ttl.getBytes(UTF_8)))
        lazy val reimported = ShaclImporter().load(imported.schema) match {
          case Right(sv) => sv
          case Left(issues) =>
            fail(s"The schema does not load: $issues\n${yamlOf(imported)}")
        }
        lazy val back = ShaclGenerator(using reimported).serialize()

        "read all of it" in {
          // Names that clash get another one, which doesn't change the shapes
          val unread = imported.report.warnings.filterNot(_.isInstanceOf[RenamedTerm])
          withClue(s"$ttl\n") {
            unread.map(_.detail.get) shouldBe empty
          }
        }

        "give a schema without new problems" in {
          val before = entry.model.validationProblems.map(_.getClass).toSet
          val added = reimported.validationProblems.filterNot(p => before(p.getClass))
          withClue(yamlOf(imported)) {
            added shouldBe empty
          }
        }

        "give the same shapes on a second trip" in {
          processSkip(entry.name, "second trip")
          val (original, again) = (canonical(ttl), canonical(back))
          val missing = (original -- again).toSeq.sorted
          val extra = (again -- original).toSeq.sorted
          if missing.nonEmpty || extra.nonEmpty then
            fail(
              (missing.take(8).map("- " + _) ++ extra.take(8).map("+ " + _)).mkString("\n") +
                s"\n\n${yamlOf(imported)}",
            )
        }

        lazy val targets = targetClasses(ttl)

        "give the slots of the classes it was written from" in {
          processSkip(entry.name, "slots")
          val ids = identifiers(entry.model)
          val problems = OwlCorpusSpec.differences(
            "schema",
            slotsOf(entry.model, targets, ids),
            slotsOf(reimported, targets, ids),
          )
          if problems.nonEmpty then
            fail(problems.take(10).mkString("\n") + s"\n\n${yamlOf(imported)}")
        }

        "give the classes the parents they had" in {
          processSkip(entry.name, "parents")
          val problems = OwlCorpusSpec.differences(
            "schema",
            parentsOf(entry.model, targets),
            parentsOf(reimported, targets),
          )
          if problems.nonEmpty then
            fail(problems.take(10).mkString("\n") + s"\n\n${yamlOf(imported)}")
        }

        lazy val rdfs = RdfsGenerator(using entry.model).serialize()
        lazy val validators = Seq(ttl, back).map { shapes =>
          ShaclValidator.builder().withShapes(shapes, RDFFormat.TURTLE).build()
        }
        for instance <- (entry.validInstances ++ entry.invalidInstances).filter(_.turtle.isDefined)
            .distinct
        do
          s"give shapes that check the instance '${instance.name}' the same way" in {
            val data = rdfs + instance.turtle.get + instance.context.getOrElse("")
            val Seq(before, after) =
              validators.map(_.validate(data, RDFFormat.TURTLE).conforms())
            after shouldBe before
          }
      }
  }
}

object ShaclRoundTripSpec {

  private val overridden =
    "SHACL has no class hierarchy. The importer finds a parent by the property shapes that its " +
      "subclasses share with it, but this subclass changes all of them with `slot_usage`"

  /** Tests of a model that fail, by model and test, with the reason. */
  val skipTests: Map[(String, String), String] = Map(
    ("allOfInheritance", "parents") -> overridden,
    ("allOfMixins", "parents") -> overridden,
    ("allOfNoneOfChain", "parents") -> overridden,
    ("anyOfChain", "parents") -> overridden,
    ("anyOfClassRanges", "parents") -> overridden,
    ("anyOfMixins", "parents") -> overridden,
    ("anyOfNarrowing", "parents") -> overridden,
    ("anyOfWidening", "parents") -> overridden,
    ("exactlyOneOfInheritance", "parents") -> overridden,
    ("exactlyOneOfMixins", "parents") -> overridden,
    ("exactlyOneOfWidening", "parents") -> overridden,
    ("noneOfInheritance", "parents") -> overridden,
    ("noneOfMixins", "parents") -> overridden,
    ("importedOverride", "parents") -> overridden,
    ("mixinFacets", "parents") -> overridden,
    ("rangeOverride", "parents") -> overridden,
    ("kitchen_sink", "parents") ->
      ("The classes with the mixin `HasAliases` rank their slots, so their shapes of `aliases` " +
        "have an `sh:order`, and none shares the mixin's shape"),
    ("listCardinality", "slots") ->
      ("SHACL can't tell a multivalued slot with at most one value from a single-valued one: both " +
        "have `sh:maxCount 1`"),
  )

  def yamlOf(result: eu.neverblink.linkml.generator.SchemaImporter.Result): String =
    OwlCorpusSpec.yamlOf(result.schema) + result.warnings.mkString("\n")

  /** The triples of a shapes graph, with each blank node written out as the triples about it, so
    * two graphs with the same shapes have the same set.
    *
    * @param byContent
    *   Whether to write out property shapes with IRIs too, and leave out their own triples. Then
    *   only what a class checks matters, not which IRI each of its property shapes has.
    */
  def canonical(ttl: String, byContent: Boolean = false): Set[String] = {
    val sink = CollectingRdfSink()
    TurtleParser.parse(ttl, sink)
    val about = sink.triples.groupBy(_.subj)
    val propertyShapes: Set[Node] =
      if byContent then sink.triples.collect { case Triple(_, Shacl.property, o) => o }.toSet
      else Set.empty
    def expand(r: Resource, depth: Int): String =
      if depth > 32 then "[...]"
      else
        about.getOrElse(r, Nil).map(t => s"${term(t.pred, 0)} ${term(t.obj, depth + 1)}")
          .sorted.mkString("[ ", " ; ", " ]")
    def term(n: Node, depth: Int): String = n match {
      case b: AnyBlankNode => expand(b, depth)
      case i: Iri if propertyShapes(i) => expand(i, depth)
      case Iri(v) => s"<$v>"
      case Literal(v, d) => s"\"$v\"^^<${d.value}>"
      case LanguageLiteral(v, l) => s"\"$v\"@$l"
    }
    sink.triples.filter(t => t.subj.isInstanceOf[Iri] && !propertyShapes(t.subj))
      .map(t => s"<${t.subj.asInstanceOf[Iri].value}> ${term(t.pred, 0)} ${term(t.obj, 0)}").toSet
  }

  /** The classes that have a node shape: the generator leaves out a shape that checks nothing. */
  def targetClasses(ttl: String): Set[String] = {
    val sink = CollectingRdfSink()
    TurtleParser.parse(ttl, sink)
    sink.triples.collect { case Triple(_, Shacl.targetClass, Iri(c)) => c }.toSet
  }

  /** The ancestors of each of the classes that are also among them, all by URI. */
  def parentsOf(sv: SchemaView, classes: Set[String]): Map[String, Set[String]] =
    sv.classes.values.filter(c => classes(c.uriStr)).map { cv =>
      cv.uriStr -> cv.ancestorsWithSelf.filterNot(_ eq cv).map(_.uriStr).filter(classes).toSet
    }.toMap

  /** The identifiers, by class URI and slot URI. */
  def identifiers(sv: SchemaView): Set[(String, String)] =
    sv.classes.values.flatMap { cv =>
      cv.attributeViews.values.filter(_.slotView.slot.identifier).map(av =>
        cv.uriStr -> av.slotView.uriStr,
      )
    }.toSet

  /** What SHACL can say about the slots of each of the classes, by class URI and slot URI.
    *
    *   - A range is its URI, and an enum the URIs of its values. A type whose values are IRIs is
    *     `IRI`, and one of texts in languages `langstring`.
    *   - The bounds and the pattern combine those of the slot and its type.
    *   - The number of values is a minimum and a maximum. That of the `identifiers` is left out, as
    *     SHACL can't say which slot is the identifier.
    */
  def slotsOf(
      sv: SchemaView,
      classes: Set[String],
      identifiers: Set[(String, String)],
  ): Map[String, Any] =
    sv.classes.values.filter(c => classes(c.uriStr)).map { cv =>
      def ranges(av: AttributeView) =
        (if av.rangeAlternatives.isEmpty then Seq(av) else av.rangeAlternatives).map {
          case c: ClassInlineAttributeView => c.classView.uriStr
          case c: ClassReferenceAttributeView => c.classView.uriStr
          case t: TypeAttributeView =>
            if t.typeView.isIri || t.implicitPrefix.isDefined then "IRI"
            else if t.typeView.runtimeType eq LocalizedTextType then "langstring"
            else t.typeView.uriStr
          case e: EnumAttributeView => e.enumView.derivedValues.map(_.uriStr).toSet
          case _: AnyView => "Any"
        }.toSet
      cv.uriStr -> cv.attributeViews.values.filterNot(_.slotView.slot.designatesType).map { av =>
        val slot = av.slotView.slot
        val (pattern, min, max) = av match {
          case t: TypeAttributeView =>
            (
              t.pattern.map(_.linkml),
              t.minimumValue.map(_.value.strip),
              t.maximumValue.map(_.value.strip),
            )
          case _ =>
            (
              slot.pattern,
              slot.minimumValue.map(_.value.strip),
              slot.maximumValue.map(_.value.strip),
            )
        }
        val count =
          if identifiers((cv.uriStr, av.slotView.uriStr)) then None
          else
            Some(
              slot.minimumCardinality.orElse(slot.exactCardinality)
                .orElse(Option.when(slot.required)(1)) ->
                slot.maximumCardinality.orElse(slot.exactCardinality)
                  .orElse(Option.when(!slot.multivalued)(1)),
            )
        av.slotView.uriStr -> Map(
          "ranges" -> ranges(av),
          "multivalued" -> slot.multivalued,
          "count" -> count,
          "pattern" -> pattern,
          "minimum_value" -> min,
          "maximum_value" -> max,
        )
      }.toMap
    }.toMap
}
