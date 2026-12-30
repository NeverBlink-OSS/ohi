package eu.neverblink.linkml.generator.rust

import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.*

/** Names in the generated Rust:
  *   - classes, enums and enum variants: PascalCase, such as `NamedThing` for `named thing`
  *   - slots, types and functions: the name with `_` for spaces and `-`, such as `has_part` for
  *     `has part`, as in LinkML-Py
  *
  * A name that is a Rust keyword gets a trailing `_`, such as `type_`. So does a slot named after a
  * Python keyword, as the Python bindings use the field names.
  *
  * A slot gets no type alias if another item has its name, though [[slotName]] still gives the
  * field name.
  *
  * The generated crate has no functions, so [[functionName]] gives the name that a Rust function
  * would have.
  */
final class RustRenamer(using SchemaView) extends Renamer {
  import RustRenamer.*

  def className(el: ClassView): TargetName = pascal(el.baseName)

  def slotName(el: SlotView): TargetName = field(el.name)

  def typeName(el: TypeView): TargetName = snake(el.name)

  def enumName(el: EnumView): TargetName = pascal(el.baseName)

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    variantName(pv.text)

  def functionName(el: FunctionView): TargetName = snake(el.name)

  /** The key of a slot in serialized data: its name, even if the field got a trailing `_`. */
  def serdeName(slot: SlotView): String = underscore(slot.name)

  /** A slot in serialized data as a value of a slot with `subproperty_of`: its CURIE if `asUri`,
    * and its name otherwise.
    */
  def subpropertyDataName(slot: SlotView, asUri: Boolean): DataName =
    DataName(
      if !asUri then underscore(slot.name)
      else Option(slot.definingPrefixes.compactOrNull(slot.uriStr)).getOrElse(slot.uriStr),
    )

  /** The name of the enum of the slots that a slot with `subproperty_of` can hold, such as
    * `PredicateEnum`.
    */
  def subpropertyEnumName(slot: SlotView): TargetName =
    TargetName(pascal(slot.baseName) + "Enum")

  /** The name of the `OrSubtype` enum of a class, such as `NamedThingOrSubtype`. */
  def subtypeEnumName(cls: ClassView): TargetName = subtypeEnumOf(className(cls))

  /** The name of the module with the union enums of a class's slots, such as `named_thing_utl`. */
  def unionModuleName(cls: ClassView): TargetName = TargetName(identifier(cls.baseName + "_utl"))

  /** The name of the function that loads a YAML file into a class, such as `load_yaml_zoo`. */
  def loaderName(cls: ClassView): TargetName = TargetName("load_yaml_" + cls.baseName)
}

object RustRenamer {

  /** Strict and reserved Rust keywords of the 2021 edition, which the generated crate uses. `gen`
    * is reserved only from the 2024 edition.
    *
    * @see
    *   https://doc.rust-lang.org/reference/keywords.html
    */
  val keywords: Set[String] = Set(
    "as",
    "async",
    "await",
    "break",
    "const",
    "continue",
    "crate",
    "dyn",
    "else",
    "enum",
    "extern",
    "false",
    "fn",
    "for",
    "if",
    "impl",
    "in",
    "let",
    "loop",
    "match",
    "mod",
    "move",
    "mut",
    "pub",
    "ref",
    "return",
    "self",
    "Self",
    "static",
    "struct",
    "super",
    "trait",
    "true",
    "try",
    "type",
    "unsafe",
    "use",
    "where",
    "while",
    "abstract",
    "become",
    "box",
    "do",
    "final",
    "macro",
    "override",
    "priv",
    "typeof",
    "unsized",
    "virtual",
    "yield",
  )

  /** Python keywords, which can't be the names of fields in the Python bindings. */
  private val pythonKeywords: Set[String] = Set(
    "False",
    "None",
    "True",
    "and",
    "as",
    "assert",
    "async",
    "await",
    "break",
    "class",
    "continue",
    "def",
    "del",
    "elif",
    "else",
    "except",
    "finally",
    "for",
    "from",
    "global",
    "if",
    "import",
    "in",
    "is",
    "lambda",
    "nonlocal",
    "not",
    "or",
    "pass",
    "raise",
    "return",
    "try",
    "while",
    "with",
    "yield",
  )

  /** Rust types and crates used in generated code, with their full names. */
  val outsideNames: Map[String, String] = Seq(
    "::std::string::String",
    "::std::vec::Vec",
    "::std::option::Option",
    "::std::option::Option::None",
    "::std::option::Option::Some",
    "::std::boxed::Box",
    "::std::result::Result",
    "::std::result::Result::Err",
    "::std::result::Result::Ok",
    "::std::collections::BTreeMap",
    "::std::collections::HashMap",
    "::core::clone::Clone",
    "::core::convert::From",
    "::core::default::Default",
    "::core::primitive::bool",
    "::core::primitive::f64",
    "::core::primitive::i64",
    "::core::primitive::str",
    "::chrono::DateTime",
    "::chrono::FixedOffset",
    "::chrono::NaiveDate",
    "::merge::Merge",
    "::pyo3::Bound",
    "::pyo3::FromPyObject",
    "::pyo3::IntoPyObject",
    "::pyo3::Py",
    "::pyo3::PyAny",
    "::pyo3::PyErr",
    "::pyo3::PyResult",
    "::pyo3::Python",
    "::pyo3::types::PyModule",
    "::serde::Deserialize",
    "::serde::Serialize",
    "::serde_json::Value",
    "crate::poly_containers::MapRef",
    "crate::poly_containers::SeqRef",
  ).map(path => path.substring(path.lastIndexOf(':') + 1) -> path).toMap ++
    Seq("chrono", "core", "merge", "pyo3", "serde", "serde_json", "std")
      .map(crate => s"$crate::" -> s"::$crate::")

  /** The name of an enum variant for a permissible value or a slot. */
  def variantName(text: String): TargetName = pascal(Case.base(text))

  /** The name of the `OrSubtype` enum of the struct with the given name. */
  def subtypeEnumOf(struct: String): TargetName = TargetName(struct + "OrSubtype")

  /** The name of the union enum of a slot, such as `value_range`. */
  def unionEnumOf(slot: TargetName): TargetName = TargetName(slot + "_range")

  /** LinkML-Py's `underscore`: whitespace becomes `_`, `-` becomes `_` and `,` is dropped. */
  def underscore(text: String): String =
    text.strip.replaceAll("\\s+", "_").replace(",", "").replace('-', '_')

  private def pascal(baseName: BaseName): TargetName = protect(
    identifier(Case.baseToPascal(baseName)),
  )

  private def snake(name: ElementName): TargetName = protect(identifier(underscore(name)))

  private def field(name: SlotName): TargetName = {
    val field = identifier(underscore(name))
    protect(if pythonKeywords(field) then field + "_" else field)
  }

  /** [[name]] with every character that can't be in a Rust identifier replaced by `_`, a `_` in
    * front of a leading digit, and a `V` in front of a name of only `_`, which Rust reserves.
    */
  private def identifier(name: String): String = {
    val replaced = name.map(c => if isIdentifierChar(c) then c else '_')
    if replaced.forall(_ == '_') then "V" + replaced
    else if replaced.head.isDigit then "_" + replaced
    else replaced
  }

  private[rust] def isIdentifierChar(c: Char): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'

  private def protect(name: String): TargetName =
    TargetName(if keywords(name) then name + "_" else name)
}
