package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.rdf.codec.RdfDecodeError
import org.eclipse.rdf4j.model.impl.{LinkedHashModel, SimpleValueFactory}
import org.eclipse.rdf4j.model.util.Models
import org.eclipse.rdf4j.model.vocabulary.XSD
import org.eclipse.rdf4j.model.{Literal, Model, Statement}
import org.eclipse.rdf4j.rio.{RDFFormat, Rio}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.io.StringReader
import scala.jdk.CollectionConverters.*

/** Checks the codecs of [[RdfCodecDerivation]] against the `data.ttl` files of the model catalogue.
  *
  * A valid file must be written again as the same graph, except for the lexical form of floats, and
  * must hold the value that the YAML codec reads from the `data.json` next to it. An invalid file
  * must not be read, unless it only breaks a constraint that the codecs don't check. A `data.json`
  * without Turtle must survive being written as RDF and read back.
  *
  * JVM-only: it needs the Scala compiler and RDF4J.
  */
class RdfCodecSpec extends AnyWordSpec, Matchers {
  import RdfCatalogue.*
  import RdfCodecSpec.*

  "RdfCodecDerivation" should {
    for model <- models do
      s"generate codecs for the model '${model.entry.name}'" when {
        def driver: Driver = {
          model.problem.foreach(cancel(_))
          driverOf(model)
        }
        "they compile" in {
          compilerErrors(model) shouldBe None
        }
        for instance <- model.entry.validInstances.distinct do
          s"valid instance '${instance.name}'" in {
            val d = driver
            val fromJson = instance.json.flatMap(d.fromJson)
            instance.turtle.foreach { turtle =>
              val value = d.decode(turtle)
              val written = d.encode(value)
              withClue(s"$value was written as:\n$written\n") {
                val id = (model.entry.name, instance.name)
                val expected = parse(turtle)
                Models.isomorphic(
                  if withFalse(id) then withoutFalse(expected) else expected,
                  parse(written),
                ) shouldBe true
              }
              fromJson.foreach(j => withClue("From JSON: ")(value shouldBe j))
            }
            fromJson.foreach { value =>
              val written = d.encode(value)
              withClue(s"Written as:\n$written\n")(d.decode(written) shouldBe value)
            }
          }
        for
          instance <- model.entry.invalidInstances.distinct
          turtle <- instance.turtle
        do
          unchecked.get((model.entry.name, instance.name)) match {
            case Some(reason) =>
              s"read the invalid instance '${instance.name}': $reason" in {
                val d = driver
                noException should be thrownBy d.decode(turtle)
              }
            case None =>
              s"reject the invalid instance '${instance.name}'" in {
                val d = driver
                an[RdfDecodeError] should be thrownBy d.decode(turtle)
              }
          }
      }
  }

  "The models without a codec" should {
    "be the ones whose fields can't tell apart the ranges of a slot" in {
      models.filter(m =>
        m.problem.isDefined && m.entry.validInstances.exists(_.turtle.isDefined),
      ).map(_.entry.name).toSet shouldBe withoutCodec
    }
  }
}

object RdfCodecSpec {

  /** Models with `any_of` ranges, whose fields are plain strings. */
  val withoutCodec: Set[String] = Set(
    "anyOf",
    "anyOfChain",
    "anyOfClassRanges",
    "anyOfEnums",
    "anyOfInlinedList",
    "anyOfMixins",
    "anyOfMultivalued",
    "anyOfNarrowing",
    "anyOfTypeOrClass",
    "anyOfWidening",
    "memberCardinality",
    "nestedExpressions",
    "unionRange",
  )

  /** Instances that state that an optional boolean is false. Its field is a `Boolean`, which is
    * also false when the slot is absent, so it isn't written.
    */
  private val withFalse: Set[(String, String)] =
    Set("library" -> "full", "typeDesignator2" -> "mixed")

  /** Invalid instances that the codecs read, with what they don't check. */
  val unchecked: Map[(String, String), String] = {
    val constraints = "constraints on values aren't checked"
    val itemCount = "the number of values in a list isn't checked"
    val target = "the class of a referenced object isn't checked"
    Seq(
      constraints -> Seq(
        "allOf" -> "matchesFirstOnly",
        "allOfInheritance" -> "failsBase",
        "allOfInheritance" -> "failsSlotUsage",
        "allOfMixins" -> "failsBase",
        "allOfMixins" -> "failsMixin",
        "allOfNoneOfChain" -> "failsBaseAllOf",
        "allOfNoneOfChain" -> "failsBaseNoneOf",
        "allOfNoneOfChain" -> "failsChildNoneOf",
        "allOfNoneOfChain" -> "failsGrandchildNoneOf",
        "exactlyOneOf" -> "matchesBoth",
        "exactlyOneOf" -> "matchesNone",
        "exactlyOneOfInheritance" -> "matchesBothInBase",
        "exactlyOneOfInheritance" -> "matchesNone",
        "exactlyOneOfMixins" -> "matchesBothInBase",
        "exactlyOneOfMixins" -> "matchesNoneInMixin",
        "exactlyOneOfWidening" -> "matchesBothInBase",
        "exactlyOneOfWidening" -> "matchesNoneInSlotUsage",
        "noneOf" -> "matchesMember",
        "noneOfInheritance" -> "matchesBase",
        "noneOfInheritance" -> "matchesSlotUsage",
        "noneOfMixins" -> "matchesBase",
        "noneOfMixins" -> "matchesMixin",
        "constraints" -> "floatAboveMaximum",
        "constraints" -> "intBelowMinimum",
        "constraints" -> "stringNotMatchingPattern",
        "equalsStringIn" -> "colorNotInList",
        "equalsStringIn" -> "homepageNotInList",
        "equalsStringIn" -> "kindNotEqualsString",
        "equalsStringIn" -> "statusNotInTypeList",
        "equalsStringIn" -> "tagNotInList",
        "identifiedLangString" -> "tooLongPlain",
        "identifiedLangString" -> "tooShort",
        "identifiedLangString" -> "tooShortInLanguage",
        "langString" -> "tooLongInLanguage",
        "mixinFacets" -> "tooLarge",
        "rangeOverride" -> "badPattern",
      ),
      itemCount -> Seq(
        "cardinalityExplicit" -> "exactlyTwoTooFew",
        "cardinalityExplicit" -> "exactlyTwoTooMany",
        "cardinalityExplicit" -> "oneToThreeMissing",
        "cardinalityExplicit" -> "oneToThreeTooMany",
      ),
      target -> Seq("unionRangeReference" -> "baseOnly"),
    ).flatMap((reason, instances) => instances.map(_ -> reason)).toMap
  }

  private val vf = SimpleValueFactory.getInstance()

  /** Parses Turtle, with every float in one lexical form. */
  private def parse(turtle: String): Model = {
    val model = Rio.parse(StringReader(turtle), RdfCatalogue.Base, RDFFormat.TURTLE)
    LinkedHashModel(model.asScala.map(normalized).asJavaCollection)
  }

  private def normalized(st: Statement): Statement = st.getObject match {
    case l: Literal if l.getDatatype == XSD.FLOAT =>
      vf.createStatement(st.getSubject, st.getPredicate, vf.createLiteral(l.floatValue))
    case _ => st
  }

  private def withoutFalse(model: Model): Model =
    LinkedHashModel(
      model.asScala.filterNot(_.getObject == vf.createLiteral(false)).asJavaCollection,
    )
}
