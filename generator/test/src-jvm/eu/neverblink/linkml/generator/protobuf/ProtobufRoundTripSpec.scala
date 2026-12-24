package eu.neverblink.linkml.generator.protobuf

import com.google.protobuf.InvalidProtocolBufferException
import eu.neverblink.linkml.generator.DumpChecks.sameJson
import eu.neverblink.linkml.generator.protobuf.ProtoModel.{Enc, Label, Scalar}
import eu.neverblink.linkml.proto.{GeneratedProto, ProtoDecodeError, ProtoWriter, WireType}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.util.{Failure, Success, Try}

/** Checks the protobuf schemas and the protobuf codecs of the Scala classes with the catalogue,
  * against protobuf's own implementation, protobuf-java.
  *
  * For each model, the `.proto` file must compile with protoc. Each valid document's LinkML JSON is
  * turned into protobuf JSON with [[ProtoJson]], and protobuf-java, which rejects unknown keys,
  * must parse it. The Scala codec must decode those bytes, encode the value to bytes that decode to
  * the same value, and protobuf-java must read those bytes as the same JSON. Where the classes have
  * a YAML codec, the value must also equal what it reads from the JSON.
  *
  * Each invalid document must be rejected: by protobuf-java as protobuf JSON, or by the Scala codec
  * as bytes. The codec checks required slots, types, enum values and type designators, but not
  * constraints on values.
  */
class ProtobufRoundTripSpec extends AnyWordSpec, Matchers {
  import ProtobufCatalogue.*

  private val stringSlot =
    "The Scala class holds this slot as a string, so its message does too, and a string can't " +
      "hold an object"

  /** Valid documents whose protobuf JSON can't be parsed, by model and document. */
  private val notInProtoJson: Map[(String, String), String] = Map(
    "anyOfClassRanges" -> "command" -> stringSlot,
    "anyOfInlinedList" -> "both" -> stringSlot,
    "anyOfTypeOrClass" -> "object" -> stringSlot,
  )

  /** Valid documents that protobuf-java writes back as other JSON. */
  private val notExact: Map[(String, String), String] = {
    val asString =
      "The Scala class holds this slot as a string, so a number or boolean in it comes back as a " +
        "string"
    val reference =
      "A reference is a string in the Scala class, so an integer identifier comes back as a string"
    Seq(
      "anyOf" -> "boolean",
      "anyOf" -> "integer",
      "anyOfChain" -> "integer",
      "anyOfEnums" -> "integer",
      "anyOfMixins" -> "integer",
      "anyOfMultivalued" -> "mixed",
      "anyOfNarrowing" -> "boolean",
      "anyOfNarrowing" -> "integer",
      "anyOfWidening" -> "integer",
      "memberCardinality" -> "twoIntegers",
      "nestedExpressions" -> "smallInteger",
    ).map(_ -> asString).toMap + ("referenceInteger" -> "instance" -> reference)
  }

  /** Invalid documents that are read. */
  private val invalidAccepted: Map[(String, String), String] = {
    val expressions = "Not checked: any_of, all_of, exactly_one_of and none_of"
    val constraints = "Not checked: constraints on values, such as ranges, patterns and lengths"
    val itemCount = "Not checked: the number of items in a list"
    val allowedStrings = "Not checked: the string values that a slot or type allows"
    val dates = "Not checked: the form of a date"
    val lenient =
      "protobuf-java's JSON parser reads a number or boolean where a string is expected, and a " +
        "number written as a string, so this is valid protobuf JSON"
    val referenceAsString =
      "A reference is a string in the Scala class, whatever the type of the identifier"
    def all(reason: String, docs: (String, String)*) = docs.map(_ -> reason)
    (all(
      expressions,
      "allOf" -> "matchesFirstOnly",
      "allOfInheritance" -> "failsBase",
      "allOfInheritance" -> "failsSlotUsage",
      "allOfMixins" -> "failsBase",
      "allOfMixins" -> "failsMixin",
      "allOfNoneOfChain" -> "failsBaseAllOf",
      "allOfNoneOfChain" -> "failsBaseNoneOf",
      "allOfNoneOfChain" -> "failsChildNoneOf",
      "allOfNoneOfChain" -> "failsGrandchildNoneOf",
      "anyOf" -> "string",
      "anyOfChain" -> "booleanNotInGrandchild",
      "anyOfChain" -> "stringNotInChild",
      "anyOfEnums" -> "boolean",
      "anyOfEnums" -> "unknownValue",
      "anyOfMixins" -> "booleanNotInBase",
      "anyOfMixins" -> "stringNotInMixin",
      "anyOfMultivalued" -> "oneString",
      "anyOfNarrowing" -> "stringFromBase",
      "anyOfTypeOrClass" -> "integer",
      "anyOfWidening" -> "booleanNotInBase",
      "anyOfWidening" -> "stringNotInSlotUsage",
      "exactlyOneOf" -> "matchesBoth",
      "exactlyOneOf" -> "matchesNone",
      "exactlyOneOfInheritance" -> "matchesBothInBase",
      "exactlyOneOfInheritance" -> "matchesNone",
      "exactlyOneOfMixins" -> "matchesBothInBase",
      "exactlyOneOfMixins" -> "matchesNoneInMixin",
      "exactlyOneOfWidening" -> "matchesBothInBase",
      "exactlyOneOfWidening" -> "matchesNoneInSlotUsage",
      "memberCardinality" -> "integerAndString",
      "memberCardinality" -> "oneInteger",
      "memberCardinality" -> "twoStrings",
      "nestedExpressions" -> "largeInteger",
      "noneOf" -> "matchesMember",
      "noneOfInheritance" -> "matchesBase",
      "noneOfInheritance" -> "matchesSlotUsage",
      "noneOfMixins" -> "matchesBase",
      "noneOfMixins" -> "matchesMixin",
      "unionRange" -> "float",
    ) ++ all(
      constraints,
      "constraints" -> "floatAboveMaximum",
      "constraints" -> "intBelowMinimum",
      "constraints" -> "stringNotMatchingPattern",
      "constraintsOnTypes" -> "floatAboveMaximum",
      "constraintsOnTypes" -> "intBelowMinimum",
      "constraintsOnTypes" -> "stringNotMatchingPattern",
      "identifiedLangString" -> "tooLongPlain",
      "identifiedLangString" -> "tooShort",
      "identifiedLangString" -> "tooShortInLanguage",
      "langString" -> "tooLongInLanguage",
      "mixinFacets" -> "tooLarge",
      "rangeOverride" -> "badPattern",
      "typeDerivation" -> "excessiveCount",
      "typeDerivation" -> "lowercaseCode",
      "typeDerivation" -> "negativeCount",
      "unionOf" -> "badPattern",
      "unionOf" -> "negative",
    ) ++ all(
      itemCount,
      "cardinalityExplicit" -> "exactlyTwoTooFew",
      "cardinalityExplicit" -> "exactlyTwoTooMany",
      "cardinalityExplicit" -> "oneToThreeTooMany",
      "listCardinality" -> "twoItems",
    ) ++ all(
      allowedStrings,
      "equalsStringIn" -> "colorNotInList",
      "equalsStringIn" -> "homepageNotInList",
      "equalsStringIn" -> "kindNotEqualsString",
      "equalsStringIn" -> "statusNotInTypeList",
      "equalsStringIn" -> "tagNotInList",
    ) ++ all(
      lenient,
      "explicitInlineImplicitlyAsList" -> "wrongValue",
      "explicitInlineImplicitlyAsSimpleDict" -> "wrongValue",
      "multivaluedReference" -> "nonString",
      "reference" -> "nonString",
      "typeDerivation" -> "numericPayload",
      "typed" -> "notString",
      "listDocument" -> "wrongType",
      "compactDictDocument" -> "wrongType",
      "simpleDictDocument" -> "number",
    ) ++ all(dates, "typed" -> "notDate") ++
      all(referenceAsString, "referenceInteger" -> "nonInteger")).toMap
  }

  private def driverOf(e: Entry): Driver = {
    requireProtoc()
    e.scalaSources match {
      case Left(reason) => cancel(reason)
      case Right(_) =>
    }
    driver(e) match {
      case Left(errors) => fail(s"The generated Scala doesn't compile:\n$errors")
      case Right(d) => d
    }
  }

  private def descriptorOf(e: Entry): Unit =
    e.descriptor.left.foreach(err => fail(s"protoc failed:\n$err\n${e.protoText.get}"))

  private def checkValid(e: Entry, name: String, json: String): Unit = {
    val d = driverOf(e)
    descriptorOf(e)
    val protoJson = ProtoJson.fromLinkml(e.protoModel, json)
    val official = Try(e.officialFromJson(protoJson)) match {
      case Success(b) => b
      case Failure(err) =>
        notInProtoJson.get((e.name, name)).foreach(cancel(_))
        fail(s"protobuf-java can't parse the protobuf JSON $protoJson: $err")
    }
    val value = d.decode(official)
    val bytes = d.encode(value)
    withClue("Decoding the encoded value: ")(d.decode(bytes) shouldBe value)
    val printed = e.officialToJson(bytes)
    if !notExact.contains((e.name, name)) then
      withClue(s"protobuf-java reads the encoded value as\n$printed\nnot as\n$protoJson\n") {
        sameJson(printed, protoJson) shouldBe true
      }
    if d.hasYaml then {
      val fromYaml = Try(d.yamlDecode(json)) match {
        case Success(v) => v
        case Failure(err) => fail(s"The YAML codec can't read the valid document: $err", err)
      }
      withClue("The YAML codec reads another value from the JSON: ")(value shouldBe fromYaml)
    }
  }

  private def checkInvalid(e: Entry, name: String, json: String): Unit = {
    val d = driverOf(e)
    descriptorOf(e)
    val protoJson = ProtoJson.fromLinkml(e.protoModel, json)
    Try(e.officialFromJson(protoJson)) match {
      case Failure(_: InvalidProtocolBufferException) => // Not valid protobuf JSON of the message
      case Failure(other) => fail(s"protobuf-java failed with another error: $other", other)
      case Success(bytes) =>
        Try(d.decode(bytes)) match {
          case Failure(_: ProtoDecodeError) =>
          case Failure(other) => fail(s"Decoding failed with another error: $other", other)
          case Success(v) =>
            invalidAccepted.get((e.name, name)).foreach(cancel(_))
            fail(s"It decoded as $v")
        }
    }
  }

  "The protobuf generator" should {
    for e <- entries do
      s"write a schema that protoc compiles for model '${e.name}'" in {
        requireProtoc()
        descriptorOf(e)
      }
  }

  "The protobuf codec" should {
    for e <- entries do
      s"read and write documents of model '${e.name}'" when {
        for (name, json) <- e.model.valid.distinct do
          s"valid document '$name'" in checkValid(e, name, json)
        for (name, json) <- e.model.invalid.distinct do
          s"invalid document '$name'" in checkInvalid(e, name, json)
      }

    "read a map entry that has only a key as one with the default value" in {
      requireProtoc()
      // Root fields that are maps, with the bytes of a valid document to add entries to
      val candidates = for
        e <- entries
        if Try(e.scalaSources.isRight && e.descriptor.isRight).getOrElse(false)
        root <- e.protoModel.root.map(e.protoModel.messageByName).toSeq
        f <- root.fields.filter(f => f.label.isInstanceOf[Label.MapOf] && f.enc != Enc.Mixed)
        d <- driver(e).toOption.toSeq
        official <- e.model.valid.iterator
          .flatMap((_, json) =>
            Try(e.officialFromJson(ProtoJson.fromLinkml(e.protoModel, json))).toOption,
          )
          .find(b => Try(d.decode(b)).isSuccess)
          .toSeq
      yield (e, f, d, official)
      candidates should not be empty
      for (e, f, d, official) <- candidates do {
        def withEntry(writeValue: ProtoWriter => Unit): Array[Byte] = {
          val w = new ProtoWriter()
          GeneratedProto.writeNested(w, f.number) { w =>
            w.writeTag(1, WireType.Len)
            w.writeString("only-key")
            writeValue(w)
          }
          official ++ w.toByteArray
        }
        // The value field set to the protobuf default of its type
        val defaultValue = withEntry { w =>
          f.enc match {
            case Enc.Prim(Scalar.Str, _) | Enc.EnumText(_) =>
              w.writeTag(2, WireType.Len)
              w.writeString("")
            case Enc.Prim(Scalar.Int32 | Scalar.Bool, _) | Enc.EnumNumber(_, _) =>
              w.writeTag(2, WireType.Varint)
              w.writeVarint32(0)
            case Enc.Prim(Scalar.Float, _) =>
              w.writeTag(2, WireType.I32)
              w.writeFixed32(0)
            case Enc.Prim(Scalar.Double, _) =>
              w.writeTag(2, WireType.I64)
              w.writeFixed64(0L)
            case Enc.Msg(_, _) | Enc.Json(_) =>
              w.writeTag(2, WireType.Len)
              w.writeVarint32(0)
            case Enc.Mixed => fail("Mixed fields are not maps")
          }
        }
        // Decoding can fail, for example when the default is not a valid value; then both must fail
        // the same way
        def outcome(bytes: Array[Byte]) = Try(d.decode(bytes)).toEither.left.map(_.getMessage)
        withClue(s"Model '${e.name}', field '${f.key}': ")(
          outcome(withEntry(_ => ())) shouldBe outcome(defaultValue),
        )
      }
    }
  }
}
