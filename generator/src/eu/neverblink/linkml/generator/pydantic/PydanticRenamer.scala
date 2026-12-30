package eu.neverblink.linkml.generator.pydantic

import eu.neverblink.linkml.generator.util.{DataName, Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SchemaView,
  SlotName,
  SlotShapes,
  SlotView,
  TypeView,
}

/** Names in the generated Python. A field is named after the slot's key in the JSON data, and an
  * enum member after the value.
  */
final class PydanticRenamer(using SchemaView) extends Renamer {
  import PydanticRenamer.*

  override def className(el: ClassView): TargetName = identifier(el.baseName)

  /** The name of the union type standing for a class and its subclasses, if the class needs one. */
  def unionName(cls: ClassView): Option[TargetName] =
    Option.when(cls.isTypeDesignatorUnion && cls.typeDesignatorMembers.sizeIs > 1)(
      TargetName("Any".concat(className(cls))),
    )

  /** The names that the module can define, which fields don't take. */
  private[generator] lazy val definedNames: Set[String] =
    (sv.classes.values.filterNot(_.isAny).flatMap(c => className(c) +: unionName(c).toSeq) ++
      sv.enums.values.filter(PydanticGenerator.definesEnum).map(enumName) ++
      sv.functions.values.flatMap(_.errors).map(errorName) ++
      Option.when(sv.functions.nonEmpty)(functionsProtocolName) ++ Seq(documentTypeName)).toSet

  /** A subclass's field overrides the inherited field only if it has the same Python name. So a
    * field keeps the name that the JSON key of the topmost classes with the slot gives, and a
    * `slot_usage` that gives the slot another JSON key with an `alias` changes only the field's
    * alias. See [[SlotShapes]].
    */
  private lazy val shapes = new SlotShapes((a, b) => slotDataName(a) == slotDataName(b))

  /** The slot that the name of the field for `slot` in the class comes from. */
  def shapeOf(el: ClassView, slot: SlotName): SlotView = shapes.of(el, slot)

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName =
    slotName(shapeOf(el, SlotName(attr.name)))

  override def slotName(el: SlotView): TargetName = attribute(slotDataName(el), definedNames)

  /** The name of a parameter of a function. The method itself already takes `self`. */
  def parameterName(el: SlotView): TargetName = attribute(el.baseName, _ == "self")

  override protected def valueName(el: EnumView, pv: PermissibleValue): TargetName =
    member(permissibleValueDataName(el, pv))

  override def typeName(el: TypeView): TargetName = identifier(el.baseName)

  override def enumName(el: EnumView): TargetName = identifier(el.baseName)

  override def functionName(el: FunctionView): TargetName = method(el.baseName)

  /** The name of the `Protocol` that contains the functions of a schema, such as `SearchFunctions`
    * for a schema named `search`.
    */
  def functionsProtocolName: TargetName =
    TargetName(identifier(Case.base(sv.root.name)).concat("Functions"))

  /** The whole-document type, such as `ZooDocument` for a schema named `zoo`. */
  def documentTypeName: TargetName =
    identifier(Case.base(sv.root.name.concat("_document")))

  /** The name of the exception class for an error class. */
  def errorName(el: ClassView): TargetName = TargetName(className(el).concat("Error"))
}

object PydanticRenamer {

  /** Python keywords. */
  val keywords: Set[String] = Set(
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

  /** Imports, builtins and helpers used in generated code. Fields can't have these names, because
    * Python looks up field types among the fields first.
    */
  val moduleNames: Set[String] = Set(
    // builtins
    "bool",
    "dict",
    "float",
    "int",
    "isinstance",
    "list",
    "str",
    "Exception",
    "ValueError",
    // imports
    "annotations",
    "re",
    "date",
    "datetime",
    "time",
    "Decimal",
    "Enum",
    "Annotated",
    "Any",
    "Literal",
    "Protocol",
    "Union",
    "BaseModel",
    "BeforeValidator",
    "ConfigDict",
    "Field",
    "PlainSerializer",
    "RootModel",
    "StrictBool",
    "StrictFloat",
    "StrictInt",
    "WrapSerializer",
    "model_serializer",
    // helpers in the generated code
    "LinkMLModel",
    "JsonDate",
    "JsonDateTime",
    "JsonTime",
    "JsonDecimal",
  )

  /** Python types used in generated code, by module. */
  private val outsideModules: Map[String, String] = Map(
    "Exception" -> "builtins",
    "ValueError" -> "builtins",
    "Decimal" -> "decimal",
    "Enum" -> "enum",
    "Annotated" -> "typing",
    "Any" -> "typing",
    "Literal" -> "typing",
    "Protocol" -> "typing",
    "Union" -> "typing",
    "BaseModel" -> "pydantic",
    "BeforeValidator" -> "pydantic",
    "ConfigDict" -> "pydantic",
    "Field" -> "pydantic",
    "PlainSerializer" -> "pydantic",
    "RootModel" -> "pydantic",
    "StrictBool" -> "pydantic",
    "StrictFloat" -> "pydantic",
    "StrictInt" -> "pydantic",
    "WrapSerializer" -> "pydantic",
  )

  /** Python types used in generated code, with their full names. Modules get a `_` prefix, such as
    * `_typing`, because no class or field name starts with `_`.
    */
  val outsideTypes: Map[String, String] =
    outsideModules.map((name, module) => name -> s"_$module.$name")

  /** Python types that need no import. */
  val builtinTypes: Set[String] = Set(
    "ArithmeticError",
    "AssertionError",
    "AttributeError",
    "BaseException",
    "BaseExceptionGroup",
    "BlockingIOError",
    "BrokenPipeError",
    "BufferError",
    "BytesWarning",
    "ChildProcessError",
    "ConnectionAbortedError",
    "ConnectionError",
    "ConnectionRefusedError",
    "ConnectionResetError",
    "DeprecationWarning",
    "EOFError",
    "EncodingWarning",
    "EnvironmentError",
    "Exception",
    "ExceptionGroup",
    "FileExistsError",
    "FileNotFoundError",
    "FloatingPointError",
    "FutureWarning",
    "GeneratorExit",
    "IOError",
    "ImportError",
    "ImportWarning",
    "IndentationError",
    "IndexError",
    "InterruptedError",
    "IsADirectoryError",
    "KeyError",
    "KeyboardInterrupt",
    "LookupError",
    "MemoryError",
    "ModuleNotFoundError",
    "NameError",
    "NotADirectoryError",
    "NotImplementedError",
    "OSError",
    "OverflowError",
    "PendingDeprecationWarning",
    "PermissionError",
    "ProcessLookupError",
    "PythonFinalizationError",
    "RecursionError",
    "ReferenceError",
    "ResourceWarning",
    "RuntimeError",
    "RuntimeWarning",
    "StopAsyncIteration",
    "StopIteration",
    "SyntaxError",
    "SyntaxWarning",
    "SystemError",
    "SystemExit",
    "TabError",
    "TimeoutError",
    "TypeError",
    "UnboundLocalError",
    "UnicodeDecodeError",
    "UnicodeEncodeError",
    "UnicodeError",
    "UnicodeTranslateError",
    "UnicodeWarning",
    "UserWarning",
    "ValueError",
    "Warning",
    "ZeroDivisionError",
  )

  /** The module of a type in [[outsideTypes]], or None for a helper. */
  def moduleOf(name: String): Option[String] = outsideModules.get(name)

  /** Helper types defined in the generated code. */
  val helpers: Set[String] =
    Set("LinkMLModel", "JsonDate", "JsonDateTime", "JsonTime", "JsonDecimal")

  /** Attributes of pydantic's `BaseModel` that a field must not hide. */
  private val modelAttributes: Set[String] = Set(
    "construct",
    "copy",
    "dict",
    "from_orm",
    "json",
    "model_computed_fields",
    "model_config",
    "model_construct",
    "model_copy",
    "model_dump",
    "model_dump_json",
    "model_extra",
    "model_fields",
    "model_fields_set",
    "model_json_schema",
    "model_parametrized_name",
    "model_post_init",
    "model_rebuild",
    "model_validate",
    "model_validate_json",
    "model_validate_strings",
    "parse_file",
    "parse_obj",
    "parse_raw",
    "schema",
    "schema_json",
    "update_forward_refs",
    "validate",
  )

  /** Turn a base name into a `PascalCase` Python identifier. A leading digit or a keyword gets an
    * underscore in front.
    */
  def identifier(baseName: BaseName): TargetName = {
    val name = Renamer.validStart(ascii(Case.baseToPascal(baseName)), "__")
    if keywords(name) then TargetName("_".concat(name)) else name
  }

  /** The Python name of a field with the given JSON key: the key itself if it is a usable
    * identifier. Otherwise other characters become `_`, leading underscores are removed (pydantic
    * keeps those names private), a leading digit gets `field_` in front, and a reserved name gets
    * `_` at the end.
    *
    * @param taken
    *   Other names the field must not take, such as those of the generated classes.
    */
  def attribute(key: String, taken: String => Boolean): TargetName = {
    val clean = ascii(key).dropWhile(_ == '_')
    val name =
      if clean.isEmpty then "field"
      else if Case.isNumeric(clean.head) then "field_".concat(clean)
      else clean
    TargetName(
      if keywords(name) || moduleNames(name) || modelAttributes(name) || taken(name) then
        name.concat("_")
      else name,
    )
  }

  /** The Python name of a method: the base name, with anything Python would not accept fixed as
    * [[attribute]] does.
    */
  def method(baseName: BaseName): TargetName = attribute(baseName, _ => false)

  /** The Python name of an enum member with the given value: as for [[attribute]], but a name that
    * does not start with a letter gets `v` in front.
    */
  def member(value: DataName): TargetName = {
    val clean = ascii(value)
    val name =
      if clean.isEmpty then "v"
      else if Case.isAlphaUpper(clean.head) || Case.isAlphaLower(clean.head) then clean
      else "v".concat(clean)
    // Enum reserves `mro`
    TargetName(if keywords(name) || name == "mro" then name.concat("_") else name)
  }

  private def ascii(text: String): String = text.map(c => if Case.isStandard(c) then c else '_')
}
