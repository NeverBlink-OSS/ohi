package eu.neverblink.linkml.generator.rust

import eu.neverblink.linkml.generator.options.{RustGeneratorOptions, RustPython}
import eu.neverblink.linkml.generator.pydantic.PydanticGenerator.pyString
import eu.neverblink.linkml.generator.util.{code, codeMargin, margin, GeneratedHeader, OutsideNames}
import eu.neverblink.linkml.schemaview.SchemaView

import scala.collection.mutable
import scala.util.matching.Regex

/** Writes the files of a [[Crate]]. */
private[rust] final class RustWriter(crate: Crate, options: RustGeneratorOptions)(using
    sv: SchemaView,
    names: OutsideNames,
) {
  import RustWriter.*

  private val header = GeneratedHeader("//")

  // The code for serde, PyO3 and type stubs is generated only when its option is on. PyO3 also
  // needs the serde code.
  private val pyo3 = options.python != RustPython.None
  private val stubgen = options.python == RustPython.Pyo3Stubs
  private val serde = options.serde || pyo3

  // Whether code for a feature that is off was left out of `lib`, or removed from a part of it
  private var removed = false

  /** [[item]], code that starts with a `#[cfg(...)]` line for a feature, if the feature is [[on]].
    * Otherwise [[CfgResolver]] would remove it, so it isn't written at all.
    */
  private def when(on: Boolean)(item: => String): String =
    if on then item
    else {
      removed = true
      ""
    }

  /** [[code]], a part of `lib`, with the conditions on [[features]] resolved, as resolving all of
    * `lib` would.
    */
  private def resolved(code: String, features: Map[String, Boolean]): String = {
    val (text, removedHere) = CfgResolver.resolveItems(code, features)
    removed ||= removedHere
    text
  }

  /** The files of the crate, as pairs of path and content. The code of the options that are on is
    * behind Cargo features. The code of the options that are off isn't generated.
    */
  def crateFiles: Seq[(String, String)] = {
    val src = if options.handwrittenLib then "src/generated" else "src"
    val main = if options.handwrittenLib then "mod.rs" else "lib.rs"
    val features = crateFeatures
    val code = Seq(s"$src/$main" -> lib(singleFile = false, features)) ++
      (Option.when(serde)(s"$src/serde_utils.rs" -> (header + RustSupport.serdeUtils)) ++ Seq(
        s"$src/poly.rs" -> poly,
        s"$src/poly_containers.rs" -> (header + RustSupport.polyContainers),
      ) ++ Option.when(stubgen)(s"$src/stub_utils.rs" -> (header + RustSupport.stubUtils)) ++
        Option.when(stubgen)("src/bin/stub_gen.rs" -> stubGen) ++
        Option.when(options.handwrittenLib)("src/lib.rs" -> libShim))
        .map((path, text) => path -> CfgResolver.resolve(text, features))
    (Seq("Cargo.toml" -> cargoToml(code.map(_._2))) ++
      Option.when(pyo3)("pyproject.toml" -> pyprojectToml)) ++ code
  }

  /** The whole crate as one file, with the serde helpers in it and without the traits. The file
    * goes into a crate of your own, so it has no Cargo features: it has the code of the options
    * that are on, and not of the others.
    */
  def singleFile: String = lib(singleFile = true, singleFileFeatures)

  private def singleFileFeatures: Map[String, Boolean] =
    Map("serde" -> serde, "pyo3" -> pyo3, "stubgen" -> stubgen)

  /** The features that are off. Their code is removed from the crate. */
  private def crateFeatures: Map[String, Boolean] = singleFileFeatures.filterNot(_._2)

  /** The crates that [[code]] refers to. */
  def dependencies(code: Seq[String]): Seq[RustImport] = {
    val imports = crate.imports.filter(_.version.isDefined).distinctBy(_.crate)
    val names = imports.map(_.crate.replace('-', '_'))
    // `name::` or `use name`. One search for all the names, as a search for each is much slower
    val used = mutable.HashSet.empty[String]
    for c <- code do {
      var i = c.indexOf("::")
      while i >= 0 do {
        names.foreach(n => if c.startsWith(n, i - n.length) then used += n)
        i = c.indexOf("::", i + 1)
      }
      i = c.indexOf("use ")
      while i >= 0 do {
        names.foreach(n => if c.startsWith(n, i + 4) then used += n)
        i = c.indexOf("use ", i + 1)
      }
    }
    imports.filter(i => used(i.crate.replace('-', '_')))
  }

  /** `lib.rs`, or the single file, with the conditions on [[features]] resolved. It imports only
    * what the resolved code still uses.
    */
  private def lib(singleFile: Boolean, features: Map[String, Boolean]): String = {
    val body = StringBuilder("// Types\n\n")
    crate.types.foreach((_, t) => body ++= typeAlias(t))
    if crate.usesLocalizedText then
      body ++= "\n" ++= resolved(names.in(RustSupport.localizedText), features)
    if crate.slots.nonEmpty then {
      body ++= "\n/// A type alias for each slot.\npub mod slots {\n"
      body ++= "    #[allow(unused_imports)]\n    use super::*;\n\n"
      crate.slots.foreach((_, s) => body ++= "    " ++= typeAlias(s))
      body ++= "}\n"
    }
    body ++= "\n// Enums\n\n"
    crate.enums.foreach {
      case (_, e: RustEnum) => body ++= rustEnum(e) ++= stubDefault(e.name) ++= "\n"
      case (_, t: TypeAlias) => body ++= typeAlias(t) ++= "\n"
    }
    crate.subpropertyEnums.foreach((_, e) => body ++= rustEnum(e) ++= "\n")
    body ++= "// Classes\n\n"
    crate.classes.foreach((_, c) =>
      body ++= rustClass(c, features) ++= stubDefault(c.name) ++= "\n",
    )
    val structs = crate.classes.collect { case (_, s: RustClass.Struct) => s }
    if structs.exists(_.merge) then body ++= names.in(RustSupport.overwriteExceptNone)
    if structs.exists(_.properties.exists(p => p.merge && mergeStrategy(p) == optionMapMerge)) then
      body ++= names.in(RustSupport.optionMapOverwrite)
    if stubgen then
      body ++= "\n#[cfg(feature = \"stubgen\")]\ndefine_stub_info_gatherer!(stub_info);\n"
    if pyo3 then body ++= pyModule(structs)
    val (resolvedBody, removedFromBody) = CfgResolver.resolveItems(body.result(), features)
    val code =
      if removed || removedFromBody then CfgResolver.collapseBlankLines(resolvedBody)
      else resolvedBody

    val out = StringBuilder(header)
    out ++= "\n#![allow(non_camel_case_types)]\n\n"
    // Not every schema uses every helper, and the unused ones must not cause warnings
    if singleFile then
      out ++= "#[cfg(feature = \"serde\")]\n#[allow(dead_code)]\n" ++=
        s"mod serde_utils {\n${RustSupport.serdeUtils}}\n"
    else {
      out ++= "#[cfg(feature = \"serde\")]\n#[allow(dead_code)]\nmod serde_utils;\n"
      out ++= "pub mod poly;\npub mod poly_containers;\n"
      if stubgen then out ++= "#[cfg(feature = \"stubgen\")]\npub mod stub_utils;\n"
    }
    out ++= "\n"
    crate.imports.foreach(i => out ++= useLine(i, code))
    val headerLength = out.length
    out ++= "\n" ++= code
    CfgResolver.resolve(out.result(), features, upTo = headerLength)
  }

  /** A `use` line for the objects of an import that [[code]] uses outside comments, or an empty
    * string if it uses none of them.
    */
  private def useLine(i: RustImport, code: String): String = {
    val module = i.module.replace('-', '_')
    val objects = i.objects.filter {
      case "prelude::*" => containsOutsideComments(code, "feature = \"pyo3\"")
      case o =>
        val name = o.split("::").last
        !names.clashes(name) && namesWithoutPath(code, name)
    }
    // Calling a trait's methods needs an import, even if the code uses its full name
    val traits = traitsWithMethods.getOrElse(module, Nil).filter(names.rewritten).map(t =>
      featureGate(i.feature) + s"#[allow(unused_imports)]\nuse $module::$t as _;\n",
    )
    val path = objects match {
      case Seq() => None
      case Seq(one) => Some(s"$module::$one")
      case many => Some(s"$module::{${many.mkString(", ")}}")
    }
    path.fold("")(p => featureGate(i.feature) + s"use $p;\n") + traits.mkString
  }

  /** The type alias. Skips `Default` if there are type stubs. See: [[stubDefault]]. */
  private def typeAlias(t: TypeAlias): String =
    if stubgen && t.name == "Default" then "" else s"pub type ${t.name} = ${t.target};\n"

  private def pyModule(structs: Seq[RustClass.Struct]): String = {
    val signature =
      if options.handwrittenLib then
        code"pub fn register_pymodule(m: &Bound<'_, PyModule>) -> PyResult<()> {"
      else
        code"#[pymodule]\n#[pyo3(name = \"${crate.name}\")]\n" +
          code"fn ${crate.name}(m: &Bound<'_, PyModule>) -> PyResult<()> {"
    val classes = structs.map(s => s"    m.add_class::<${s.name}>()?;\n").mkString
    code"\n#[cfg(feature = \"pyo3\")]\n$signature\n$classes    Ok(())\n}\n"
  }

  // Enums

  private def rustEnum(e: RustEnum): String = {
    val name = e.name
    val variants = e.values.map((v, text) =>
      doc(e.valueDescriptions.get(v), "    ") +
        code"    #[cfg_attr(feature = \"serde\", serde(rename = ${rustString(text)}))]\n    $v,\n",
    ).mkString
    val display =
      e.values.map((v, text) => s"            $name::$v => f.write_str(${rustString(text)}),\n")
        .mkString
    val toPython =
      e.values.map((v, text) => s"            $name::$v => ${rustString(text)},\n").mkString
    val fromPython = e.values.map { (v, text) =>
      val pattern = Seq(text, v).distinct.map(rustString).mkString(" | ")
      code"                $pattern => Ok($name::$v),\n"
    }.mkString
    val stubType =
      rustString(e.values.map((_, text) => pyString(text)).mkString("typing.Literal[", ", ", "]"))
    doc(e.description) + codeMargin"""#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
       |#[cfg_attr(feature = "serde", derive(Serialize, Deserialize))]
       |pub enum $name {
       |$variants}
       |
       |impl core::fmt::Display for $name {
       |    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
       |        match self {
       |$display        }
       |    }
       |}
       |
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'py> IntoPyObject<'py> for $name {
       |    type Target = PyAny;
       |    type Output = Bound<'py, PyAny>;
       |    type Error = PyErr;
       |    fn into_pyobject(self, py: Python<'py>) -> Result<Bound<'py, PyAny>, PyErr> {
       |        let s: &str = match self {
       |$toPython        };
       |        Ok(pyo3::types::PyString::new(py, s).into_any())
       |    }
       |}
       |""")}
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'a, 'py> FromPyObject<'a, 'py> for $name {
       |    type Error = PyErr;
       |    fn extract(ob: pyo3::Borrowed<'a, 'py, pyo3::types::PyAny>) -> pyo3::PyResult<Self> {
       |        if let Ok(s) = ob.extract::<&str>() {
       |            match s {
       |${fromPython}                _ => Err(PyErr::new::<pyo3::exceptions::PyValueError, _>(
       |                    format!("invalid value for $name: {}", s),
       |                )),
       |            }
       |        } else {
       |            Err(PyErr::new::<pyo3::exceptions::PyTypeError, _>(
       |                concat!("expected str for ", stringify!($name)),
       |            ))
       |        }
       |    }
       |}
       |""")}
       |${when(stubgen)(codeMargin"""#[cfg(feature = "stubgen")]
       |impl ::pyo3_stub_gen::PyStubType for $name {
       |    fn type_output() -> ::pyo3_stub_gen::TypeInfo {
       |        ::pyo3_stub_gen::TypeInfo::with_module($stubType, "typing".into())
       |    }
       |}
       |""")}
       |${when(stubgen)(codeMargin"""#[cfg(feature = "stubgen")]
       |impl ::pyo3_stub_gen::runtime::PyRuntimeType for $name {
       |    fn runtime_type_object(py: pyo3::Python<'_>) -> pyo3::PyResult<pyo3::Bound<'_, pyo3::PyAny>> {
       |        // Enums are exposed to Python as plain strings.
       |        Ok(py.get_type::<pyo3::types::PyString>().into_any())
       |    }
       |}
       |""")}"""
  }

  // Classes

  private def rustClass(c: RustClass, features: Map[String, Boolean]): String = c match {
    case RustClass.Any(name) => resolved(RustSupport.anything(name), features)
    case RustClass.AnyAlias(name, target) => s"pub type $name = $target;\n"
    case s: RustClass.Struct =>
      unionModule(s) + struct(s) + s.keyValue.fold("")(keyValue(s.name, _)) +
        s.subtypes.fold("")(subtypeEnum)
  }

  private def unionModule(s: RustClass.Struct): String =
    if s.unions.isEmpty then ""
    else
      s"pub mod ${s.unionModule} {\n    use super::*;\n\n${s.unions.map(slotUnion).mkString("\n")}}\n\n"

  private def slotUnion(u: SlotUnion): String = {
    val name = u.name
    val variants = u.ranges.map((v, t) => s"    $v($t),\n").mkString
    lazy val extract = u.ranges.map { (v, t) =>
      codeMargin"""        if let Ok(val) = ob.extract::<$t>() {
         |            return Ok($name::$v(val));
         |        }
         |"""
    }.mkString
    lazy val toPython = u.ranges.map { (v, _) =>
      code"            $name::$v(val) => Ok(val.into_pyobject(py).map(move |b| " +
        code"<pyo3::Bound<'_, _> as Clone>::clone(&b).into_any())?),\n"
    }.mkString
    indent(codeMargin"""#[derive(Debug, Clone, PartialEq)]
       |#[cfg_attr(feature = "serde", derive(Serialize, Deserialize))]
       |#[cfg_attr(feature = "serde", serde(untagged))]
       |pub enum $name {
       |$variants}
       |
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'a, 'py> FromPyObject<'a, 'py> for $name {
       |    type Error = PyErr;
       |    fn extract(ob: pyo3::Borrowed<'a, 'py, pyo3::types::PyAny>) -> pyo3::PyResult<Self> {
       |$extract        Err(PyErr::new::<pyo3::exceptions::PyTypeError, _>(
       |            "invalid ${u.slotName}",
       |        ))
       |    }
       |}
       |""")}
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'py> IntoPyObject<'py> for $name {
       |    type Target = PyAny;
       |    type Output = Bound<'py, PyAny>;
       |    type Error = PyErr;
       |
       |    fn into_pyobject(self, py: Python<'py>) -> Result<Bound<'py, PyAny>, PyErr> {
       |        match self {
       |$toPython        }
       |    }
       |}
       |""")}${boxConversions(name, s"invalid ${u.slotName}")}
       |${when(stubgen)(codeMargin"""#[cfg(feature = "stubgen")]
       |::pyo3_stub_gen::impl_stub_type!($name = ${u.ranges.map(_._2).mkString(" | ")});
       |""")}""")
  }

  private def struct(s: RustClass.Struct): String = {
    val name = s.name
    val out = StringBuilder(doc(s.description))
    // A struct whose fields are all optional or have an `ifabsent` value has a Default. It is
    // derived if every field is `None` in it.
    val defaults = s.properties.exists(_.default.isDefined)
    val hasDefault = s.properties.forall(p => p.range.optional || p.default.isDefined)
    val derives = if hasDefault && !defaults then code", Default" else ""
    out ++= code"#[derive(Debug, Clone, PartialEq$derives)]\n"
    out ++= code"#[cfg_attr(feature = \"serde\", derive(Serialize, Deserialize))]\n"
    if stubgen then out ++= "#[cfg_attr(feature = \"stubgen\", gen_stub_pyclass)]\n"
    out ++= when(pyo3)(
      "#[cfg_attr(feature = \"pyo3\", pyclass(subclass, get_all, set_all, from_py_object))]\n",
    )
    if s.merge then out ++= code"#[derive(Merge)]\n"
    out ++= s"pub struct $name {\n"
    out ++= s.properties.map(p => indent(property(p, name))).mkString(",\n")
    out ++= (if s.properties.isEmpty then "}\n" else "\n}\n")
    out ++= constructor(s)
    if defaults then out ++= defaultFunctions(s)
    if hasDefault && defaults then out ++= defaultImpl(s)
    if s.properties.nonEmpty then {
      // The required parameters come first, as Python needs the ones with defaults last
      val params = s.properties.filterNot(_.range.optional) ++ s.properties.filter(_.range.optional)
      val signature =
        params.map(p => if p.range.optional then s"${p.name}=None" else p.name).mkString(", ")
      val scope = stubScope
      // Imports in the scope hide schema elements with the same names
      def inScope(tpe: String) =
        if scope.contains(tpe) && names.clashes(tpe) then s"self::$tpe" else tpe
      val arguments = params.map { p =>
        s"${p.name}: ${p.range.copy(tpe = inScope(p.range.tpe)).constructorType}"
      }.mkString(", ")
      val conversions = params.flatMap(p =>
        p.range.constructorConversion(p.name).map(c => s"        let ${p.name} = $c;\n"),
      ).mkString
      val stubMethods =
        if stubgen then "#[cfg_attr(feature = \"stubgen\", gen_stub_pymethods)]\n" else ""
      out ++= codeMargin"""
         |${when(pyo3)(margin"""#[cfg(feature = "pyo3")]
         |${withScope(
            scope,
            margin"""$stubMethods#[pymethods]
         |impl ${inScope(name)} {
         |    #[new]
         |    #[pyo3(signature = ($signature))]
         |    #[allow(clippy::too_many_arguments)]
         |    fn py_new($arguments) -> Self {
         |$conversions        ${inScope(name)} { ${params.map(_.name).mkString(", ")} }
         |    }
         |}
         |""",
          )}""")}
         |${boxConversions(name, s"invalid $name")}         |"""
      if s.merge then out ++= codeMargin"""
         |impl $name {
         |    pub fn merge_with(&mut self, other: &$name) {
         |        self.merge(other.clone())
         |    }
         |}
         |"""
    }
    out.result()
  }

  /** Short names used by the `gen_stub_pymethods` macro that clash with the schema. */
  private def stubScope: Seq[String] = {
    val used = Seq("Option", "String")
    if stubgen && used.exists(names.clashes) then used else Nil
  }

  /** Puts [[item]] in its own scope, where the names in [[scope]] are the Rust types. */
  private def withScope(scope: Seq[String], item: String): String =
    if scope.isEmpty then item
    else {
      val imports =
        scope.map(n => s"#[allow(unused_imports)]\nuse ${RustRenamer.outsideNames(n)};\n").mkString
      s"const _: () = {\n${indent(s"$imports\n$item")}};\n"
    }

  /** The `gen_stub_pyclass` macro calls `Default::default()`. If the schema has a struct or enum
    * `Default`, this adds the function to it. Aliases can't have functions, so [[typeAlias]] skips
    * an alias named `Default`.
    */
  private def stubDefault(name: String): String =
    if name != "Default" then ""
    else when(stubgen)("""
        |#[cfg(feature = "stubgen")]
        |impl Default {
        |    pub(crate) fn default() -> ::pyo3_stub_gen::ModuleRef {
        |        ::core::default::Default::default()
        |    }
        |}
        |""".stripMargin)

  /** A `new` function that takes the required fields and sets the optional ones to their `ifabsent`
    * value or `None`.
    */
  private def constructor(s: RustClass.Struct): String = {
    val required = s.properties.filterNot(_.range.optional)
    val parameters = required.map(p => s"${p.name}: ${p.range.fieldType}").mkString(", ")
    val fields = s.properties.map(p =>
      if p.range.optional then s"${p.name}: ${optionalDefault(p)}" else p.name,
    )
    val value =
      if fields.isEmpty then s"${s.name} {}" else s"${s.name} { ${fields.mkString(", ")} }"
    val unset =
      if s.properties.exists(p => p.range.optional && p.default.isDefined) then
        "their `ifabsent` value or `None`"
      else "`None`"
    val description =
      if required.isEmpty then s"/// A `${s.name}` with all its fields set to $unset."
      else s"/// A `${s.name}` with the given required fields, and the optional ones set to $unset."
    val allow = if required.sizeIs > 7 then "    #[allow(clippy::too_many_arguments)]\n" else ""
    codeMargin"""
       |impl ${s.name} {
       |    $description
       |$allow    pub fn new($parameters) -> Self {
       |        $value
       |    }
       |}
       |"""
  }

  /** The value of an optional field that the data leaves out. */
  private def optionalDefault(p: RustProperty): String =
    p.default.fold(code"None")(d => code"Some($d)")

  /** The value of a field with an `ifabsent` value that the data leaves out. */
  private def defaultValue(p: RustProperty): Option[String] =
    if p.range.optional then p.default.map(d => code"Some($d)") else p.default

  /** The name of the function that serde calls for a field that the data leaves out. */
  private def defaultFunction(p: RustProperty): String = s"default_${p.name.stripPrefix("r#")}"

  /** A function for each field with an `ifabsent` value, which serde calls when the data leaves the
    * field out.
    */
  private def defaultFunctions(s: RustClass.Struct): String = {
    val functions = s.properties.flatMap(p =>
      defaultValue(p).map(value =>
        s"    fn ${defaultFunction(p)}() -> ${p.range.fieldType} {\n        $value\n    }\n",
      ),
    )
    code"\n#[cfg(feature = \"serde\")]\nimpl ${s.name} {\n${functions.mkString("\n")}}\n"
  }

  /** The `Default` of a struct whose fields are all optional or have an `ifabsent` value. */
  private def defaultImpl(s: RustClass.Struct): String = {
    val fields =
      s.properties.map(p => s"            ${p.name}: ${defaultValue(p).getOrElse(code"None")},\n")
    codeMargin"""
       |impl Default for ${s.name} {
       |    fn default() -> Self {
       |        ${s.name} {
       |${fields.mkString}        }
       |    }
       |}
       |"""
  }

  private def property(p: RustProperty, struct: String): String = {
    val out = StringBuilder(doc(p.description))
    if p.merge then out ++= s"#[merge(${names.in(mergeStrategy(p))})]\n"
    val optional = if p.range.optional then "_optional" else ""
    def serdeWith(helper: String) =
      codeMargin"""#[cfg_attr(feature = "serde", serde(
         |    deserialize_with = "serde_utils::deserialize_$helper$optional",
         |    serialize_with = "serde_utils::serialize_$helper$optional"
         |))]
         |"""
    (p.isKeyValue, p.container, p.inlining) match {
      // For `inlined_as_list`: reading accepts a list or a dict, and writing writes a list
      case (true, Some(Container.List), SlotInline.Inline) =>
        out ++= serdeAttribute(
          s"deserialize_with = \"serde_utils::deserialize_inlined_dict_list$optional\"",
        )
      case (true, Some(Container.Mapping), SlotInline.Inline) =>
        out ++= serdeWith("inlined_dict_map")
      // Reading also accepts a single value instead of a list. Writing always writes a list.
      case (false, Some(Container.List), SlotInline.Primitive) =>
        out ++= serdeAttribute(
          s"deserialize_with = \"serde_utils::deserialize_primitive_list_or_single_value$optional\"",
        )
      case _ =>
    }
    // A required field must be in the data, and is always written, even as an empty list. A field
    // with an `ifabsent` value takes it when the data leaves the field out.
    if p.default.isDefined then
      out ++= serdeAttribute(s"default = \"$struct::${defaultFunction(p)}\"")
    else if p.range.optional then out ++= serdeAttribute("default")
    p.rename.foreach(r => out ++= serdeAttribute(s"rename = ${rustString(r)}"))
    p.alias.foreach(a => out ++= serdeAttribute(s"alias = ${rustString(a)}"))
    if p.range.optional then
      out ++= serdeAttribute(s"skip_serializing_if = \"${names("Option")}::is_none\"")
    out ++= s"pub ${p.name}: ${p.range.fieldType}"
    out.result()
  }

  private def serdeAttribute(attribute: String): String =
    code"#[cfg_attr(feature = \"serde\", serde($attribute))]\n"

  private def keyValue(name: String, kv: KeyValue): String = {
    def insertKey = codeMargin"""        let key_value = serde_json::to_value(&k)
       |            .map_err(|e| format!("unable to serialize key: {}", e))?;
       |        map.insert(${rustString(kv.keySerdeName)}.into(), key_value);
       |"""
    val deserialize =
      code"        Self::deserialize(Value::Object(map)).map_err(|e| e.to_string())\n"
    val keyed = (kv.keySerdeName +: kv.keyAliases)
      .map(k => s"map.contains_key(${rustString(k)})").mkString(" || ")
    val fromSimple = kv.simpleValue match {
      case Some(value) =>
        codeMargin"""    fn from_pair_simple(k: Self::Key, v: Value) -> Result<Self, Self::Error> {
           |        let mut map = serde_json::Map::new();
           |$insertKey        map.insert(${rustString(value.serdeName)}.into(), v);
           |$deserialize    }
           |
           |    fn simple_value(&self) -> Option<&Self::Value> {
           |        ${
            if value.optional then s"self.${value.name}.as_ref()"
            else code"Some(&self.${value.name})"
          }
           |    }
           |"""
      case None if kv.fromEmpty =>
        codeMargin"""    fn from_pair_simple(k: Self::Key, v: Value) -> Result<Self, Self::Error> {
           |        // Only `key:`, with no value, is an entry without content
           |        if !v.is_null() {
           |            return Err(format!("expected a mapping or nothing, found {v}"));
           |        }
           |        let mut map = serde_json::Map::new();
           |$insertKey$deserialize    }
           |"""
      case None =>
        codeMargin"""    fn from_pair_simple(_k: Self::Key, _v: Value) -> Result<Self, Self::Error> {
           |        Err("Cannot create a $name from a primitive value!".into())
           |    }
           |"""
    }
    codeMargin"""
       |#[cfg(feature = "serde")]
       |impl serde_utils::InlinedPair for $name {
       |    type Key = ${kv.keyType};
       |    type $pairValue = ${kv.simpleValue.fold(names("Value"))(_.tpe)};
       |    type Error = String;
       |
       |    fn extract_key(&self) -> &Self::Key {
       |        &self.${kv.keyName}
       |    }
       |
       |    fn from_pair_mapping(k: Self::Key, v: Value) -> Result<Self, Self::Error> {
       |        let mut map = match v {
       |            Value::Object(m) => m,
       |            _ => return Err("ClassDefinition must be a mapping".into()),
       |        };
       |        // Insert the key, unless the object has it already, under its name or its alias
       |        if !($keyed) {
       |            let key_value = serde_json::to_value(&k)
       |                .map_err(|e| format!("unable to serialize key: {}", e))?;
       |            map.insert(${rustString(kv.keySerdeName)}.into(), key_value);
       |        }
       |$deserialize    }
       |
       |$fromSimple
       |    fn compact_value(&self) -> Option<Value> {
       |        match serde_json::to_value(self) {
       |            Ok(Value::Object(mut map)) => {
       |                map.remove(${rustString(kv.keySerdeName)});
       |                Some(Value::Object(map))
       |            }
       |            _ => None,
       |        }
       |    }
       |}
       |"""
  }

  private def subtypeEnum(e: SubtypeEnum): String = {
    val name = e.name
    val out = StringBuilder(code"\n#[derive(Debug, Clone, PartialEq)]\n")
    if e.designator.isEmpty then
      out ++= code"#[cfg_attr(feature = \"serde\", derive(Serialize, Deserialize))]\n" ++=
        "#[cfg_attr(feature = \"serde\", serde(untagged))]\n"
    out ++= s"pub enum $name {\n${e.variants.map(v => code"    $v($v),\n").mkString}}\n"
    e.designator.foreach(designator => out ++= designatorSerde(e, designator))
    out ++= "\n"
    e.variants.foreach(v =>
      out ++= code"impl From<$v> for $name {\n    fn from(x: $v) -> Self {\n        Self::$v(x)\n    }\n}\n",
    )
    lazy val extract = e.variants.map { v =>
      codeMargin"""        if let Ok(val) = ob.extract::<$v>() {
         |            return Ok($name::$v(val));
         |        }
         |"""
    }.mkString
    lazy val toPython = e.variants
      .map(v =>
        s"            $name::$v(val) => val.into_pyobject(py).map(move |b| b.into_any()),\n",
      )
      .mkString
    out ++= codeMargin"""
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'a, 'py> FromPyObject<'a, 'py> for $name {
       |    type Error = PyErr;
       |    fn extract(ob: pyo3::Borrowed<'a, 'py, pyo3::types::PyAny>) -> pyo3::PyResult<Self> {
       |$extract        Err(PyErr::new::<pyo3::exceptions::PyTypeError, _>(
       |            "invalid $name",
       |        ))
       |    }
       |}
       |""")}
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'py> IntoPyObject<'py> for $name {
       |    type Target = PyAny;
       |    type Output = Bound<'py, PyAny>;
       |    type Error = PyErr;
       |
       |    fn into_pyobject(self, py: Python<'py>) -> Result<Bound<'py, PyAny>, PyErr> {
       |        match self {
       |$toPython        }
       |    }
       |}
       |""")}${boxConversions(name, s"invalid $name")}"""
    e.keyType.foreach { keyType =>
      def tryVariants(method: String) = e.variants.map { v =>
        codeMargin"""        if let Ok(x) = $v::$method(k.clone(), v.clone()) {
           |            return Ok($name::$v(x));
           |        }
           |"""
      }.mkString
      val fromMapping = tryVariants("from_pair_mapping")
      val fromSimple = tryVariants("from_pair_simple")
      val keys =
        e.variants.map(v => s"            $name::$v(inner) => inner.extract_key(),\n").mkString
      out ++= codeMargin"""
         |#[cfg(feature = "serde")]
         |impl serde_utils::InlinedPair for $name {
         |    type Key = $keyType;
         |    type $pairValue = Value;
         |    type Error = String;
         |
         |    fn from_pair_mapping(k: $keyType, v: Value) -> Result<Self, String> {
         |$fromMapping        Err("none of the variants matched the mapping form".into())
         |    }
         |
         |    fn from_pair_simple(k: $keyType, v: Value) -> Result<Self, String> {
         |$fromSimple        Err("none of the variants support the primitive form".into())
         |    }
         |
         |    fn extract_key(&self) -> &$keyType {
         |        match self {
         |$keys        }
         |    }
         |}
         |"""
    }
    out ++= "\n" + when(stubgen)(
      s"#[cfg(feature = \"stubgen\")]\n::pyo3_stub_gen::impl_stub_type!($name = ${e.variants.mkString(" | ")});\n",
    )
    out.result()
  }

  /** `Serialize` and `Deserialize` of an `OrSubtype` enum with a type designator. The designator is
    * a field of each struct, so the struct writes and reads it. A derived `serde(tag = ...)` would
    * write it twice, and remove it from the struct when reading.
    */
  private def designatorSerde(e: SubtypeEnum, designator: String): String = {
    val name = e.name
    val expected =
      e.variants.flatMap(e.designatorValues).map(v => s"            ${rustString(v)},\n").mkString
    val arms = e.variants.map { v =>
      val values = e.designatorValues(v).map(rustString).mkString(" | ")
      codeMargin"""            $values => $v::deserialize(value).map($name::$v).map_err(D::Error::custom),
         |"""
    }.mkString
    val serialize =
      e.variants.map(v =>
        s"            $name::$v(inner) => inner.serialize(serializer),\n",
      ).mkString
    codeMargin"""
       |#[cfg(feature = "serde")]
       |impl Serialize for $name {
       |    fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
       |        match self {
       |$serialize        }
       |    }
       |}
       |
       |#[cfg(feature = "serde")]
       |impl<'de> Deserialize<'de> for $name {
       |    fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
       |        use serde::de::Error as _;
       |
       |        const EXPECTED: &[&str] = &[
       |$expected        ];
       |
       |        // Read the whole value first, so that the struct of the variant can read the
       |        // designator too
       |        let value = Value::deserialize(deserializer)?;
       |        let tag = value
       |            .get(${rustString(designator)})
       |            .and_then(Value::as_str)
       |            .map(str::to_owned);
       |        let tag = tag.ok_or_else(|| D::Error::missing_field(${rustString(designator)}))?;
       |
       |        match tag.as_str() {
       |$arms            other => Err(D::Error::unknown_variant(other, EXPECTED)),
       |        }
       |    }
       |}
       |"""
  }

  private def boxConversions(name: String, error: String): String =
    codeMargin"""
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'py> IntoPyObject<'py> for Box<$name> {
       |    type Target = PyAny;
       |    type Output = Bound<'py, Self::Target>;
       |    type Error = PyErr;
       |    fn into_pyobject(self, py: Python<'py>) -> Result<Self::Output, Self::Error> {
       |        (*self).into_pyobject(py).map(move |x| x.into_any())
       |    }
       |}
       |""")}
       |${when(pyo3)(codeMargin"""#[cfg(feature = "pyo3")]
       |impl<'a, 'py> FromPyObject<'a, 'py> for Box<$name> {
       |    type Error = PyErr;
       |    fn extract(ob: pyo3::Borrowed<'a, 'py, pyo3::types::PyAny>) -> pyo3::PyResult<Self> {
       |        if let Ok(val) = ob.extract::<$name>() {
       |            return Ok(Box::new(val));
       |        }
       |        Err(PyErr::new::<pyo3::exceptions::PyTypeError, _>(
       |            "$error",
       |        ))
       |    }
       |}
       |""")}"""

  // Traits

  private def poly: String = {
    val out = StringBuilder(header)
    out ++= "\n#![allow(non_camel_case_types)]\n\nuse crate::*;\nuse crate::poly_containers::*;\n"
    // Schema traits can have the same names
    Seq("MapRef", "SeqRef").filter(names.clashes)
      .foreach(t => out ++= s"#[allow(unused_imports)]\nuse crate::poly_containers::$t as _;\n")
    crate.traits.foreach { t =>
      val supertraits =
        if t.supertraits.isEmpty then "" else t.supertraits.mkString(": ", " + ", "")
      out ++= s"\npub trait ${t.name}$supertraits {\n"
      t.getters.foreach((name, getter) => out ++= s"    ${getterSignature(name, getter)};\n")
      out ++= "}\n"
      t.impls.foreach { impl =>
        out ++= s"\nimpl ${t.name} for crate::${impl.struct} {\n"
        out ++= impl.getters.map(getter.tupled).mkString("\n")
        out ++= "}\n"
      }
      t.subtypeImpls.foreach { impl =>
        out ++= s"\nimpl ${t.name} for crate::${impl.subtypeEnum} {\n"
        out ++= impl.getters.map((name, promoted) => subtypeGetter(t.name, name, promoted, impl))
          .mkString("\n")
        out ++= "}\n"
      }
    }
    out.result()
  }

  private def getterSignature(name: String, returnType: String): String =
    if RustRange.needsLifetime(returnType) then s"fn $name<'a>(&'a self) -> $returnType"
    else s"fn $name(&self) -> $returnType"

  /** A getter of an `OrSubtype` enum, which calls the getter of the struct in the variant. The call
    * names the trait, as the struct can have a getter of the same name from another trait, through
    * another mixin.
    */
  private def subtypeGetter(
      traitName: String,
      name: String,
      promoted: RustRange,
      impl: PolySubtypeImpl,
  ): String = {
    // A `Vec` or `HashMap` view becomes a `ListAny` or `MapAny`. A union is returned by value.
    val convert = (promoted.container.isDefined && !promoted.isUnion, promoted.optional) match {
      case (false, _) => ""
      case (true, true) => ".map(|x| x.to_any())"
      case (true, false) => ".to_any()"
    }
    val arms = impl.variants
      .map(v => s"            ${impl.subtypeEnum}::$v(val) => $traitName::$name(val)$convert,\n")
      .mkString
    s"    ${getterSignature(name, promoted.getterType)} {\n        match self {\n$arms        }\n    }\n"
  }

  /** A getter in the trait implementation of a struct. It returns the field, a view of the field,
    * or the field converted into the return type of the trait getter, if that is a union.
    */
  private def getter(name: String, range: RustRange, promoted: RustRange): String = {
    val body =
      if promoted.isUnion then unionGetterBody(name, range, promoted)
      else plainGetterBody(name, range, promoted)
    s"    ${getterSignature(name, promoted.getterType)} {\n$body    }\n"
  }

  private def unionGetterBody(name: String, range: RustRange, promoted: RustRange): String = {
    val union = promoted.tpe
    val sameUnion = range.isUnion && range.tpe == union
    val field = s"self.$name"
    // Converts a value of the field into the trait's union: puts it into the variant of its type,
    // or, if the field is a union itself, moves its content into the variant of the same name
    def convert(value: String, reference: String): String =
      if !range.isUnion then s"$union::${range.variant}($value.clone())"
      else if sameUnion then s"$value.clone()"
      else {
        val arms = range.members.map { m =>
          s"                ${range.tpe}::${m.variant}(x) => $union::${m.variant}(x.clone()),\n"
        }.mkString
        s"match $reference {\n$arms            }"
      }
    // The conversion of an item `v` of a `Vec` or `HashMap`
    val item = if range.boxNeeded then convert("(**v)", "&**v") else convert("v", "v")
    val copied = sameUnion && !range.boxNeeded
    val expression = range.container match {
      case Some(Container.List) =>
        def all(xs: String) =
          if copied then s"$xs.clone()" else s"$xs.iter().map(|v| $item).collect()"
        if range.optional then s"$field.as_ref().map(|xs| ${all("xs")})" else all(field)
      case Some(Container.Mapping) =>
        def all(m: String) =
          if copied then s"$m.clone()" else s"$m.iter().map(|(k, v)| (k.clone(), $item)).collect()"
        if range.optional then s"$field.as_ref().map(|m| ${all("m")})" else all(field)
      case None =>
        val (value, reference, optional) =
          if range.boxNeeded then (s"(*$field)", s"&*$field", s"$field.as_deref()")
          else (field, s"&$field", s"$field.as_ref()")
        if range.optional then
          if sameUnion then s"$optional.cloned()" else s"$optional.map(|v| ${convert("v", "v")})"
        else if promoted.optional then code"Some(${convert(value, reference)})"
        else convert(value, reference)
    }
    s"        $expression\n"
  }

  private def plainGetterBody(name: String, range: RustRange, promoted: RustRange): String = {
    val getterType = promoted.getterType
    val field = s"self.$name"
    val expression =
      if range.boxNeeded then
        range.container match {
          case Some(Container.List) =>
            if range.optional then s"$field.as_ref().map(|x| poly_containers::ListView::new(x))"
            else s"poly_containers::ListView::new(&$field)"
          case Some(Container.Mapping) =>
            if range.optional then s"$field.as_ref().map(poly_containers::MapView::new)"
            else s"poly_containers::MapView::new(&$field)"
          case None =>
            if range.optional then s"$field.as_deref()"
            else if promoted.optional then code"Some(&*$field)"
            else s"&*$field"
        }
      else if range.optional then
        if getterType == code"Option<&str>" || getterType == code"Option<&'a str>" then
          s"$field.as_deref()"
        else if getterType == code"Option<String>" then s"$field.as_ref().map(|x| x.to_string())"
        else if range.container.isEmpty && range.isCopy then field
        else s"$field.as_ref()"
      else if promoted.optional then
        if getterType == code"Option<String>" then code"Some($field.to_string())"
        else if range.isCopy then code"Some($field)"
        else if getterType == code"Option<&'a str>" then code"Some(&$field[..])"
        else code"Some(&$field)"
      else if range.container.isDefined then s"&$field"
      else if range.isCopy then field
      else if getterType == code"&'a str" || getterType == code"&str" then s"&$field[..]"
      else s"&$field"
    s"        return $expression;\n"
  }

  // Other files

  /** `Cargo.toml`, with only the dependencies that [[code]] uses. */
  private def cargoToml(code: Seq[String]): String = {
    val used = dependencies(code)
    val dependencyLines = used.map { i =>
      val version = s"version = \"${i.version.get}\""
      val features =
        if i.features.isEmpty then ""
        else i.features.map(f => s"\"$f\"").mkString(", features = [", ", ", "]")
      val optional = if i.feature.isDefined then ", optional = true" else ""
      if features.isEmpty && optional.isEmpty then s"${i.crate} = \"${i.version.get}\"\n"
      else s"${i.crate} = { $version$features$optional }\n"
    }.mkString
    val defaults = Seq("pyo3" -> pyo3, "serde" -> serde).collect { case (f, true) =>
      s"\"$f\""
    }
    val features = used.flatMap(i => i.feature.map(_ -> i)).groupMap(_._1)(_._2).toSeq
      .sortBy((f, _) => crate.imports.indexWhere(_.feature.contains(f)))
      .map { (feature, imports) =>
        val enabled = imports.map(i => s"dep:${i.crate}") ++ imports.flatMap(_.featureDependencies)
        s"$feature = [${enabled.distinct.map(e => s"\"$e\"").mkString(", ")}]\n"
      }.mkString
    val crateType = if pyo3 then "[\"cdylib\", \"rlib\"]" else "[\"lib\"]"
    // Without this, cargo builds stub_gen every time
    val stubGenBin =
      if stubgen then "\n[[bin]]\nname = \"stub_gen\"\nrequired-features = [\"stubgen\"]\n" else ""
    margin"""${tomlHeader}
       |[package]
       |name = "${crate.name}"
       |version = "${crate.version}"
       |edition = "2021"
       |
       |[lib]
       |name = "${crate.name}"
       |crate-type = $crateType
       |$stubGenBin
       |[dependencies]
       |$dependencyLines
       |[features]
       |default = [${defaults.mkString(", ")}]
       |$features"""
  }

  /** The header of `Cargo.toml` and `pyproject.toml`. You are expected to change these files, for
    * example to add the metadata that publishing a crate needs, so this isn't the header of
    * generated files: `--clean` deletes the files that have that one.
    */
  private def tomlHeader: String =
    "# This file is generated only once, so you can change it. To generate it again, delete it\n" +
      "# and run the generator.\n"

  private def pyprojectToml: String =
    margin"""$tomlHeader
       |[project]
       |name = "${crate.name}"
       |version = "${crate.version}"
       |
       |[build-system]
       |requires = ["maturin>=1.0,<2.0"]
       |build-backend = "maturin"
       |
       |[tool.maturin]
       |features = ["pyo3/extension-module"]
       |"""

  private def stubGen: String = header + RustSupport.stubGen(crate.name)

  /** The `lib.rs` of a crate with `handwritten_lib`, which the user may change. */
  private def libShim: String = {
    val chrono = crate.imports.find(_.crate == "chrono").fold("")(
      _.objects.filterNot(names.clashes).map(o => s"pub use chrono::$o;\n").mkString,
    )
    val loader = crate.rootStruct.fold("") { case RootStruct(root, function) =>
      codeMargin"""
         |#[cfg(feature = "serde")]
         |/// Loads a YAML document into the root class. Edit or extend as needed.
         |pub fn $function<P>(
         |    path: P,
         |) -> Result<generated::$root, Box<dyn std::error::Error + Send + Sync>>
         |where
         |    P: AsRef<std::path::Path>,
         |{
         |    let file = std::fs::File::open(path)?;
         |    let reader = std::io::BufReader::new(file);
         |    let parsed = yaml_serde::from_reader(reader)?;
         |    Ok(parsed)
         |}
         |
         |#[cfg(all(feature = "pyo3", feature = "serde"))]
         |#[pyfunction(name = "$function")]
         |fn ${function}_py(path: &str) -> PyResult<generated::$root> {
         |    $function(path)
         |        .map_err(|err| PyErr::new::<pyo3::exceptions::PyIOError, _>(err.to_string()))
         |}
         |"""
    }
    val module =
      if !pyo3 then ""
      else {
        val addLoader = crate.rootStruct.fold("") { root =>
          codeMargin"""    #[cfg(all(feature = "serde", feature = "pyo3"))]
             |    {
             |        m.add_function(wrap_pyfunction!(${root.loader}_py, m)?)?;
             |    }
             |"""
        }
        codeMargin"""
           |#[cfg(feature = "pyo3")]
           |use pyo3::prelude::*;
           |#[cfg(all(feature = "pyo3", feature = "serde"))]
           |use pyo3::wrap_pyfunction;
           |
           |#[cfg(feature = "pyo3")]
           |#[pymodule]
           |#[pyo3(name = "${crate.name}")]
           |fn ${crate.name}(m: &Bound<'_, PyModule>) -> PyResult<()> {
           |    generated::register_pymodule(m)?;
           |$addLoader    Ok(())
           |}
           |"""
      }
    codeMargin"""//! This file is generated only once, so you can change it. The other generated files are
       |//! replaced each time. To generate it again, delete it and run the generator.
       |
       |pub mod generated;
       |
       |pub use generated::*;
       |$chrono$loader$module"""
  }
}

private object RustWriter {

  /** Traits with methods called in generated code, by module. */
  private val traitsWithMethods: Map[String, Seq[String]] = Map(
    "merge" -> Seq("Merge"),
    "pyo3" -> Seq("IntoPyObject"),
    "serde" -> Seq("Serialize", "Deserialize"),
  )

  /** The associated type of `serde_utils::InlinedPair`, not `serde_json::Value`. */
  private val pairValue = "Value"

  private val word = """\S+""".r

  /** [[word]] with the URL it starts with in angle brackets, without the punctuation after the URL.
    * A URL in angle brackets, parentheses or code doesn't start a word.
    */
  private def link(word: String): String =
    if !word.startsWith("https://") && !word.startsWith("http://") then word
    else {
      val url = word.reverse.dropWhile(".,;:)".contains(_)).reverse
      s"<$url>${word.drop(url.length)}"
    }

  private val optionMapMerge = "strategy = option_map_overwrite"

  private def mergeStrategy(p: RustProperty): String =
    (p.range.container, p.range.optional) match {
      case (Some(Container.Mapping), true) => optionMapMerge
      case (Some(Container.Mapping), false) => "strategy = merge::hashmap::overwrite"
      case (_, true) => "strategy = overwrite_except_none"
      case _ => "skip"
    }

  /** Whether [[code]] has [[name]] as a whole word that isn't part of a path, so not after `::`,
    * outside `//` comment lines. This doesn't use a regex, because Scala.js doesn't support
    * look-behind.
    */
  private def namesWithoutPath(code: String, name: String): Boolean = {
    def word(c: Char) = c.isLetterOrDigit || c == '_'
    var at = code.indexOf(name)
    while at >= 0 do {
      val end = at + name.length
      val before = at > 0 && (word(code(at - 1)) || code(at - 1) == ':')
      val after = end < code.length && word(code(end))
      if !before && !after && !inComment(code, at) then return true
      at = code.indexOf(name, at + 1)
    }
    false
  }

  /** Whether [[code]] has [[text]] outside `//` comment lines. */
  private def containsOutsideComments(code: String, text: String): Boolean = {
    var at = code.indexOf(text)
    while at >= 0 do {
      if !inComment(code, at) then return true
      at = code.indexOf(text, at + 1)
    }
    false
  }

  /** Whether the line of [[code]] at [[at]] is a `//` comment. */
  private def inComment(code: String, at: Int): Boolean = {
    var i = code.lastIndexOf('\n', at) + 1
    while i < at && code(i) <= ' ' do i += 1
    code.startsWith("//", i)
  }

  private def featureGate(feature: Option[String]): String =
    feature.fold("")(f => s"#[cfg(feature = \"$f\")]\n")

  /** [[description]] as `///` doc comment lines, each starting with [[indentation]]. A bare URL
    * goes in angle brackets, as rustdoc links only those, and warns about the others. Direction and
    * NUL characters are left out, because rustc and PyO3 reject them and a comment can't escape
    * them.
    */
  private def doc(description: Option[String], indentation: String = ""): String =
    description.map(_.trim).filter(_.nonEmpty).fold("") { text =>
      text.filterNot(c => c == '\u0000' || isDirection(c)).linesIterator.map(l =>
        word.replaceAllIn(l, m => Regex.quoteReplacement(link(m.matched))),
      )
        .map(l => s"$indentation///${if l.isBlank then "" else " " + l}\n").mkString
    }

  /** [[text]] indented by four spaces, except empty lines. */
  private def indent(text: String): String =
    text.linesWithSeparators.map(l => if l.isBlank then l else "    " + l).mkString

  /** A Rust string literal of [[text]]. */
  def rustString(text: String): String = {
    val escaped = text.flatMap {
      case '\\' => "\\\\"
      case '"' => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case c if c < ' ' || c == '\u007f' || isDirection(c) => s"\\u{${c.toInt.toHexString}}"
      case c => c.toString
    }
    s"\"$escaped\""
  }

  /** Whether [[c]] changes the direction of text. rustc rejects these in comments and strings. */
  private def isDirection(c: Char): Boolean =
    c >= '\u202a' && c <= '\u202e' || c >= '\u2066' && c <= '\u2069'
}
