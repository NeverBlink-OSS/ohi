package eu.neverblink.linkml.generator.translation

import eu.neverblink.linkml.schemaview.{Case, ClassName, EnumName, SchemaView, SlotName, TypeName}
import org.scalacheck.Gen
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

class RenamesFuzzingSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {
  val word: Gen[String] = Gen.nonEmptyStringOf(Gen.alphaLowerChar)
  val num: Gen[String] = Gen.nonEmptyStringOf(Gen.numChar)
  val mixed: Gen[String] = Gen.nonEmptyStringOf(Gen.oneOf(Gen.alphaLowerChar, Gen.numChar))
  val baseNameGen: Gen[String] = Gen.nonEmptyListOf(Gen.oneOf(word, num, mixed)).map {
    // a number joins the word before it if that ends in a letter
    _.reduce((a, b) => if b.forall(_.isDigit) && a.last.isLetter then a + b else s"${a}_$b")
  }.retryUntil(_.length <= 1000) // YAML doesn't allow keys of more than 1024 characters

  val nonBaseNameGen: Gen[String] =
    Gen.stringOf(Gen.asciiPrintableChar.filter(_ != '"')).filter(_.nonEmpty)
  val camelNameGen: Gen[String] = Gen.alphaNumStr

  // TODO LNK-220: uri is aliasing
  val renamerNames: Seq[String] = TranslationGenerator.targets.filterNot(_ == "uri")

  def schemaWithNames(
      className: String = "Class",
      classAttributeName: String = "class_slot",
      typeName: String = "type",
      slotName: String = "slot",
      enumName: String = "Enum",
      enumValueName: String = "ENUM_VALUE",
  ): SchemaView = SchemaView.loadSchemaViewFromString(
    s"""id: urn:fuzz
       |name: fuzz
       |
       |classes:
       |  "$className":
       |    attributes:
       |      "$classAttributeName":
       |        range: "$typeName"
       |    slots:
       |      - "$slotName"
       |
       |enums:
       |  "$enumName":
       |    permissible_values:
       |      "$enumValueName": {}
       |
       |types:
       |  "$typeName":
       |    base: str
       |
       |slots:
       |  "$slotName":
       |    range: "$enumName"
       |
       |
       |""".stripMargin,
  ).getOrElse(fail("bad schema"))

  for renamerName <- renamerNames do
    s"Renamer for $renamerName" should {
      def renamer(using SchemaView) = TranslationGenerator.resolveRenames(renamerName)

      // Python names can't start with a digit, so they get a prefix: `field_2nd` and `v2nd`
      def withPrefix(prefix: String, name: String): String =
        if renamerName == "pydantic" && name.head.isDigit then Case.base(prefix + name) else name

      "handle base names" when {
        "classes" in {
          forAll(baseNameGen) { name =>
            given sv: SchemaView = schemaWithNames(className = name)
            Case.base(renamer.className(sv.classes(ClassName(name)))) shouldBe name
          }
        }
        "types" in {
          forAll(baseNameGen) { name =>
            given sv: SchemaView = schemaWithNames(typeName = name)
            Case.base(renamer.typeName(sv.types(TypeName(name)))) shouldBe name
          }
        }
        "enums" in {
          forAll(baseNameGen) { name =>
            given sv: SchemaView = schemaWithNames(enumName = name)
            Case.base(renamer.enumName(sv.enums(EnumName(name)))) shouldBe name
          }
        }
        "slot" in {
          forAll(baseNameGen) { name =>
            given sv: SchemaView = schemaWithNames(slotName = name)
            Case.base(renamer.slotName(sv.slotDefinitions(SlotName(name)))) shouldBe withPrefix(
              "field_",
              name,
            )
          }
        }
        "class attribute" in {
          forAll(baseNameGen) { name =>
            given sv: SchemaView = schemaWithNames(classAttributeName = name)
            val classView = sv.classes("Class")
            Case.base(
              renamer.classAttributeName(classView, classView.cls.attributes(name)),
            ) shouldBe withPrefix("field_", name)
          }
        }
        "enum permissible value" in {
          forAll(baseNameGen) { name =>
            given sv: SchemaView = schemaWithNames(enumValueName = name)
            val enumView = sv.enums("Enum")
            Case.base(
              renamer.permissibleValueName(enumView, enumView.derivedValues.head.pv),
            ) shouldBe withPrefix("v", name)
          }
        }
      }

      "handle user-provided names" when {
        "classes" in {
          forAll(baseNameGen) { nonBase =>
            val name = Case.base(nonBase)
            given sv: SchemaView = schemaWithNames(className = name)
            Case.base(renamer.className(sv.classes(ClassName(name: String)))) shouldBe name
          }
        }
        "types" in {
          forAll(baseNameGen) { nonBase =>
            val name = Case.base(nonBase)
            given sv: SchemaView = schemaWithNames(typeName = name)
            Case.base(renamer.typeName(sv.types(TypeName(name: String)))) shouldBe name
          }
        }
        "enums" in {
          forAll(baseNameGen) { nonBase =>
            val name = Case.base(nonBase)
            given sv: SchemaView = schemaWithNames(enumName = name)
            Case.base(renamer.enumName(sv.enums(EnumName(name: String)))) shouldBe name
          }
        }
        "slot" in {
          forAll(baseNameGen) { nonBase =>
            val name = Case.base(nonBase)
            given sv: SchemaView = schemaWithNames(slotName = name)
            Case.base(
              renamer.slotName(sv.slotDefinitions(SlotName(name: String))),
            ) shouldBe withPrefix("field_", name)
          }
        }
        "class attribute" in {
          forAll(baseNameGen) { nonBase =>
            val name = Case.base(nonBase)
            given sv: SchemaView = schemaWithNames(classAttributeName = name)
            val classView = sv.classes("Class")
            Case.base(
              renamer.classAttributeName(classView, classView.cls.attributes(name)),
            ) shouldBe withPrefix("field_", name)
          }
        }
        "enum permissible value" in {
          forAll(baseNameGen) { nonBase =>
            val name = Case.base(nonBase)
            given sv: SchemaView = schemaWithNames(enumValueName = name)
            val enumView = sv.enums("Enum")
            Case.base(
              renamer.permissibleValueName(enumView, enumView.derivedValues.head.pv),
            ) shouldBe withPrefix("v", name)
          }
        }
      }
    }
}
