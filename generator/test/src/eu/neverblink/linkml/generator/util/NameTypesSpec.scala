package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.generator.neo4j.{Label, RelType}
import eu.neverblink.linkml.runtime.FullIri
import eu.neverblink.linkml.schemaview.{
  AliasedName,
  Case,
  ClassName,
  ClassView,
  SlotName,
  ValueText,
}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/** Checks that the compiler rejects mixed-up names. */
class NameTypesSpec extends AnyWordSpec, Matchers {
  val label: Label = Label("Person")
  val relType: RelType = RelType("KNOWS")
  val cls: ClassName = label.className
  val slot: SlotName = SlotName.from(relType.base)
  val classOfLabel: Map[Label, ClassName] = Map(label -> cls)
  val fields: Map[DataName, TargetName] = Map.empty
  val classes: Map[ClassName, ClassView] = Map.empty
  val meanings: Map[AliasedName, FullIri] = Map.empty
  val valueText: ValueText = ValueText("in_active")
  val text: String = "Person"

  "Name types" should {
    "allow the intended conversions" in {
      classOfLabel(label) shouldBe cls
      Case.baseToPascal(Case.base(cls)) shouldBe "Person"
      (cls: String) shouldBe "Person"
    }

    "keep source names away from Case.base and from schema names" in {
      "Case.base(label)" shouldNot typeCheck
      "val c: ClassName = label" shouldNot typeCheck
      "val s: String = label" shouldNot typeCheck
      "val l: Label = relType" shouldNot typeCheck
    }

    "keep classes, slots and the original classes apart" in {
      "val c: ClassName = slot" shouldNot typeCheck
      "val c: ClassName = OriginalClass(\"Person\")" shouldNot typeCheck
      "classOfLabel(cls)" shouldNot typeCheck
      "classOfLabel(relType)" shouldNot typeCheck
    }

    "turn the name of one element into another kind only on purpose" in {
      "ClassName(slot)" shouldNot typeCheck
      "SlotName(cls.baseName)" shouldNot typeCheck
      "ClassName(TargetName(text))" shouldNot typeCheck
      ClassName.narrow(slot) shouldBe "knows"
      ClassName(text) shouldBe "Person"
    }

    "case only base names" in {
      "Case.baseToPascal(cls)" shouldNot typeCheck
      "Case.baseToPascal(Case.baseToPascal(Case.base(cls)))" shouldNot typeCheck
    }

    "keep names in generated code apart from names in data and in the schema" in {
      "fields(TargetName(\"x\"))" shouldNot typeCheck
      "fields(slot)" shouldNot typeCheck
      "val d: DataName = slot" shouldNot typeCheck
      "val t: TargetName = cls" shouldNot typeCheck
    }

    "look up an element by a literal or by a name of its kind" in {
      classes.get("Person") shouldBe None
      classes.get(cls) shouldBe None
      "classes.get(text)" shouldNot typeCheck
      "classes.get(slot)" shouldNot typeCheck
      "classes.get(EnumName(text))" shouldNot typeCheck
    }

    "keep the text of a permissible value apart from its alias" in {
      meanings.get("in-active") shouldBe None
      "meanings.get(valueText)" shouldNot typeCheck
      "val s: String = valueText" shouldNot typeCheck
      "val v: ValueText = AliasedName(text)" shouldNot typeCheck
    }

    "take only full IRIs" in {
      val iri: FullIri = "https://example.org/Person"
      (iri: String) shouldBe "https://example.org/Person"
      "val i: FullIri = \"ex:Person\"" shouldNot typeCheck
      "val i: FullIri = text" shouldNot typeCheck
      "val i: FullIri = cls" shouldNot typeCheck
    }

    "be strings at runtime" in {
      (label: Any) shouldBe a[String]
      (cls: Any) shouldBe a[String]
      (valueText: Any) shouldBe a[String]
    }
  }
}
