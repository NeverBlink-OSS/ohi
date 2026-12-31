package eu.neverblink.linkml.generator.pydantic

import eu.neverblink.linkml.generator.util.{DataName, TargetName}
import eu.neverblink.linkml.generator.options.PydanticGeneratorOptions
import eu.neverblink.linkml.generator.CharDocumentGenerator
import eu.neverblink.linkml.generator.util.{
  DocLines,
  GeneratedHeader,
  Literals,
  OutsideNames,
  TreeRootDocument,
  code,
  codeMargin,
}
import eu.neverblink.linkml.generator.util.Pruning.pruning
import eu.neverblink.linkml.generator.util.metadataLanguage
import eu.neverblink.linkml.rdf.io.{CharSink, StringSink}
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.StringUtils.hexDigit
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Generates Python classes based on pydantic v2 that load and dump the JSON form of the data 1:1,
  * the same JSON as described by the JSON Schema generator. Data is loaded with
  * `X.model_validate_json(text)` and dumped with `x.model_dump_json()`. The generated code needs
  * pydantic 2.11 or later and Python 3.10 or later, and nothing else.
  */
final class PydanticGenerator(using sv: SchemaView)
    extends CharDocumentGenerator[PydanticGeneratorOptions] {
  import PydanticGenerator.*
  import PydanticRenamer.{builtinTypes, moduleOf, outsideTypes}

  private val renamer: PydanticRenamer = PydanticRenamer()
  import renamer.*

  /** Library and helper names, in full if they clash with the schema. */
  private given names: OutsideNames = OutsideNames(
    outsideTypes,
    PydanticRenamer.helpers,
    definedNames,
    OutsideNames.Syntax(lineComment = "#", blockComments = false),
  )

  override protected def defaultOptions: PydanticGeneratorOptions = PydanticGeneratorOptions()

  /** Python type to use where the class is the range of a slot: the union if there is one, the only
    * class a designator can pick, or the class itself.
    */
  private def classRef(cls: ClassView): String =
    unionName(cls).getOrElseFast {
      if cls.isTypeDesignatorUnion then className(cls.typeDesignatorMembers.head)
      else className(cls)
    }

  /** Field names of a class by JSON key. */
  private def fieldNames(cls: ClassView, ctx: Context): Map[DataName, TargetName] =
    ctx.fieldNames.getOrElseUpdate(
      cls.name, {
        val names = cls.sortedAttributeViews.map { a =>
          slotDataName(a.slotView) -> classAttributeName(cls, a.slotView.slot)
        }
        val seen = mutable.HashMap.empty[String, String]
        names.foreach { (key, name) =>
          seen.put(name, key).foreachFast { other =>
            throw new IllegalArgumentException(
              s"Slots '$other' and '$key' of class '${cls.name}' both map to the Python name " +
                s"'$name'. Rename or alias one of them to generate Python.",
            )
          }
        }
        names.toMap
      },
    )

  private def keyedArgs(cls: ClassView, form: DictForm): String = {
    val keySlot = cls.attributeViews(form.key)
    val key = pyString(slotDataName(keySlot.slotView))
    val value = form match {
      case CollectionForm.SimpleDict(_, value) =>
        ", ".concat(pyString(slotDataName(cls.attributeViews(value).slotView)))
      case _ => ""
    }
    val parse = keySlot match {
      case t: TypeAttributeView if t.typeView.coreType == IntegerType => ", int"
      case _ => ""
    }
    (key, value, parse) match {
      case (k, "", "") => k
      case (k, "", p) => s"$k, None$p"
      case (k, v, p) => s"$k$v$p"
    }
  }

  /** Python type of a class inlined in the given form. */
  private def inlinedType(cls: ClassView, inlineType: InlineType, ctx: Context): String = {
    val ref = classRef(cls)
    inlineType match {
      case InlineType.plain | InlineType.optional => ref
      case InlineType.list => s"list[$ref]"
      case InlineType.dict(form) => keyedDict(ref, cls, form, ctx)
    }
  }

  private def keyedDict(ref: String, cls: ClassView, form: DictForm, ctx: Context): String = {
    ctx.uses(Helper.keyed)
    ctx.imports.typing("Annotated")
    val args = keyedArgs(cls, form)
    val dumpArgs = form match {
      case CollectionForm.SimpleDict(key, value) =>
        s"${pyString(slotDataName(cls.attributeViews(key).slotView))}, " +
          pyString(slotDataName(cls.attributeViews(value).slotView))
      case _ => pyString(slotDataName(cls.attributeViews(form.key).slotView))
    }
    code"Annotated[dict[str, $ref], _with_keys($args), _without_keys($dumpArgs)]"
  }

  /** Python type of a type range, with the constraints of the slot and the type. */
  private def scalarType(tav: TypeAttributeView, ctx: Context): String =
    if tav.typeView.isUnion then
      // Each member keeps its own constraints, as they only apply to values of that member
      tav.typeView.unionAlternatives.map { member =>
        constrainedType(TypeAttributeView(tav.slotView, tav.definingClassView, member), ctx)
      }.distinct.mkString(" | ")
    else constrainedType(tav, ctx)

  /** Python type of a type range that is not a union, with the constraints of the slot and the
    * type. A `LocalizedText` type, such as `langstring`, is a plain string or a non-empty dict from
    * language tag to text. The lengths and the pattern apply to the plain string and to the text in
    * each language.
    */
  private def constrainedType(tav: TypeAttributeView, ctx: Context): String = {
    val runtime = runtimeType(tav.typeView, ctx)
    val allowed = if runtime == "str" then tav.allowedStrings else Nil
    // Pydantic can't add a pattern or a length to a `Literal`, and the values are stricter anyway
    val base =
      if allowed.isEmpty then runtime
      else {
        ctx.imports.typing("Literal")
        allowed.map(pyString).mkString(code"Literal[", ", ", "]")
      }
    val constraints = mutable.ListBuffer.empty[String]
    if base == "str" then {
      tav.pattern.foreachFast(p => constraints.addOne("pattern=".concat(pyPattern(p.linkml))))
      tav.minimumLength.foreachFast(n => constraints.addOne("min_length=" + n))
      tav.maximumLength.foreachFast(n => constraints.addOne("max_length=" + n))
    }
    if numericTypes.exists(names(_) == base) then {
      Literals.decimal(tav.minimumValue).foreachFast(v => constraints.addOne("ge=".concat(v)))
      Literals.decimal(tav.maximumValue).foreachFast(v => constraints.addOne("le=".concat(v)))
    }
    val text =
      if constraints.isEmpty then base
      else {
        ctx.imports.typing("Annotated")
        ctx.imports.pydantic("Field")
        code"Annotated[$base, Field(${constraints.mkString(", ")})]"
      }
    if (tav.typeView.runtimeType eq LocalizedTextType) {
      ctx.imports.typing("Annotated")
      ctx.imports.pydantic("Field")
      code"$text | Annotated[dict[str, $text], Field(min_length=1)]"
    } else text
  }

  private def runtimeType(tv: TypeView, ctx: Context): String = tv.runtimeType match {
    case IntegerType =>
      ctx.imports.pydantic("StrictInt")
      names("StrictInt")
    case FloatType | DoubleType =>
      ctx.imports.pydantic("StrictFloat")
      names("StrictFloat")
    case BooleanType =>
      ctx.imports.pydantic("StrictBool")
      names("StrictBool")
    case DecimalType =>
      ctx.uses(Helper.decimal)
      names("JsonDecimal")
    case DateType =>
      ctx.uses(Helper.iso)
      ctx.uses(Helper.date)
      names("JsonDate")
    case DateTimeType =>
      ctx.uses(Helper.iso)
      ctx.uses(Helper.dateTime)
      names("JsonDateTime")
    case TimeType =>
      ctx.uses(Helper.iso)
      ctx.uses(Helper.time)
      names("JsonTime")
    case AnyType | UnknownType =>
      ctx.imports.typing("Any")
      names("Any")
    // [[constrainedType]] adds the dict form of LocalizedText
    case StringType | UriOrCurieType | UriType | CurieType | NcNameType | LocalizedTextType => "str"
  }

  /** Python type of an attribute, without `| None` for optional slots. */
  private def attributeType(attribute: AttributeView, owner: ClassView, ctx: Context): String = {
    val alternatives = attribute.rangeAlternatives
    if alternatives.isEmpty then rangeType(attribute, owner, ctx)
    else
      listIf(
        attribute.slotView.slot.multivalued,
        alternatives.map(rangeType(_, owner, ctx)).distinct.mkString(" | "),
      )
  }

  private def rangeType(attribute: AttributeView, owner: ClassView, ctx: Context): String = {
    val multivalued = attribute.slotView.slot.multivalued
    val tpe = attribute match {
      case _: AnyView =>
        ctx.imports.typing("Any")
        listIf(multivalued, names("Any"))
      case ClassInlineAttributeView(_, _, classView, inlineType) =>
        inlinedType(classView, inlineType, ctx)
      case ClassReferenceAttributeView(_, _, _, identifierView) =>
        listIf(multivalued, scalarType(identifierView, ctx))
      case tav: TypeAttributeView =>
        val literals = designatorValues(tav, owner)
        val base =
          if literals.isEmpty then scalarType(tav, ctx)
          else {
            ctx.imports.typing("Literal")
            literals.map(pyString).mkString(code"Literal[", ", ", "]")
          }
        listIf(multivalued, base)
      case EnumAttributeView(_, _, enumView) =>
        listIf(multivalued, enumType(enumView))
    }
    tpe
  }

  private def enumType(ev: EnumView): String =
    if (definesEnum(ev)) enumName(ev) else "str"

  /** In a concrete class, the values the type designator can take there. */
  private def designatorValues(tav: TypeAttributeView, owner: ClassView): Seq[String] =
    if tav.slotView.slot.designatesType && owner.isConcrete then owner.typeDesignatorValues
    else Nil

  private def isAny(attribute: AttributeView): Boolean =
    attribute.rangeAlternatives.isEmpty && isAnyRange(attribute)

  private def isAnyRange(attribute: AttributeView): Boolean = attribute match {
    case _: AnyView => !attribute.slotView.slot.multivalued
    case tav: TypeAttributeView =>
      !tav.slotView.slot.multivalued && !tav.typeView.isUnion &&
      (tav.typeView.runtimeType == AnyType || tav.typeView.runtimeType == UnknownType)
    case _ => false
  }

  private def writeField(
      sink: CharSink,
      attribute: AttributeView,
      owner: ClassView,
      ctx: Context,
  )(using PydanticGeneratorOptions): Unit = {
    val slot = attribute.slotView.slot
    val key = slotDataName(attribute.slotView)
    val name = fieldNames(owner, ctx)(key)
    val any = isAny(attribute)
    val tpe = attributeType(attribute, owner, ctx)
    val default = attribute match {
      case tav: TypeAttributeView => designatorValues(tav, owner).lastOption.map(pyString)
      case _ => None
    }
    val optional = !slot.required
    val args = mutable.ListBuffer.empty[String]
    default.orElseFast(Option.when(optional)("None")).foreachFast(args.addOne)
    if name != key then args.addOne("alias=".concat(pyString(key)))
    if slot.multivalued then {
      slot.minimumCardinality.orElseFast(slot.exactCardinality)
        .foreachFast(n => args.addOne(s"min_length=$n"))
      slot.maximumCardinality.orElseFast(slot.exactCardinality)
        .foreachFast(n => args.addOne(s"max_length=$n"))
    }
    sink.append("    ")
    sink.append(name)
    sink.append(": ")
    sink.append(tpe)
    if optional && !any && default.isEmpty then sink.append(" | None")
    if args.nonEmpty then {
      sink.append(" = ")
      if args.sizeIs == 1 && default.isDefined || args.toList == List("None") then
        sink.append(args.head)
      else {
        ctx.imports.pydantic("Field")
        sink.append(code"Field(")
        sink.append(args.mkString(", "))
        sink.append(')')
      }
    }
    sink.append('\n')
    val doc = DocLines(slot) ++ DocLines.reference(attribute, className)
    writeDoc(sink, doc, "    ")
  }

  /** The Python base classes: `is_a`, then the mixins, leaving out any that another one already
    * inherits.
    */
  private def bases(cls: ClassView, generated: Set[ClassName]): Seq[ClassView] = {
    val direct = (cls.cls.isA.toSeq ++ cls.cls.mixins).map(r => sv.classes(ClassName.of(r)))
      .filter(c => generated(c.name)).distinctBy(_.name)
    direct.filterNot(b =>
      direct.exists(o => o.name != b.name && o.ancestorsWithSelf.exists(_.name == b.name)),
    )
  }

  /** Python's C3 method resolution order of a class, or an error if Python can't make one. */
  private def mro(
      cls: ClassView,
      generated: Set[ClassName],
      memo: mutable.HashMap[ClassName, List[ClassName]],
  ): List[ClassName] =
    memo.getOrElseUpdate(
      cls.name, {
        val parents = bases(cls, generated)
        var lists = (parents.map(p => mro(p, generated, memo)) :+ parents.map(_.name).toList)
          .filter(_.nonEmpty).toList
        val result = mutable.ListBuffer(cls.name)
        while lists.nonEmpty do {
          val head = lists.map(_.head).find(h => !lists.exists(_.tail.contains(h))).getOrElse {
            throw new IllegalArgumentException(
              s"Python can't order the parents of class '${cls.name}' " +
                s"(${parents.map(_.name).mkString(", ")}), because their own parents come in " +
                "conflicting orders. Change the order of its mixins to generate Python.",
            )
          }
          result.addOne(head)
          lists = lists.map(l => if l.head == head then l.tail else l).filter(_.nonEmpty)
        }
        result.toList
      },
    )

  private def writeClass(
      sink: CharSink,
      cls: ClassView,
      parents: Seq[ClassView],
      ctx: Context,
  )(using PydanticGeneratorOptions): Unit = {
    sink.append("class ")
    sink.append(className(cls))
    sink.append('(')
    sink.append(if parents.isEmpty then names("LinkMLModel")
    else parents.map(className).mkString(", "))
    sink.append("):\n")
    val doc = DocLines(cls.cls)
    writeDoc(sink, doc, "    ")
    // `extra_slots` is not inherited, but pydantic's config is, so a subclass of a class that allows
    // extra data closes itself again
    val extra =
      if ctx.options.open then None
      else if cls.allowsExtraSlots then Some("allow")
      else if cls.ancestorsWithSelf.exists(a => a.name != cls.name && a.allowsExtraSlots) then
        Some("forbid")
      else None
    extra.foreachFast { value =>
      if doc.nonEmpty then sink.append('\n')
      sink.append(code"    model_config = ConfigDict(extra=${pyString(value)})\n")
    }
    val attributes = cls.sortedNarrowedAttributeViews
    if (doc.nonEmpty || extra.isDefined) && attributes.nonEmpty then sink.append('\n')
    attributes.foreach(a => writeField(sink, a, cls, ctx))
    val parentKeys =
      if ctx.options.open || cls.allowsExtraSlots then Vector.empty else renamedKeys(cls)
    if (parentKeys.nonEmpty) writeParentKeyCheck(sink, parentKeys, ctx)
    if (doc.isEmpty && extra.isEmpty && attributes.isEmpty) sink.append("    pass\n")
  }

  /** The JSON keys of the topmost classes with a slot that the class gives another key with an
    * `alias`, sorted. The class's field keeps the Python name of the parent's field, so pydantic
    * loads such a key as the field's name. See [[slotShapes]].
    */
  private def renamedKeys(cls: ClassView): Vector[String] = {
    val keys = mutable.HashSet.empty[String]
    cls.attributeViews.valuesIterator.foreach(a => keys.addOne(slotDataName(a.slotView)))
    val renamed = mutable.TreeSet.empty[String]
    cls.attributeViews.valuesIterator.foreach { a =>
      val parentKey = slotDataName(shapeOf(cls, a.slotView.name))
      if (!keys.contains(parentKey)) renamed.addOne(parentKey)
    }
    renamed.toVector
  }

  /** Writes a validator that rejects the given keys, as for any unknown key. Pydantic loads a
    * field's Python name too, and the `validate_by_name=False` config would only reject it when
    * loading a `dict`, not JSON.
    */
  private def writeParentKeyCheck(sink: CharSink, keys: Vector[String], ctx: Context): Unit = {
    ctx.imports.typing("Any")
    ctx.imports.pydantic("model_validator")
    sink.append(
      codeMargin"""
         |    @model_validator(mode="before")
         |    @classmethod
         |    def _reject_parent_keys(cls, data: Any) -> Any:
         |        # The JSON keys of the parent classes that this class renames with an alias
         |        if isinstance(data, dict):
         |            for key in (${keys.map(k => pyString(k).concat(",")).mkString(" ")}):
         |                if key in data:
         |                    raise ValueError(f"Extra inputs are not permitted: {key}")
         |        return data
         |""",
    )
  }

  private def writeUnion(sink: CharSink, cls: ClassView, name: String, ctx: Context): Unit = {
    ctx.imports.typing("Annotated")
    ctx.imports.typing("Union")
    ctx.imports.pydantic("Field")
    val designator = cls.typeDesignator.get
    val member = cls.typeDesignatorMembers.head
    val field = fieldNames(member, ctx)(slotDataName(member.derivedAttributes(designator.name)))
    sink.append(name)
    sink.append(code" = Annotated[\n    Union[")
    val members = cls.typeDesignatorMembers.map(className)
    if members.map(_.length + 2).sum + 10 <= 100 then sink.append(members.mkString(", "))
    else {
      members.foreach { m =>
        sink.append("\n        ")
        sink.append(m)
        sink.append(',')
      }
      sink.append("\n    ")
    }
    sink.append(code"],\n    Field(discriminator=")
    sink.append(pyString(field))
    sink.append("),\n]\n")
    val what =
      if cls.isConcrete then s"${className(cls)} or any of its subclasses"
      else s"Any subclass of ${className(cls)}"
    writeDoc(sink, Seq(s"$what, told apart by `$field`."), "")
  }

  private def writeEnum(
      sink: CharSink,
      ev: EnumView,
      ctx: Context,
  )(using PydanticGeneratorOptions): Unit = {
    ctx.imports.add("enum", "Enum")
    sink.append("class ")
    sink.append(enumName(ev))
    sink.append(code"(str, Enum):\n")
    val doc = DocLines(ev._enum)
    writeDoc(sink, doc, "    ")
    if doc.nonEmpty then sink.append('\n')
    ev._enum.permissibleValues.values.foreach { pv =>
      val value = permissibleValueDataName(ev, pv)
      val member = permissibleValueName(ev, pv)
      sink.append("    ")
      sink.append(member)
      sink.append(" = ")
      sink.append(pyString(value))
      sink.append('\n')
      writeDoc(sink, DocLines(pv), "    ")
    }
  }

  /** An exception class for a class that a function uses in its `errors`, so that an implementation
    * can raise it. The class itself is a model and cannot also be an exception.
    */
  private def writeError(sink: CharSink, cls: ClassView, ctx: Context)(using
      PydanticGeneratorOptions,
  ): Unit = {
    sink.append("class ")
    sink.append(errorName(cls))
    sink.append(code"(Exception):\n")
    writeDoc(sink, Seq(s"Raised when a function fails with `${cls.name}`."), "    ")
    sink.append("\n    def __init__(self, error: ")
    sink.append(className(cls))
    sink.append(") -> None:\n        super().__init__(error)\n        self.error = error\n")
  }

  /** The functions of the schema, as one `Protocol` with a method for each.
    */
  private def writeFunctions(sink: CharSink, functions: Seq[FunctionView], ctx: Context)(using
      PydanticGeneratorOptions,
  ): Unit = {
    ctx.imports.typing("Protocol")
    sink.append("class ")
    sink.append(functionsProtocolName)
    sink.append(code"(Protocol):\n")
    writeDoc(sink, Seq(s"The functions of the `${sv.root.name}` schema."), "    ")
    functions.foreach { fv =>
      sink.append('\n')
      writeFunction(sink, fv, ctx)
    }
  }

  private def writeFunction(sink: CharSink, fv: FunctionView, ctx: Context)(using
      PydanticGeneratorOptions,
  ): Unit = {
    val attributes = fv.parameters.foldFast(Seq.empty[AttributeView])(_.sortedAttributeViews)
    // A parameter without a default cannot follow one with a default, so only the optional
    // parameters at the end of the list get `= None`.
    var optionalFrom = attributes.length
    while optionalFrom > 0 && !attributes(optionalFrom - 1).slotView.slot.required do
      optionalFrom -= 1
    var index = 0
    val arguments = attributes.map { attribute =>
      val slot = attribute.slotView
      val name = parameterName(attribute.slotView)
      val tpe = attributeType(attribute, fv.parameters.get, ctx)
      val argument =
        if slot.slot.required then s"$name: $tpe"
        else if index >= optionalFrom then s"$name: $tpe | None = None"
        else s"$name: $tpe | None"
      index += 1
      argument
    }
    val returned = fv.returns.foldFast("None") {
      case cv: ClassView =>
        if cv.isAny then {
          ctx.imports.typing("Any")
          names("Any")
        } else classRef(cv)
      case tv: TypeView => runtimeType(tv, ctx)
      case ev: EnumView => enumType(ev)
      case _ =>
        ctx.imports.typing("Any")
        names("Any")
    }
    sink.append("    def ")
    sink.append(functionName(fv))
    val self = "self" +: arguments
    // One argument per line if the whole signature would be long
    if self.map(_.length + 2).sum + functionName(fv).length + returned.length + 12 <= 100 then
      sink.append(self.mkString("(", ", ", ")"))
    else sink.append(self.mkString("(\n        ", ",\n        ", ",\n    )"))
    sink.append(" -> ")
    sink.append(returned)
    sink.append(":\n")
    val tags = attributes.map { attribute =>
      val text = DocLines(attribute.slotView.slot).mkString(" ")
      s":param ${parameterName(attribute.slotView)}: $text".strip
    } ++ fv.errors.map { cls =>
      val text = DocLines(cls.cls).mkString(" ")
      s":raises ${errorName(cls)}: ${if text.isEmpty then cls.name else text}"
    }
    val description = DocLines(fv.function)
    val separator = if description.nonEmpty && tags.nonEmpty then Seq("") else Nil
    writeDoc(sink, description ++ separator ++ tags, "        ")
    sink.append("        ...\n")
  }

  /** The type of the whole document, if the tree root needs one: a designated union, or a form
    * other than a single object. Keep in step with the filter of the tree root in [[definitions]].
    */
  private def documentType(root: ClassView, ctx: Context): Option[String] = {
    val ref = classRef(root)
    root.treeRootInlineType(None) match {
      case InlineType.plain => Option.when(ref != className(root))(ref)
      case InlineType.optional => Some(ref.concat(" | None"))
      case InlineType.list => Some(s"list[$ref]")
      case InlineType.dict(form) => Some(keyedDict(ref, root, form, ctx))
    }
  }

  /** Check that no two module-level names clash. */
  private def checkNames(
      classes: Seq[ClassView],
      enums: Seq[EnumView],
      document: Option[(ClassView, String)],
      functions: Seq[FunctionView],
      errors: Seq[ClassView],
  ): Unit = {
    val seen = mutable.HashMap.empty[String, String]
    def claim(name: String, owner: String): Unit =
      seen.put(name, owner).foreachFast { other =>
        throw new IllegalArgumentException(
          s"$owner and $other both map to the Python name '$name'. " +
            "Rename one of them to generate Python.",
        )
      }
    classes.foreach { cls =>
      claim(className(cls), s"class '${cls.name}'")
      unionName(cls).foreachFast(name =>
        claim(name, s"the union of class '${cls.name}' and its subclasses"),
      )
    }
    enums.foreach(ev => claim(enumName(ev), s"enum '${ev.name}'"))
    document.foreachFast((root, name) =>
      claim(name, s"the document type of tree root '${root.name}'"),
    )
    errors.foreach(cls => claim(errorName(cls), s"the error class of '${cls.name}'"))
    if functions.nonEmpty then claim(functionsProtocolName, "the functions of the schema")
  }

  /** The classes, enums and document type that the module defines with [[options]]. */
  private def definitions(options: PydanticGeneratorOptions): Definitions = {
    val query =
      sv.withTypeDesignatorMembers(options.pruning.derivedQuery(true, true), true, true)
    val classes = sv.sortedClasses.filter(c => !c.isAny && query.reachable(c))
    val enums = sv.enums.values.filter(ev => query.reachable(ev) && definesEnum(ev))
      .toVector.sortBy(ev => sv.elementOrder(ev._enum))
    // A single object of a class without a type designator needs no document class
    val root = options.pruning.treeRootClass
      .filter(r => classes.exists(_.name == r.name))
      .filter(r => r.treeRootInlineType(None) != InlineType.plain || classRef(r) != className(r))
    val functions = sv.functions.values.filter(query.reachable).toVector
      .sortBy(fv => sv.elementOrder(fv.function))
    Definitions(classes, enums, root.map(r => (r, documentTypeName)), functions)
  }

  override protected def writeChars(sink: CharSink, options: PydanticGeneratorOptions): Unit = {
    given PydanticGeneratorOptions = options
    val defs = definitions(options)
    val classes = defs.classes
    val enums = defs.enums
    val root = defs.document.map(_._1)
    val ctx = Context(options, names)
    val functions = defs.functions
    val errors = functions.flatMap(_.errors).distinctBy(_.name)
      .sortBy(cls => sv.elementOrder(cls.cls))
    checkNames(classes, enums, defs.document, functions, errors)

    val body = new StringSink
    enums.foreach { ev =>
      body.append("\n\n")
      writeEnum(body, ev, ctx)
    }
    // Parents first, since Python needs a base class before its subclasses
    val generated = classes.map(_.name).toSet
    val memo = mutable.HashMap.empty[ClassName, List[ClassName]]
    val written = mutable.HashSet.empty[ClassName]
    def write(cls: ClassView): Unit =
      if written.add(cls.name) then {
        val parents = bases(cls, generated)
        parents.foreach(write)
        mro(cls, generated, memo)
        body.append("\n\n")
        writeClass(body, cls, parents, ctx)
      }
    classes.foreach(write)
    classes.foreach { cls =>
      unionName(cls).foreachFast { name =>
        body.append("\n\n")
        writeUnion(body, cls, name, ctx)
      }
    }
    errors.foreach { cls =>
      body.append("\n\n")
      writeError(body, cls, ctx)
    }
    if functions.nonEmpty then {
      body.append("\n\n")
      writeFunctions(body, functions, ctx)
    }
    root.foreachFast { r =>
      documentType(r, ctx).foreachFast { tpe =>
        ctx.imports.pydantic("RootModel")
        body.append("\n\nclass ")
        body.append(documentTypeName)
        body.append(code"(RootModel[")
        body.append(tpe)
        body.append("]):\n")
        writeDoc(body, Seq(TreeRootDocument.description(r, r.treeRootInlineType(None))), "    ")
      }
    }

    // The base class and helpers come before the classes, but only now do we know what they need
    val helpers = new StringSink
    writeBase(helpers, ctx)
    Helper.values.foreach { h =>
      if ctx.helpers(h) then {
        h.imports.foreach((module, name) => ctx.imports.add(module, name))
        helpers.append("\n\n")
        helpers.append(names.in(h.code))
      }
    }

    sink.append(GeneratedHeader("#"))
    sink.append("from __future__ import annotations\n")
    val hidingBuiltins = classes.map(className).filter(builtinTypes)
    if hidingBuiltins.nonEmpty then {
      ctx.imports.module("typing")
      writeForwardReferences(helpers, hidingBuiltins)
    }

    names.rewritten.foreach(name => moduleOf(name).foreach(ctx.imports.module))
    ctx.imports.write(sink)
    sink.append(helpers.result)
    sink.append(body.result)
  }

  /** Hides builtins that share a name with a schema class. Otherwise, pydantic uses the builtin if
    * the class is defined later in the module.
    */
  private def writeForwardReferences(sink: CharSink, classes: Seq[String]): Unit = {
    sink.append("\n\nif not _typing.TYPE_CHECKING:\n")
    sink.append("    # Hide the builtins until the classes with these names are defined\n")
    classes.foreach(c => sink.append(s"    $c = _typing.ForwardRef(\"_undefined\")\n"))
  }

  private def writeBase(sink: CharSink, ctx: Context): Unit = {
    val im = ctx.imports
    Seq("BaseModel", "ConfigDict", "model_serializer").foreach(im.pydantic)
    im.typing("Any")
    // Strings and comments never span two parts
    def append(text: String): Unit = sink.append(names.in(text))
    append(
      """
        |
        |class LinkMLModel(BaseModel):
        |    '''Base of the generated classes. Loads and dumps the JSON form of the data, as
        |    described by the JSON Schema generated from the same LinkML model.'''
        |
        |    model_config = ConfigDict(
        |""".stripMargin.replace("'''", "\"\"\""),
    )
    append(s"        extra=${pyString(if ctx.options.open then "allow" else "forbid")},\n")
    append(
      """        protected_namespaces=(),
        |        regex_engine="python-re",
        |        serialize_by_alias=True,
        |        validate_assignment=True,
        |        validate_by_name=True,
        |    )
        |""".stripMargin.replace("'''", "\"\"\""),
    )
    if ctx.options.includeNull then
      append(
        """
          |    @model_serializer(mode="wrap")
          |    def _skip_unset(self, handler: Any) -> Any:
          |        # Skip the fields that were never set, rather than writing null
          |        data = handler(self)
          |        unset = set()
          |        for name, field in type(self).model_fields.items():
          |            if name not in self.model_fields_set:
          |                unset.add(name)
          |                if field.alias:
          |                    unset.add(field.alias)
          |        return {k: v for k, v in data.items() if v is not None or k not in unset}
          |""".stripMargin,
      )
    else
      append(
        """
          |    @model_serializer(mode="wrap")
          |    def _skip_none(self, handler: Any) -> Any:
          |        # Skip the fields without a value, rather than writing null
          |        return {k: v for k, v in handler(self).items() if v is not None}
          |""".stripMargin,
      )
  }

  private def writeDoc(sink: CharSink, lines: Seq[String], indent: String): Unit =
    if lines.nonEmpty then {
      val escaped = lines.map(docText)
      sink.append(indent)
      sink.append("\"\"\"")
      if escaped.sizeIs == 1 then sink.append(escaped.head)
      else {
        escaped.foreach { line =>
          sink.append('\n')
          if line.nonEmpty then {
            sink.append(indent)
            sink.append(line)
          }
        }
        sink.append('\n')
        sink.append(indent)
      }
      sink.append("\"\"\"\n")
    }
}

object PydanticGenerator {

  /** Whether the module defines a class for [[ev]]. An enum without permissible values is a `str`
    * instead.
    */
  def definesEnum(ev: EnumView): Boolean = ev._enum.permissibleValues.nonEmpty

  /** The classes, enums, document type (with its name) and functions that the module defines. */
  private final case class Definitions(
      classes: Seq[ClassView],
      enums: Seq[EnumView],
      document: Option[(ClassView, String)],
      functions: Seq[FunctionView],
  )

  /** Mutable state of one generator run. */
  private final case class Context(options: PydanticGeneratorOptions, names: OutsideNames) {
    val imports: Imports = Imports(names)
    val helpers: mutable.Set[Helper] = mutable.Set.empty
    val fieldNames: mutable.HashMap[ClassName, Map[DataName, TargetName]] = mutable.HashMap.empty

    def uses(helper: Helper): Unit = helpers.add(helper)
  }

  /** The names to import, by module. */
  private final class Imports(outside: OutsideNames) {
    private val names = mutable.TreeMap.empty[String, mutable.TreeSet[String]]
    private val modules = mutable.TreeSet.empty[String]

    /** Import `name` from `module`, or the module itself if `name` is empty. Skips names that clash
      * with the schema: the code uses their full names.
      */
    def add(module: String, name: String): Unit =
      if !outside.clashes(name) then {
        val set = names.getOrElseUpdate(module, mutable.TreeSet.empty)
        if name.nonEmpty then set.add(name)
      }

    /** Import a module with a `_` prefix, such as `import typing as _typing`. */
    def module(name: String): Unit = modules.add(name)

    def typing(name: String): Unit = add("typing", name)

    def pydantic(name: String): Unit = add("pydantic", name)

    def write(sink: CharSink): Unit = {
      def group(modules: Iterable[String]): Unit =
        if modules.nonEmpty then {
          sink.append('\n')
          modules.foreach { module =>
            val list = names(module)
            if list.isEmpty then {
              sink.append("import ")
              sink.append(module)
              sink.append('\n')
            } else {
              val line = s"from $module import ${list.mkString(", ")}"
              if line.length <= 100 then {
                sink.append(line)
                sink.append('\n')
              } else {
                sink.append(s"from $module import (\n")
                list.foreach(n => sink.append(s"    $n,\n"))
                sink.append(")\n")
              }
            }
          }
        }
      // The standard library first, then pydantic
      group(names.keys.filter(_ != "pydantic").toSeq.sortBy(m => (names(m).nonEmpty, m)))
      group(names.keys.filter(_ == "pydantic"))
      if modules.nonEmpty then sink.append('\n')
      modules.foreach(m => sink.append(s"import $m as _$m\n"))
    }
  }

  private val numericTypes = Set("StrictInt", "StrictFloat", "JsonDecimal")

  private def listIf(condition: Boolean, tpe: String): String =
    if condition then s"list[$tpe]" else tpe

  /** A pattern as a Python string literal: raw if possible. */
  def pyPattern(pattern: String): String = {
    val trailingBackslashes = pattern.reverseIterator.takeWhile(_ == '\\').size
    if pattern.forall(c => c >= ' ' && c != '"' && c != '\u007f') && trailingBackslashes % 2 == 0
    then s"r\"$pattern\""
    else pyString(pattern)
  }

  /** A double-quoted Python string literal. */
  def pyString(value: String): String = Literals.string(
    value,
    cp =>
      cp < ' ' || cp == '\u007f' || cp == '\u2028' || cp == '\u2029' ||
        Character.getType(cp) == Character.SURROGATE,
  )

  /** A line of docstring text. A quote is escaped if it is next to another quote or at the end,
    * where it could end the docstring. Python rejects files with a NUL character, so control
    * characters are escaped too.
    */
  private def docText(line: String): String = {
    val sb = java.lang.StringBuilder(line.length + 8)
    val last = line.length - 1
    var i = 0
    while i <= last do {
      line.charAt(i) match {
        case '\\' => sb.append("\\\\")
        case '"' if i == last || line.charAt(i + 1) == '"' || i > 0 && line.charAt(i - 1) == '"' =>
          sb.append("\\\"")
        case c if c < ' ' && c != '\t' =>
          sb.append("\\x").append(hexDigit(c >> 4)).append(hexDigit(c))
        case c => sb.append(c)
      }
      i += 1
    }
    sb.toString
  }
}
