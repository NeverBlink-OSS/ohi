package eu.neverblink.linkml.generator.rust

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class CfgResolverSpec extends AnyWordSpec, Matchers {
  private val features = Map("serde" -> true, "pyo3" -> false)

  private def resolve(code: String): String = CfgResolver.resolve(code, features)

  "CfgResolver" should {
    "remove the attribute and keep the item when the condition is true" in {
      resolve(
        "#[cfg(feature = \"serde\")]\nuse serde::{Serialize, Deserialize};\nstruct A;\n",
      ) shouldBe
        "use serde::{Serialize, Deserialize};\nstruct A;\n"
    }

    "remove the attribute and the whole item when the condition is false" in {
      val code =
        """struct A;
          |
          |#[cfg(feature = "pyo3")]
          |impl<'a, 'py> FromPyObject<'a, 'py> for A {
          |    fn f() -> &'static str { "}" }
          |}
          |
          |#[cfg(feature = "pyo3")]
          |use pyo3::{prelude::*, FromPyObject};
          |struct B;
          |""".stripMargin
      resolve(code) shouldBe "struct A;\n\nstruct B;\n"
    }

    "remove a field of a tuple struct" in {
      resolve(
        "pub struct A(\n    #[cfg(feature = \"serde\")] pub Value,\n    #[cfg(not(feature = \"serde\"))] pub (),\n);\n",
      ) shouldBe "pub struct A(\n    pub Value,\n);\n"
    }

    "turn a cfg_attr into its attribute when true, and remove it when false" in {
      resolve(
        "    #[cfg_attr(feature = \"serde\", serde(rename = \"a, b\"))]\n    #[cfg_attr(feature = \"pyo3\", pyclass)]\n    a: i64,\n",
      ) shouldBe "    #[serde(rename = \"a, b\")]\n    a: i64,\n"
    }

    "evaluate all, any and not, and keep conditions on unknown features" in {
      resolve(
        "#[cfg(all(feature = \"serde\", feature = \"pyo3\"))]\nfn a() {}\nfn b() {}\n",
      ) shouldBe
        "fn b() {}\n"
      resolve("#[cfg(any(feature = \"serde\", feature = \"pyo3\"))]\nfn a() {}\n") shouldBe
        "fn a() {}\n"
      resolve("#[cfg(feature = \"stubgen\")]\nfn a() {}\n") shouldBe
        "#[cfg(feature = \"stubgen\")]\nfn a() {}\n"
      resolve("#[cfg(all(feature = \"serde\", feature = \"stubgen\"))]\nfn a() {}\n") shouldBe
        "#[cfg(all(feature = \"serde\", feature = \"stubgen\"))]\nfn a() {}\n"
    }
  }
}
